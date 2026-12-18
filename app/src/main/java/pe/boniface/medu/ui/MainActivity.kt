package pe.boniface.medu.ui

import pe.boniface.medu.data.PlaybackSource
import androidx.compose.ui.draw.shadow
import pe.boniface.medu.ui.design.Typo
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.fadeBottom
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.border
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pe.boniface.medu.MeduApp
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.planFmMove
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.Rating
import pe.boniface.medu.data.SavedStation
import pe.boniface.medu.data.rememberStation
import pe.boniface.medu.data.removeStation
import pe.boniface.medu.data.madeIn
import pe.boniface.medu.data.sameAs
import pe.boniface.medu.data.updateStation
import pe.boniface.medu.player.PlayerConnection
import pe.boniface.medu.player.PlayerUi
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.player.keepsCurrent

/** One volume key press on another device's 0–100 scale. */
const val VOLUME_KEY_STEP = 5

class MainActivity : ComponentActivity() {
    private val container: AppContainer get() = (application as MeduApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = (application as MeduApp).container
        setContent {
            val settings by app.store.settings.collectAsStateWithLifecycle()
            MeduTheme(settings.theme, settings.accent) {
                val dark = C.p.dark
                LaunchedEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    enableEdgeToEdge(style, style)
                }
                Root(app)
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // Needed for the playback notification with its controls.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        container.player.connect()
        container.player.setForeground(true)
        container.fm.setForeground(true)
        // Opening the app: the socket may have died while the phone slept; reconnect it now.
        container.remoteLink?.poke("app opened", restartOpening = true)
        // While visible the service may enter the foreground; it then stays there after the screen locks.
        container.uiSeenAt.value = android.os.SystemClock.elapsedRealtime()
    }

    // The volume keys go to Android, which shows its own volume bar for whatever plays: this phone's
    // media volume, the picked output's own volume when that isn't Android's media output (see
    // OutputVolume), or the followed device's volume (the media session's remote volume, as with
    // Spotify Connect). The app adds no note of its own.

    override fun onStop() {
        container.player.setForeground(false)
        container.fm.setForeground(false)
        container.uiSeenAt.value = android.os.SystemClock.elapsedRealtime()
        super.onStop()
    }
}

// ---------------------------------------------------------------- navigation

sealed interface Route {
    data object Home : Route
    data object Library : Route
    data object Search : Route
    data object Albums : Route
    data object Artists : Route
    data object Playlists : Route
    data object Tracks : Route
    data object Favorites : Route
    data object History : Route
    data object Radio : Route
    data object Fm : Route
    data object Downloads : Route
    data object Settings : Route
    data class Album(val id: String) : Route
    data class Playlist(val id: String) : Route
    data class Artist(val id: String) : Route
    data class Similar(val id: String, val title: String) : Route
}

enum class Tab(val label: String, val icon: ImageVector, val root: Route) {
    Home("Home", Icons.Rounded.Home, Route.Home),
    Library("Library", Icons.Rounded.LibraryMusic, Route.Library),
    Search("Search", Icons.Rounded.Search, Route.Search),
}

/** A page in a tab's back stack; [depth] tells apart the same page opened twice in one stack. */
data class NavPage(val tab: Tab, val depth: Int, val route: Route) {
    val key: String get() = "${tab.name}/$depth/$route"
}

/** One back stack per tab, as in most music apps. */
class Nav {
    var tab by mutableStateOf(Tab.Home)
        private set
    private val stacks: Map<Tab, SnapshotStateList<Route>> = Tab.entries.associateWith { mutableStateListOf(it.root) }
    /** +1 when going deeper, -1 when going back; drives the slide direction. */
    var direction = 1
        private set
    var searchFocus by mutableStateOf(0)

    val stack: List<Route> get() = stacks.getValue(tab)
    val current: Route get() = stack.last()
    /** The page on screen: which tab, how deep, and what. Each one keeps its own saved state (scroll, tabs…). */
    val page: NavPage get() = NavPage(tab, stack.lastIndex, current)

