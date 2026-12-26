package pe.boniface.medu.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pe.boniface.medu.api.JellyfinAuth
import pe.boniface.medu.connect.ConnectManager
import pe.boniface.medu.connect.OkHttpDeviceSockets
import pe.boniface.medu.data.Account
import pe.boniface.medu.data.Downloads
import pe.boniface.medu.data.Http
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.PlaylistActivity
import pe.boniface.medu.data.mergeStations
import pe.boniface.medu.data.mergePlaylistActivity
import pe.boniface.medu.data.SavedStation
import pe.boniface.medu.data.sameLibrary
import pe.boniface.medu.data.stationsIn
import pe.boniface.medu.data.validSelection
import pe.boniface.medu.data.SessionBackend
import pe.boniface.medu.data.Store
import pe.boniface.medu.player.DownloadService
import pe.boniface.medu.player.PlayerConnection

/**
 * The app's object graph, built once in [pe.boniface.medu.MeduApp.onCreate] (manual DI).
 * The Activity and the services get it through `(application as MeduApp).container`; nothing
 * reaches it through a static.
 */
class AppContainer(
    /** The application context. */
    val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val store = Store(context)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short notices for the user from outside the screens (downloads, playback). */
    val messages: SharedFlow<String> = _messages
    fun message(text: String) { _messages.tryEmit(text) }

    private val _session = MutableStateFlow<Session?>(null)
    /** Who is signed in where, or null when signed out. Replaced, never changed in place. */
    val session: StateFlow<Session?> = _session

    /** The one place a rejected sign-in (401) ends up; the UI asks to sign in again. */
    val signIn = SignInGuard { _session.value }

    /** Every signed-in request goes through this, so a 401 reaches [signIn]. */
    val http = Http(Net.client) { signIn.unauthorized(it) }

    private val _backend = MutableStateFlow<MusicBackend?>(null)
    /** The signed-in server for the current [session], or null when signed out. */
    val backend: StateFlow<MusicBackend?> = _backend

    private val _medu = MutableStateFlow(false)
    /** The server is a MĒDU Server: radio, For you, vibe search and Not for me are on. */
    val medu: StateFlow<Boolean> = _medu

    private val _meduKnown = MutableStateFlow(false)
    /**
     * The MĒDU probe has answered for this sign-in (or won't run: offline). Screens whose layout
     * depends on [medu] wait for it briefly, so MĒDU sections don't arrive after the first paint.
     */
    val meduKnown: StateFlow<Boolean> = _meduKnown

    private val _disliked = MutableStateFlow<Set<String>>(emptySet())
    /** Tracks marked "Not for me" since the app started, hidden from For you and Similar. */
    val disliked: StateFlow<Set<String>> = _disliked
    fun dislike(id: String) { _disliked.value = _disliked.value + id }

    /**
     * One player per account: the device feed and what this phone follows. It runs for the signed-in
     * session, not in offline mode, and restarts only when the sign-in changes (never on a library
     * switch, nor on the backend object being rebuilt when the MĒDU probe answers).
     */
    val connect: ConnectManager

    val player: PlayerConnection
    val downloads: Downloads
    /** MĒDU FM: the station this phone is tuned to, and the dial. */
    val fm: pe.boniface.medu.player.Fm
    /** Where long tracks were left. */
    val places = pe.boniface.medu.player.PlaceKeeper(this)

    /**
     * This phone's own ExoPlayer, while [pe.boniface.medu.player.PlaybackService] runs (main thread
     * only). The UI's MediaController can't be used to stop it while following: the session then
     * holds the stand-in for the other device, so a "pause" would go to that device instead.
     */
    var localPlayer: androidx.media3.common.Player? = null

    /**
     * The output the user picked for music (Bluetooth, the phone speaker, …), or null for the
     * system's choice. Applied to this phone's player now and whenever the playback service starts.
     */
    val preferredOutput = kotlinx.coroutines.flow.MutableStateFlow<android.media.AudioDeviceInfo?>(null)
    /** The picked output's own volume, when Android's media volume belongs to another output. */
    val output by lazy { pe.boniface.medu.player.OutputVolume(context, preferredOutput, scope) }
    /** This phone's link to Jellyfin's `/socket` (set by the playback service while it runs). */
    @Volatile var remoteLink: pe.boniface.medu.player.RemoteLink? = null
    /** When a remote Play last arrived (elapsed ms): "Play here" checks that the server's push landed. */
    val remotePlayAt = kotlinx.coroutines.flow.MutableStateFlow(0L)
    /** When the app's screen was last shown or left (elapsed ms): the phone stays reachable a while after. */
    val uiSeenAt = kotlinx.coroutines.flow.MutableStateFlow(0L)

    fun setOutput(device: android.media.AudioDeviceInfo?) {
        preferredOutput.value = device
        (localPlayer as? androidx.media3.exoplayer.ExoPlayer)?.setPreferredAudioDevice(device)
    }

    init {
        store.account?.let { setSession(Session.of(it, deviceName(), store.settings.value.libraryId)) }
        // A new device name goes out with every request from then on.
        scope.launch {
            store.settings.map { it.deviceName }.distinctUntilChanged().collect {
                val name = deviceName()
                val s = _session.value ?: return@collect
                if (s.deviceName != name) setSession(s.withDeviceName(name))
            }
        }
        // At startup and whenever offline mode is turned off.
        scope.launch { store.settings.map { it.offline }.distinctUntilChanged().collect { if (!it) probeMedu() } }
        // And whenever a network comes up, so an answer missed while out of signal is caught up.
        runCatching {
            context.getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) { scope.launch(Dispatchers.Main) { probeMedu() } }
                },
            )
        }
        // Only a MĒDU Server has one player per account; plain Jellyfin is local only (no picker, no
        // following, no remote control), and so is offline mode.
        fun connectable(s: Session?, offline: Boolean) = s?.takeIf { it.isMedu && !offline }
        val online = combine(_session, store.settings.map { it.offline }.distinctUntilChanged(), ::connectable)
            .stateIn(scope, SharingStarted.Eagerly, connectable(_session.value, store.settings.value.offline))
        connect = ConnectManager(
            scope = scope,
            session = online,
            apiFor = { SessionBackend.of(it, http) },
            sockets = OkHttpDeviceSockets(Net.client),
            // A refused devices socket is a rejected sign-in like any 401: one banner, from one place.
            onAuthFailure = { signIn.unauthorized(it) },
            tracks = { s, ids -> SessionBackend.of(s, http).tracksById(ids) },
            notify = ::message,
            log = { android.util.Log.d("MEDU", it) },
        )
        player = PlayerConnection(context, this)
        fm = pe.boniface.medu.player.Fm(this)
        // A station moved to this phone (a tune request in its own entry of the device list): tune
        // in here, once per request, and stop controlling any other device.
        val tunes = pe.boniface.medu.data.TuneRequests()
        // While music plays here (or a station is on), the device feed stays up when the screen
        // is locked or the app is minimised: that is how a station change from another device arrives.
        scope.launch(Dispatchers.Main) {
            kotlinx.coroutines.flow.combine(player.state, fm.ui) { p, f -> (p.remote == null && p.isPlaying) || f.live }
                .collect { connect.setPlayingHere(it) }
        }
        scope.launch(Dispatchers.Main) {
            connect.devices.collect { list ->
                // Music moved here from a mix: the mix goes on here, topped up as it was there
                // (as a plain list it ended with its last song). Looked at with every list while
                // the move is fresh, as the list can come before the music.
                list?.me?.mix?.let { mix ->
                    val p = player.state.value
                    val fresh = kotlin.math.abs(fm.serverNowSec() - mix.at) < 60
                    if (fresh && p.remote == null && !p.radio && !fm.ui.value.live && p.queue.any { it.id == mix.itemId }) {
                        android.util.Log.i("MEDU", "Mix: carries on here with the music moved here")
                        player.startRadio(mix.session, exhausted = mix.session.isEmpty(), library = mix.library ?: "")
                    }
                }
                if (tunes.calledOff(list, fm.serverNowSec()) && fm.tuningIn) {
                    android.util.Log.i("MEDU", "MĒDU FM: the station asked for was called off")
                    fm.silence()
                }
                when (tunes.pausedSince(list, fm.serverNowSec())) {
                    true -> fm.hold()
                    false -> fm.playOn()
                    null -> {}
                }
                val id = tunes.take(list, fm.serverNowSec()) ?: return@collect
                if (android.os.SystemClock.elapsedRealtime() - musicSentAt < 1_500) {
                    // A song was sent here a moment ago, over another connection: this list may be
                    // from before it. The server knows which came last.
                    val request = list?.me?.tune?.request
                    connect.fetchNow()
                    if (connect.devices.value?.me?.tune?.request != request) {
                        android.util.Log.i("MEDU", "MĒDU FM: $id gave way to the song sent here after it")
                        return@collect
                    }
                }
                android.util.Log.i("MEDU", "MĒDU FM: asked to tune in to $id")
                if (connect.target.value != null) player.pinTo(null)
                // Already on it: the studio changed what it plays, so its plan is read again.
                val tune = list?.me?.tune
                if (fm.isOn(id)) {
                    fm.refresh()
                    // Asked for by the listener, not the studio: it plays, also when it was paused here.
                    if (tune?.reread != true && tune?.paused != true) fm.playOn()
                } else if (tune?.reread != true) fm.tuneIn(id, paused = tune?.paused == true)
            }
        }
        downloads = Downloads(context) { _backend.value }.also {
            it.onMessage = ::message
            it.onBusy = { DownloadService.start(context) }
            it.resume()
        }
    }

    private fun setSession(s: Session?) {
        _session.value = s
        // Backend first: anything combining the two never sees "MĒDU" with a backend that isn't.
        _backend.value = s?.let { SessionBackend.of(it, http) }
        _medu.value = s?.isMedu == true
    }

    private var probing: kotlinx.coroutines.Job? = null

    /** When another device (or the server) last sent music to play here (elapsed ms). */
    @Volatile var musicSentAt = -10_000L

    /** Ask the server whether it is a MĒDU Server; never blocks, keeps the answer in the session. */
    fun probeMedu() {
        val b = _backend.value ?: return
        if (store.settings.value.offline) { _meduKnown.value = true; return }
        checkLibrary(b)
        probing?.cancel()
        probing = scope.launch {
            var answer = b.meduProbe()
            var wait = 2_000L
            // No answer (the server is down, slow or restarting): keep asking. Started while it was
            // down, the app took it for plain Jellyfin until started again: no Devices, and a
            // station moved to this phone never arrived (2026-12-17).
            while (answer == null) {
                _meduKnown.value = true
                kotlinx.coroutines.delay(wait)
                // Out of signal for hours, not a burst of requests; a network coming up asks at once.
                wait = (wait * 3 / 2).coerceAtMost(15_000L)
                if (_session.value?.account != b.account || store.settings.value.offline) return@launch
                answer = b.meduProbe()
            }
            // Signed out or into another server meanwhile.
            val now = _session.value ?: return@launch
            val found = answer
            if (now.account == b.account && now.isMedu != found) setSession(now.withMedu(found))
            if (now.account == b.account) _meduKnown.value = true
            if (found && now.account == b.account) syncRadios()
        }
    }

    /**
     * A selected library the server no longer lists (deleted, or this user lost access) falls back
     * to All Libraries. Only a real answer counts: out of signal, the selection stays.
     */
    private fun checkLibrary(b: MusicBackend) {
        val selected = b.session.libraryId ?: return
        scope.launch {
            val libraries = runCatching { b.libraries() }.getOrNull() ?: return@launch
            val now = _session.value ?: return@launch
            if (now.account != b.account || now.libraryId != selected) return@launch
            if (validSelection(selected, libraries) == null) {
                android.util.Log.i("MEDU", "Library $selected is gone; showing All Libraries")
                setLibrary(null)
            } else {
                // Keep the remembered name current (renamed on the server).
                val name = libraries.first { sameLibrary(it.id, selected) }.name
                if (store.settings.value.libraryName != name) store.update { it.copy(libraryName = name) }
            }
        }
    }

    /** The radios shown under the selected library (All Libraries: every one). */
    fun radiosShown(all: List<SavedStation>): List<SavedStation> = stationsIn(all, store.settings.value.libraryId)

    /**
     * The backend for [libraryId] ("" or null = All Libraries): the current one when it already
     * browses that library, else the same sign-in scoped to it (a saved radio plays from the
     * library it was made in).
     */
    fun backendFor(libraryId: String?): MusicBackend? {
        val b = _backend.value ?: return null
        val lib = libraryId?.ifEmpty { null }
        if (b !is SessionBackend || sameLibrary(b.session.libraryId, lib)) return b
        return SessionBackend.of(b.session.withLibrary(lib), http)
    }

    /** Tests only: show screens against [b] (a fake server) without a sign-in or a device feed. */
    internal fun showBackendForTests(b: MusicBackend?, medu: Boolean) {
        _backend.value = b
        _medu.value = medu
        _meduKnown.value = true
    }

    fun deviceName(): String = store.settings.value.deviceName?.trim()?.ifEmpty { null } ?: JellyfinAuth.defaultDeviceName()

    fun signedIn(account: Account) {
        store.account = account
        store.lastServer = account.server
        store.update { it.copy(libraryId = null, libraryName = null) }
        signIn.reset()
        _meduKnown.value = false
        setSession(Session.of(account, deviceName()))
        probeMedu()
    }

    fun signOut() {
        player.stop()
        downloads.cancelAll()
        store.account = null
        store.clearQueues()
        signIn.reset()
        setSession(null)
    }

    /** Activity is kept per server and user, so accounts never mix. */
    fun activityScope(): String = _session.value?.accountKey.orEmpty()

    /**
     * Remember that a playlist was played (true) or changed (false) on this phone, and on a MĒDU
     * Server tell the user's other devices. A failed send goes up with the next [syncPlaylists].
     */
    fun recordPlaylist(id: String, played: Boolean) {
        if (id.isEmpty()) return
        val now = System.currentTimeMillis()
        var entry: PlaylistActivity? = null
        store.updateActivity(activityScope()) { m ->
            val e = m[id] ?: PlaylistActivity()
            val next = if (played) e.copy(lastPlayed = now) else e.copy(lastUpdated = now)
            entry = next
            m + (id to next)
        }
        val b = meduBackend() ?: return
        val sent = entry ?: return
        scope.launch {
            runCatching { b.recordPlaylistActivity(mapOf(id to sent)) }
                .onFailure { android.util.Log.w("MEDU", "MĒDU Server: playlist activity failed", it) }
        }
    }

    /** The signed-in backend when it is a MĒDU Server and offline mode is off. */
    private fun meduBackend(): MusicBackend? =
        _backend.value?.takeIf { _medu.value && _session.value?.isMedu == true && !store.settings.value.offline }

    /**
     * On a MĒDU Server, merge the playlist activity of the user's other devices into this phone's
     * (which Home already shows, so the shelves only fill in) and send up what the server lacks:
     * on first connect, all of this phone's history. Called when Home loads or refreshes its
     * playlists; plain Jellyfin and offline mode keep the activity on this phone only.
     */
    fun syncPlaylists() {
        val b = meduBackend() ?: return
        val key = activityScope()
        scope.launch {
            val remote = runCatching { b.playlistActivity() }
                .onFailure { android.util.Log.w("MEDU", "MĒDU Server: playlist activity failed", it) }
                .getOrNull() ?: return@launch
            // Signed out or into another account meanwhile.
            if (activityScope() != key) return@launch
            var upload = emptyMap<String, PlaylistActivity>()
            store.updateActivity(key) { m ->
                val (merged, missing) = mergePlaylistActivity(m, remote)
                upload = missing
                merged
            }
            if (upload.isNotEmpty()) {
                runCatching { b.recordPlaylistActivity(upload) }
                    .onFailure { android.util.Log.w("MEDU", "MĒDU Server: playlist activity upload failed", it) }
            }
        }
    }

    /**
     * On a MĒDU Server, send this phone's radios (removals included) and merge in every device's.
     * Merged, not replaced, so a play made while the request was out isn't lost. An older server
     * (404) or a failure leaves the radios here as they are.
     */
    fun syncRadios() {
        val b = meduBackend() ?: return
        val key = activityScope()
        val ours = store.radios.value[key].orEmpty()
        scope.launch {
            val merged = runCatching { b.recordRadios(ours) }
                .onFailure { android.util.Log.w("MEDU", "MĒDU Server: radio sync failed", it) }
                .getOrNull() ?: return@launch
            if (activityScope() != key) return@launch
            store.updateRadios(key) { mergeStations(it, merged) }
        }
    }

    /** A playlist whose Etag changed since the last listing was changed elsewhere. */
    fun notePlaylists(playlists: List<Media>) {
        val now = System.currentTimeMillis()
        store.updateActivity(activityScope()) { m ->
            val out = m.toMutableMap()
            for (p in playlists) {
                val tag = p.etag ?: continue
                val e = out[p.id] ?: PlaylistActivity()
                out[p.id] = e.copy(etag = tag, lastUpdated = if (e.etag.isNotEmpty() && e.etag != tag) now else e.lastUpdated)
            }
            out
        }
    }

    /**
     * Browse [id] (null = All Libraries). Nothing is deleted: each library keeps its radios,
     * playlists, downloads, recent searches and queue (the playback service swaps the queue).
     */
    fun setLibrary(id: String?, name: String? = null) {
        store.update { it.copy(libraryId = id, libraryName = if (id == null) null else name) }
        // A new session makes every screen reload from the chosen library.
        _session.value?.let { setSession(it.withLibrary(id)) }
    }
}