    /** Told when a page leaves its stack for good, so its saved state can go too. */
    var onDrop: (NavPage) -> Unit = {}

    fun go(route: Route) {
        direction = 1
        stacks.getValue(tab).add(route)
    }

    private fun pop(s: SnapshotStateList<Route>, t: Tab) {
        onDrop(NavPage(t, s.lastIndex, s.last()))
        s.removeAt(s.lastIndex)
    }

    fun back(): Boolean {
        val s = stacks.getValue(tab)
        if (s.size > 1) {
            direction = -1
            pop(s, tab)
            return true
        }
        if (tab != Tab.Home) {
            direction = -1
            tab = Tab.Home
            return true
        }
        return false
    }

    fun select(t: Tab) {
        if (t == tab) {
            // Tapping the current tab again returns to its first page.
            val s = stacks.getValue(t)
            if (s.size > 1) {
                direction = -1
                while (s.size > 1) pop(s, t)
            } else if (t == Tab.Search) searchFocus++
            return
        }
        direction = 0
        tab = t
    }
}

/** What screens can ask the shell to do. */
class Actions(
    val nav: Nav,
    val app: AppContainer,
    val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
) {
    var trackMenu by mutableStateOf<TrackMenu?>(null)
    var mediaMenu by mutableStateOf<Media?>(null)
    var nowPlaying by mutableStateOf(false)
    /** The Devices sheet (MĒDU Party), when open. */
    var devices by mutableStateOf<DevicePick?>(null)
    /** Work under way, shown as a pill with a spinner ("Starting mix…" over the mix's name) until the next toast. */
    var busy by mutableStateOf<BusyNote?>(null)

    val backend: MusicBackend? get() = app.backend.value
    val player get() = app.player

    fun open(m: Media) = nav.go(
        when (m.kind) {
            pe.boniface.medu.data.MediaKind.Album -> Route.Album(m.id)
            pe.boniface.medu.data.MediaKind.Playlist -> Route.Playlist(m.id)
            pe.boniface.medu.data.MediaKind.Artist -> Route.Artist(m.id)
        }
    )

    fun toast(text: String) {
        busy = null
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    /** Run a server change in the background and report failures. */
    fun act(done: String? = null, block: suspend (MusicBackend) -> Unit) {
        val b = backend ?: return
        scope.launch {
            try {
                block(b)
                if (done != null) toast(done)
            } catch (e: Exception) {
                toast(e.message ?: "Something went wrong")
            }
        }
    }

    /** For a [track], the heart doubles as a "like" for MĒDU Server recommendations. */
    fun setFavorite(id: String, favorite: Boolean, track: Boolean = false, after: () -> Unit = {}) = act(if (favorite) "Added to Favorites" else "Removed from Favorites") {
        it.setFavorite(id, favorite)
        if (track && app.medu.value) scope.launch {
            runCatching { it.feedback(id, if (favorite) Rating.Like else Rating.Neutral) }
                .onFailure { e -> android.util.Log.w("MEDU", "MĒDU Server: feedback failed", e) }
        }
        player.updateFavorite(id, favorite)
        Memo.drop("favorites")
        after()
    }

    /** Queue tracks for offline use, as on the desktop app. */
    fun download(tracks: List<Track>) {
        if (app.store.settings.value.offline) return toast("Downloading needs a connection — turn off offline mode")
        val added = app.downloads.download(tracks)
        toast(
            when {
                tracks.isEmpty() -> "Nothing to download"
                added == 0 -> "Already downloaded"
                added == 1 -> "Downloading 1 track"
                else -> "Downloading $added tracks"
            }
        )
    }

    /**
     * "Start Mix": an endless mix on a MĒDU Server, else Jellyfin's Instant Mix.
     * [seed] is the track it started from, played first (cards have none). When the seed is
     * the song already playing it keeps playing and only what comes after it is replaced.
     */
    /**
     * Start a mix: "Starting mix…" with a spinner and its name until it plays, then its name.
     * A toast from [block] (nothing found, an error) replaces the spinner and stays.
     */
    private fun radioAct(title: String, from: MusicBackend? = backend, block: suspend (MusicBackend) -> Unit) {
        val b = from ?: return
        val name = radioName(title)
        val note = BusyNote("Starting mix…", name)
        busy = note
        scope.launch {
            try {
                block(b)
                if (busy === note) toast(name)
            } catch (e: Exception) {
                toast(e.message ?: "Couldn't start the mix")
            } finally {
                if (busy === note) busy = null
            }
        }
    }

    fun playStation(id: String, title: String, seed: Track? = null, from: MusicBackend? = backend) = radioAct(title, from) { b ->
        if (app.medu.value) {
            val radio = runCatching {
                val session = b.radioStart(id)
                session to b.radioNext(session, PlayerConnection.RADIO_BATCH)
            }
            radio.onFailure { android.util.Log.w("MEDU", "MĒDU Server: radio failed, using Instant Mix", it) }
            val (session, picks) = radio.getOrNull() ?: (null to null)
            if (session != null && picks != null && picks.tracks.isNotEmpty()) {
                if (keepsCurrent(player.state.value.track?.id, seed?.id)) {
                    player.replaceUpcoming(picks.tracks, source = PlaybackSource("Mix", title, id))
                } else {
                    player.play(listOfNotNull(seed) + picks.tracks.filter { it.id != seed?.id }, source = PlaybackSource("Mix", title, id))
                }
                // It keeps playing from the library it started in, whatever is selected later.
                player.startRadio(session, picks.exhausted, library = madeIn(b.session.libraryId))
                return@radioAct
            }
        }
        val mix = b.instantMix(id)
        when {
            mix.isEmpty() -> toast("No similar tracks found for $title")
            keepsCurrent(player.state.value.track?.id, seed?.id) -> player.replaceUpcoming(mix, source = PlaybackSource("Mix", title, id))
            else -> player.play(mix, source = PlaybackSource("Mix", title, id))
        }
    }

    /**
     * Play a radio and keep it for My radios / Recent radios. An artist's goes through
     * [playStation]; a sound's plays its vibe matches (shuffled, so each start differs) and then
     * carries on from the best match, endlessly. Same as the desktop app.
     */
    fun playRadio(station: SavedStation) {
        val scope = app.activityScope()
        // A saved radio plays from the library it was made in; a new one is made in the selected one.
        val selection = app.store.settings.value.libraryId
        val placed = station.libraryId?.let { station } ?: station.copy(libraryId = madeIn(selection))
        app.store.updateRadios(scope) { rememberStation(it, station, System.currentTimeMillis(), selection) }
        app.syncRadios()
        // Not said (saved before radios had a library): it plays from the selection, as before.
        val from = if (station.libraryId == null) backend else app.backendFor(station.libraryId)
        if (station.kind == "artist") return playStation(station.query, station.title, from = from)
        radioAct(station.title, from) { b ->
            val tracks = b.vibeSteered(station.query, station.steering, 60).tracks
            if (tracks.isEmpty()) return@radioAct toast("Nothing sounds like “${station.title}” yet")
            // No session is fine: the radio starts one when the matches run out.
            val session = runCatching { b.radioStart(tracks.first().id) }
                .onFailure { android.util.Log.w("MEDU", "MĒDU Server: radio session failed", it) }
                .getOrDefault("")
            val shuffled = tracks.shuffled()
            // Its thumbnail: the cover of the first song it plays.
            shuffled.first().imageUrl?.let { url ->
                app.store.updateRadios(scope) { list ->
                    // Played as placed; one saved before radios had a library may keep "not said".
                    val mine = list.firstOrNull { it.sameAs(placed) } ?: station
                    updateStation(list, mine) { it.copy(imageUrl = url) }
                }
                app.syncRadios()
            }
            player.play(shuffled.take(PlayerConnection.RADIO_BATCH), source = PlaybackSource("Mix", station.title, station.key))
            player.startRadio(session, false, shuffled.drop(PlayerConnection.RADIO_BATCH), library = madeIn(b.session.libraryId))
        }
    }

    /** Remove a radio here and, through the server, on the user's other devices. */
    fun forgetRadio(station: SavedStation) {
        app.store.updateRadios(app.activityScope()) { removeStation(it, station, System.currentTimeMillis()) }
        app.syncRadios()
    }

    /**
     * Picked [d] in the Devices sheet (one player per account: the music moves with the pick).
     * This phone ("Play here") moves the active device's queue and position here; another device
     * gets the music moved there and becomes the one this phone follows. With a [track]
     * ("Play on…") only that track plays there.
     */
    fun pickDevice(d: Device, all: List<Device>, track: Track?) = act { b ->
        val following = player.target.value
        val active = all.firstOrNull { it.id == player.activeId.value }
        if (track == null && !d.current && (d.online && d.controllable) && d.id != active?.id && d.id != following?.id) {
            // A station moves as a station: the device it goes to tunes in itself, never gets its song.
            val source = following?.let { f -> all.firstOrNull { it.id == f.id } } ?: if (player.local.track != null) all.firstOrNull { it.current } else active
            planFmMove(source ?: all.firstOrNull { it.current }, d, app.fm.tuned)?.let { return@act fmMoves().run(it) }
        }
        if (track != null) {
            if (!d.current && (!d.online || !d.controllable)) return@act toast("${d.name} can't be controlled")
            player.pinTo(d)
            player.play(listOf(track))
            // One player at a time: this phone stops when the song goes to another device.
            if (!d.current) player.pauseLocal()
            return@act
        }
        if (d.current) return@act playHere(b, all, from = following?.let { f -> all.firstOrNull { it.id == f.id } } ?: active?.takeIf { !it.current })
        if (!d.online || !d.controllable) return@act toast("${d.name} can't be controlled")
        if (d.id == active?.id || d.id == following?.id) {
            player.pinTo(d)
            return@act
        }
        val me = all.firstOrNull { it.current }
        val local = player.local
        val source = when {
            following != null -> all.firstOrNull { it.id == following.id }
            local.track != null -> me
            else -> active
        }
        // A second press while the music is on its way there would move it again, from an older place.
        if (movingTo == d.id) return@act
        // Show the pick at once; it holds until the server's active device agrees (or the move fails).
        player.pinTo(d)
        // Your music goes there: what plays (or waits) here or on the device followed; failing
        // that (nothing here, nothing followed) the account's last music, as the server shows it.
        val from = source?.takeIf { it.playing != null || it.current }
        val wasPlayingHere = from?.current == true && player.local.isPlaying
        // Silent here at once, not after the server has passed the music on (that took 9 s once).
        if (wasPlayingHere) player.pauseLocal()
        movingTo = d.id
        toast("Moving the music to ${d.name}")
        val moved = try { player.transfer(d, from) } finally { if (movingTo == d.id) movingTo = null }
        moved.onFailure {
            android.util.Log.i("MEDU", "Devices: transfer to ${d.name} failed (${it.message})")
            // Nothing anywhere to move (409): just control it from now on. Anything else: the move failed.
            if ((it as? pe.boniface.medu.data.ApiException)?.code == 409) return@act toast("Controlling ${d.name}")
            player.transferFailed()
            if (wasPlayingHere && !player.local.isPlaying) player.toggle()
            return@act toast("Could not move the music to ${d.name}: ${it.message ?: "no answer"}")
        }
        toast("Playing on ${d.name}")
    }

    /** The device the music is being moved to by a pick in the Devices sheet, while it is. */
    private var movingTo: String? = null

    /** "This phone · Play here": move what [from] plays (or played last) to this phone. */
    private suspend fun playHere(b: MusicBackend, all: List<Device>, from: Device?) {
        val me = all.firstOrNull { it.current }
        // A device on a station: tune in here, where the station has got to (never its song from a seek bar).
        // The server moves it, as it moves songs, so it knows where the station is going: taken
        // by this phone alone, the other device's "play here" a second later was answered with
        // "it is here already" and did nothing (2026-12-18 11:42:31). Only when the server can't
        // reach this phone does the phone take the station by itself.
        val station = me?.let { planFmMove(from, it, null) }
        player.pinTo(null)
        val resume = from?.playing ?: from?.resume
        if (from == null && player.local.track != null) {
            // Already here: just carry on.
            if (!player.local.isPlaying) player.toggle()
            return
        }
        // The queue as it is there, read before the move: the fallback below plays it here.
        val queue = from?.takeIf { station == null }?.let { f -> runCatching { b.deviceQueue(f) }.getOrNull() }
        if (me != null && app.store.settings.value.allowRemote) {
            // The server moves the music by pushing "play" down this phone's socket: make sure it's up.
            val link = app.remoteLink
            val reachable = link?.ensureLive(6_000) == true
            if (reachable) {
                val before = app.remotePlayAt.value
                val moved = player.transfer(me, from)
                // The server moved a station (the source was on one): tune in here, never play its song.
                moved.getOrNull()?.stationId?.let { id ->
                    if (!app.fm.isOn(id)) app.fm.tuneIn(id)
                    return
                }
                if (moved.isSuccess) {
                    // A 204 only means the server sent it; wait for it to land here.
                    val landed = kotlinx.coroutines.withTimeoutOrNull(5_000) { app.remotePlayAt.first { it > before } } != null
                    if (landed) return toast("Playing on this phone")
                    android.util.Log.i("MEDU", "Devices: the move was sent but never arrived; playing here directly")
                } else {
                    android.util.Log.i("MEDU", "Devices: transfer here failed (${moved.exceptionOrNull()?.message})")
                }
            } else {
                android.util.Log.i("MEDU", "Devices: socket not up; playing here directly")
            }
        }
        station?.let { return fmMoves().run(it) }
        // The server can't reach this phone: play the queue here, from where it was, and stop it there.
        if (resume == null && queue == null) return player.transferFailed()
        if (from?.playing != null) player.command(from, pe.boniface.medu.data.PartyAction.PAUSE)
        val position = resume?.positionMs ?: 0L
        if (queue != null && queue.tracks.isNotEmpty()) {
            val i = queue.index.coerceIn(0, queue.tracks.lastIndex)
            val samePlace = resume == null || queue.tracks[i].id == resume.track.id
            player.play(queue.tracks, startIndex = i, positionMs = if (samePlace) position else 0L)
        } else if (resume != null) {
            player.play(listOf(resume.track), positionMs = position)
        }
        toast("Playing on this phone")
    }

    /** A station picked in the browser stays on the destination already being controlled. */
    fun tuneFm(stationId: String) {
        val destination = player.target.value
        scope.launch {
            pe.boniface.medu.data.tuneFmAtDestination(
                stationId, destination,
                tuneHere = app.fm::tuneIn,
                tuneThere = player::tuneThere,
            ).onFailure { toast("Couldn't tune the radio on ${destination?.name ?: "this phone"}") }
        }
    }

    /** Moving a station between devices, with this app's effects. */
    private fun fmMoves() = pe.boniface.medu.data.FmMoves(
        tuneThere = { d, id -> player.tuneThere(d, id) },
        pause = { d -> player.command(d, pe.boniface.medu.data.PartyAction.PAUSE) },
        tuneHere = { id -> app.fm.tuneIn(id) },
        leaveHere = { player.pauseLocal() },
        follow = { d -> player.pinTo(d) },
        liveHere = { app.fm.tuned?.id },
        message = ::toast,
    )

    /** Move what [d] last played to this phone ("Continue here", "Continue where you left off"). */
    fun continueHere(d: Device, all: List<Device>) = act { b ->
        if (d.current) {
            // This phone's own last queue: it is still here, paused.
            player.pinTo(null)
            if (player.local.track != null) { if (!player.local.isPlaying) player.toggle(); return@act }
            d.resume?.let { r -> r.fm?.let { app.fm.tuneIn(it.id) } ?: player.play(listOf(r.track), positionMs = r.positionMs) }
            return@act
        }
        playHere(b, all, d)
    }

    /** Tell a MĒDU Server to play less like this track, and drop it from the picks. */
    fun notForMe(t: Track) = act("Got it — fewer like this") {
        it.feedback(t.id, Rating.Dislike)
        app.dislike(t.id)
        player.dropFromRadio(t.id)
    }
}

/** A track's long-press menu, with the list it was opened from. */
data class TrackMenu(
    val track: Track,
    val playlistId: String? = null,
    /** Set when opened from the queue, for Remove from Queue. */
    val queueIndex: Int? = null,
    /** Called after the track is removed from the list it was shown in. */
    val onRemoved: (() -> Unit)? = null,
)

val LocalActions = staticCompositionLocalOf<Actions> { error("no actions") }

@Composable
fun Root(app: AppContainer) {
    val backend by app.backend.collectAsStateWithLifecycle()
    AnimatedContent(backend == null, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) }, label = "auth") { signedOut ->
        if (signedOut) LoginScreen(app) else Shell(app)
    }
}

@Composable
private fun Shell(app: AppContainer) {
    val nav = remember { Nav() }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val actions = remember { Actions(nav, app, scope, snackbar) }
    // Only whether something is playing: the shell doesn't recompose for each change in the player.
    // The mini player and Now Playing read the player themselves ([ShownPlayer]), at once.
    val hasTrack by remember(app) { app.player.state.map { it.track != null }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(app.player.state.value.track != null)
    // Switching which device plays can leave a moment with no track (this phone stops before the
    // other device's state arrives). The mini player stays through such a gap instead of sliding
    // out and back in, which moved everything above it twice.
    var hadTrack by remember { mutableStateOf(false) }
    LaunchedEffect(hasTrack) {
        if (hasTrack) hadTrack = true
        else {
            kotlinx.coroutines.delay(3_000)
            hadTrack = false
        }
    }
    val miniShown = hasTrack || hadTrack
    val backend by app.backend.collectAsStateWithLifecycle()

    // A new server or library means every cached page is stale.
    LaunchedEffect(backend?.session?.key) { Memo.clear() }
    val signInExpired by app.signIn.expired.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.messages.collect { actions.toast(it) } }
    // Which songs are downloaded or waiting, and nothing else: a download's progress (every 256 KB)
    // doesn't recompose the whole app. Every change to either set still comes through at once.
    val marks by remember(app) {
        combine(app.downloads.entries, app.downloads.jobs) { entries, jobs -> downloadMarks(entries.keys, jobs) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(downloadMarks(app.downloads.entries.value.keys, app.downloads.jobs.value))

    BackHandler(enabled = actions.nowPlaying) { actions.nowPlaying = false }
    BackHandler(enabled = !actions.nowPlaying && (nav.stack.size > 1 || nav.tab != Tab.Home)) { nav.back() }

    CompositionLocalProvider(LocalActions provides actions, LocalDownloads provides marks) {
        Box(Modifier.fillMaxSize().background(C.p.bg)) {
            // The page ends at the tab bar and scrolls on behind the mini player, which floats over
            // its bottom; every page's list ends this much further down, so its last row can still
            // be scrolled clear of it. Nothing of the page shows under the tab bar.
            var chrome by remember { mutableIntStateOf(0) }
            var tabs by remember { mutableIntStateOf(0) }
            val chromePad = with(androidx.compose.ui.platform.LocalDensity.current) { chrome.toDp() }
            val tabsPad = with(androidx.compose.ui.platform.LocalDensity.current) { tabs.toDp() }
            Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                // The page fades away behind the mini player: fully shown down to its top, gone a
                // little before its bottom, so nothing shows between it and the tab bar. Only the
                // page, not the mini player or tabs; and only while something floats over it, so
                // with nothing playing the page draws without the extra layer.
                val fadePage = if (chromePad > 0.dp) {
                    Modifier.fadeBottom((chromePad - MiniMargin - Space.s).coerceAtLeast(Space.m), Space.s)
                } else Modifier
                Box(Modifier.fillMaxSize().then(fadePage).statusBarsPadding()) {
                    CompositionLocalProvider(LocalChromePad provides chromePad) {
                    // Every page in the back stacks keeps its state (scroll position, tabs, filters) while it
                    // is covered by deeper pages, so going back shows it exactly as it was left. A page that
                    // leaves its stack drops its state, so opening it again starts fresh.
                    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                    DisposableEffect(nav, saved) {
                        nav.onDrop = { saved.removeState(it.key) }
                        onDispose { nav.onDrop = {} }
                    }
                    AnimatedContent(
                        targetState = nav.page,
                        transitionSpec = {
                            val d = nav.direction
                            if (d == 0) fadeIn(tween(220)) togetherWith fadeOut(tween(120))
                            else (slideInHorizontally(tween(280)) { it / 5 * d } + fadeIn(tween(240))) togetherWith
                                (slideOutHorizontally(tween(280)) { -it / 8 * d } + fadeOut(tween(160)))
                        },
                        label = "page",
                    ) { page -> saved.SaveableStateProvider(page.key) { Page(page.route) } }
                    }
                }
                // Over the bottom of the page.
                Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { chrome = it.height }) {
                EchoBanners()
                // The exit animation draws the last state that had a track, not an empty box (UI-SPEC V12).
                AnimatedVisibility(miniShown, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    ShownPlayer(app) { MiniPlayer(it) { actions.nowPlaying = true } }
                }
                }
            }
                NavigationBar(containerColor = C.p.bg, tonalElevation = 0.dp, modifier = Modifier.onSizeChanged { tabs = it.height }.navigationBarsPadding().padding(0.dp)) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = nav.tab == t,
                            onClick = { nav.select(t) },
                            icon = { Icon(t.icon, null) },
                            label = { Text(t.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = C.p.onAccent,
                                selectedTextColor = C.p.accentInk,
                                indicatorColor = C.p.accent,
                                unselectedIconColor = C.p.textDim,
                                unselectedTextColor = C.p.textDim,
                            ),
                        )
                    }
                }
            }
            AnimatedVisibility(
                actions.nowPlaying && hasTrack,
                enter = slideInVertically(tween(340)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(280)) { it } + fadeOut(tween(250)),
            ) {
                ShownPlayer(app) { NowPlaying(it) { actions.nowPlaying = false } }
            }
            // A small pill that never blocks: it has no touch handling of its own (Material's
            // snackbar surface swallows taps), so whatever is under it still works.
            // Notes float just above the mini player (or the tab bar, with nothing playing), and
            // above the keyboard while it is up; over Now Playing, just above the system bar.
            // No notes over the open player.
            val playerOpen = actions.nowPlaying && hasTrack
            val noteInsets = androidx.compose.foundation.layout.WindowInsets.ime.union(
                if (actions.nowPlaying && hasTrack) androidx.compose.foundation.layout.WindowInsets.navigationBars
                else androidx.compose.foundation.layout.WindowInsets(bottom = chromePad + tabsPad)
            )
            actions.busy?.let { note ->
                BusyPill(
                    note,
                    Modifier.align(Alignment.BottomCenter).windowInsetsPadding(noteInsets).padding(bottom = Space.s)
                        .alpha(if (playerOpen) 0f else 1f),
                )
            }
            SnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).testTag("snackbar")
                    .windowInsetsPadding(noteInsets).padding(bottom = Space.s)
                    // Not over the player: the note still runs its time unseen, so it isn't shown late.
                    .alpha(if (playerOpen) 0f else 1f),
            ) { data ->
                Text(
                    data.visuals.message, color = C.p.text, style = Typo.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = Gutter).shadow(8.dp, RoundedCornerShape(percent = 50))
                        .background(C.p.menu, RoundedCornerShape(percent = 50))
                        .padding(horizontal = Space.l, vertical = Space.s),
                )
            }
            actions.trackMenu?.let { TrackSheet(it) { actions.trackMenu = null } }
            actions.mediaMenu?.let { MediaSheet(it) { actions.mediaMenu = null } }
            actions.devices?.let { DevicesSheet(it) { actions.devices = null } }
            if (signInExpired != null) SignInExpired(onSignIn = { app.signIn.dismiss(); app.signOut() }, onLater = app.signIn::dismiss)
        }
    }
}

/**
 * [state] while it has a track, else the last one that had: the mini player and Now Playing animate
 * out showing what was there, instead of an empty box (UI-SPEC V12).
 */
@Composable
fun lastWithTrack(state: PlayerUi): PlayerUi {
    val last = remember { arrayOf(state) }
    if (state.track != null) last[0] = state
    return if (state.track != null) state else last[0]
}

/** The player's state (the last one with a song, see [lastWithTrack]), read here rather than by the whole shell. */
@Composable
private fun ShownPlayer(app: AppContainer, content: @Composable (PlayerUi) -> Unit) {
    val player by app.player.state.collectAsStateWithLifecycle()
    content(lastWithTrack(player))
}

/** The server rejected this sign-in (a 401 anywhere): asked once, from one place, instead of an error per screen. */
@Composable
private fun SignInExpired(onSignIn: () -> Unit, onLater: () -> Unit) = AlertDialog(
    onDismissRequest = onLater,
    containerColor = C.p.menu,
    title = { Text("Sign in again", color = C.p.text) },
    text = { Text("The server no longer accepts this sign-in.", color = C.p.textDim) },
    confirmButton = { TextButton(onClick = onSignIn) { Text("Sign In", color = C.p.accentInk) } },
    dismissButton = { TextButton(onClick = onLater) { Text("Later", color = C.p.textDim) } },
)

@Composable
private fun Page(route: Route) {
    val offline = LocalActions.current.app.store.settings.collectAsStateWithLifecycle().value.offline
    when (route) {
        // Offline, Home is the downloaded music, as the desktop app opens its Downloaded page.
        Route.Home -> if (offline) DownloadsScreen(root = true) else HomeScreen()
        Route.Downloads -> DownloadsScreen()
        Route.Library -> LibraryScreen()
        Route.Search -> SearchScreen()
        Route.Albums -> AlbumsScreen()
        Route.Artists -> GridScreen("Artists", "artists") { it.artists() }
        Route.Playlists -> PlaylistsScreen()
        Route.Tracks -> TracksScreen()
        Route.Favorites -> FavoritesScreen()
        Route.History -> HistoryScreen()
        Route.Radio -> RadioScreen()
        Route.Fm -> FmScreen()
        Route.Settings -> SettingsScreen()
        is Route.Album -> CollectionScreen(route.id, playlist = false)
        is Route.Playlist -> CollectionScreen(route.id, playlist = true)
        is Route.Artist -> ArtistScreen(route.id)
        is Route.Similar -> SimilarScreen(route.id, route.title)
    }
}

/** A [BusyPill]'s lines. Compared by identity, so a newer note with the same text still wins. */
class BusyNote(val text: String, val detail: String = "")

/** "Rainy evening" → "Rainy evening mix"; a title already ending in "mix" stays. Same as the desktop app. */
fun radioName(title: String): String = title.trim().let { if (it.endsWith("mix", ignoreCase = true)) it else "$it mix" }

/** The snackbar's pill with a spinner in front and an optional second, quieter line. */
@Composable
fun BusyPill(note: BusyNote, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(
        modifier.testTag("busy").padding(horizontal = Gutter).clip(RoundedCornerShape(percent = 50))
            .shadow(8.dp, RoundedCornerShape(percent = 50)).background(C.p.menu, RoundedCornerShape(percent = 50))
            .padding(start = Space.m, end = Space.l, top = Space.s, bottom = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(
            Modifier.size(18.dp), color = C.p.accent, strokeWidth = 2.dp, trackColor = Color.Transparent,
        )
        androidx.compose.foundation.layout.Spacer(Modifier.width(Space.s))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(note.text, color = C.p.text, style = Typo.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note.detail.isNotEmpty()) {
                Text(note.detail, color = C.p.textDim, style = Typo.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** How far the mini player and the tab bar reach up over the page: a page's list ends this much lower, to scroll clear of them. */
val LocalChromePad = androidx.compose.runtime.compositionLocalOf { 0.dp }
