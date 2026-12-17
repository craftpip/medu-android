package pe.boniface.medu.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pe.boniface.medu.api.ConnectApi
import pe.boniface.medu.app.Session
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.LastState
import pe.boniface.medu.data.PartyAction
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.stepVolume
import pe.boniface.medu.connect.Pending.Field as F

/** Time for the connect state: elapsed ms (positions, deadlines) and epoch seconds (the server's last_seen). */
interface ConnectClock {
    fun elapsedMs(): Long
    fun epochSec(): Double

    object System : ConnectClock {
        override fun elapsedMs(): Long = android.os.SystemClock.elapsedRealtime()
        override fun epochSec(): Double = java.lang.System.currentTimeMillis() / 1000.0
    }
}

/**
 * One player per account (plans/one-player.md): follows the account's active device and sends it
 * this phone's commands. The decisions are the pure [reduce]; this class runs the effects:
 * - the [DeviceRepository] feed, restarted only when the sign-in changes (not the library, and
 *   not the backend object, which is rebuilt when the MĒDU probe answers);
 * - commands through one ordered [CommandQueue] (volume, play/pause, seek, shuffle and repeat
 *   bursts merged), each shown as [Pending] until a device list confirms it;
 * - transfers, through the same queue, as a [PendingTransfer] in the state;
 * - the followed device's queue (fetched again per device, track and queue length, at most
 *   every 2 s: [QueueFetcher]) and its
 *   tracks hydrated from the library ([tracks]), so its own cover shows, not the album's.
 *
 * [session] is null when signed out or in offline mode. Runs on [scope], which must be
 * single-threaded (Main); call everything from it.
 */
class ConnectManager(
    private val scope: CoroutineScope,
    session: StateFlow<Session?>,
    private val apiFor: (Session) -> ConnectApi,
    sockets: DeviceSockets,
    /** The socket refused this sign-in: the app's 401 handler (SignInGuard). */
    onAuthFailure: (Session) -> Unit,
    /** Tracks by id from the library, for hydrating the followed device's tracks. */
    private val tracks: suspend (Session, List<String>) -> List<Track> = { _, _ -> emptyList() },
    /** A short notice for the user. */
    private val notify: (String) -> Unit = {},
    private val clock: ConnectClock = ConnectClock.System,
    private val log: (String) -> Unit = {},
    pollMs: Long = DeviceRepository.POLL_MS,
    reconnectMs: (Int) -> Long = { pe.boniface.medu.player.reconnectDelay(it) * 1000 },
    /** After a command, ask for the list this much later when the socket won't push it. */
    private val refreshAfterMs: Long = 700,
) {
    private val _state = MutableStateFlow(ConnectState())
    val state: StateFlow<ConnectState> = _state

    private val _devices = MutableStateFlow<DeviceList?>(null)
    /** The account's devices, as last pushed or polled; null until the first list. */
    val devices: StateFlow<DeviceList?> = _devices

    private val _activeId = MutableStateFlow<String?>(null)
    /** The account's active device (the server's, or worked out here when it doesn't say). */
    val activeId: StateFlow<String?> = _activeId

    private val _target = MutableStateFlow<Device?>(null)
    /** The device this phone follows (shows and controls), or null for this phone itself. */
    val target: StateFlow<Device?> = _target

    private val _remote = MutableStateFlow<RemoteState?>(null)
    /** How the followed device is shown, with the commands still on their way; null while local. */
    val remote: StateFlow<RemoteState?> = _remote

    private val _idle = MutableStateFlow<IdleView?>(null)
    /**
     * The account's last state while this phone follows no one and nothing is active
     * ([shownLastState]): the player shows it, and play continues it here ([resumeHere]).
     */
    val idle: StateFlow<IdleView?> = _idle
    private var ownQueue = false
    private var lastLogged: String? = null

    private var current: Session? = null
    private var api: ConnectApi? = null
    private var pending: Pending? = null
    private val commands = CommandQueue(scope)
    private val repo = DeviceRepository(scope, sockets, ::onList, onAuthFailure, log, pollMs, reconnectMs)
    private var foreground = false
    private var reachable = false
    /** Music plays here, or a station is on: the feed stays up with the app out of sight, so another device can change the station. */
    private var playingHere = false
    private var watchers = 0
    private var tick: Job? = null
    private var tickAt: Long? = null

    /** Whether the feed is live over the socket (tests and the log). */
    val live: Boolean get() = repo.live
    val feedRunning: Boolean get() = repo.running

    init {
        scope.launch {
            // The sign-in, not the library: a library switch keeps the feed and what is followed.
            session.map { it?.copy(libraryId = null) }.distinctUntilChanged().collect { s ->
                log("Connect: session ${s ?: "none"}")
                commands.clear()
                pending = null
                queues.reset()
                current = s
                api = s?.let(apiFor)
                dispatch(ConnectEvent.Reset(auto = s?.isMedu == true))
                updateFeed()
            }
        }
    }

    // ------------------------------------------------------------ inputs

    /** The app is visible (the feed runs on a MĒDU Server) or not. */
    fun setForeground(on: Boolean) {
        foreground = on
        updateFeed()
    }

    /** This phone plays music, or is on a station (screen locked or app minimised included). */
    fun setPlayingHere(on: Boolean) {
        if (playingHere == on) return
        playingHere = on
        updateFeed()
    }

    /**
     * Other devices may send music here although nothing plays and the screen is off: a station
     * comes in the device list, so the phone keeps listening to it as long as it can be picked.
     */
    fun setReachable(on: Boolean) {
        if (reachable == on) return
        reachable = on
        updateFeed()
    }

    /** The device sheet or Now Playing is open: on plain Jellyfin, poll the sessions meanwhile. */
    fun watchClosely(on: Boolean) {
        watchers = (watchers + if (on) 1 else -1).coerceAtLeast(0)
        updateFeed()
    }

    /** Fetch the list now, even while the socket pushes it (the device sheet opening); the failure, if any. */
    suspend fun fetchNow(): Throwable? = repo.fetchNow()

    /** This phone's ExoPlayer is playing (true even while the media session shows another device). */
    fun localPlaying(on: Boolean) = dispatch(ConnectEvent.LocalPlayingChanged(on, clock.elapsedMs()))

    /**
     * The user picked where music plays: [device] another device, or null (or this phone) for
     * "Play here". The pick holds until the server's active device agrees, [transferFailed], another
     * device becomes active, or [TRANSFER_TIMEOUT_MS] pass (then a notice says so).
     */
    fun pick(device: Device?) {
        val now = clock.elapsedMs()
        dispatch(if (device == null || device.current) ConnectEvent.PlayHere(now) else ConnectEvent.PickDevice(device.id, now))
        repo.refresh()
    }

    /** The transfer for the last [pick] failed: stop holding it. */
    fun transferFailed() = dispatch(ConnectEvent.TransferFailed(clock.elapsedMs()))

    /** The user stopped playback: drop any pending move. */
    fun stop() = dispatch(ConnectEvent.Stop(clock.elapsedMs()))

    /** This phone's own player has a queue (then its own last state is shown from it, not from the server). */
    fun setOwnQueue(has: Boolean) {
        if (has == ownQueue) return
        ownQueue = has
        refreshView()
    }

    /**
     * Play the account's last state ([idle]) on this phone: `POST /devices/transfer {"to": me}`
     * with no `from`, so the server moves exactly the state it shows. [fallback] plays that state
     * here itself (with the device's queue when [lastQueue] can get it) when the server can't:
     * remote control off here, this phone not in the list or not reachable ([reachable]: its
     * socket is up, so the server's "play" can arrive), or the move failed.
     *
     * One press, one attempt: a call within [RESUME_GUARD_MS] of a fallback is ignored, so a
     * fallback whose Play comes back here (through the media session) can't go round again
     * (the play/stop loop of 2026-11-20).
     */
    fun resumeHere(remoteAllowed: Boolean, reachable: suspend () -> Boolean = { true }, fallback: (LastState) -> Unit) {
        val last = _idle.value?.state ?: return
        if (_idle.value?.resuming == true || resolving) return
        val now = clock.elapsedMs()
        fellBackAt?.let { at ->
            if (now - at < RESUME_GUARD_MS) return log("Connect: resume here ignored (fell back ${now - at} ms ago)")
        }
        val me = _state.value.list?.me
        fun fallBack(why: String) {
            log("Connect: resume here falls back to playing here ($why)")
            fellBackAt = clock.elapsedMs()
            fallback(last)
        }
        if (me == null || !remoteAllowed) return fallBack(if (me == null) "this phone isn't in the device list" else "remote control is off")
        resolving = true
        dispatch(ConnectEvent.PlayHere(clock.elapsedMs()))
        scope.launch {
            try {
                if (!reachable()) {
                    dispatch(ConnectEvent.TransferFailed(clock.elapsedMs()))
                    return@launch fallBack("the server can't reach this phone")
                }
                val moved = transfer(me, null)
                moved.onFailure {
                    log("Connect: resume here failed (${it.message})")
                    if (it is kotlinx.coroutines.CancellationException) return@launch
                    dispatch(ConnectEvent.TransferFailed(clock.elapsedMs()))
                    fallBack("the move failed")
                }
            } finally {
                resolving = false
            }
        }
    }

    /** A [resumeHere] is being worked out (reachability, the transfer call). */
    private var resolving = false
    /** When [resumeHere] last fell back to playing here (elapsed ms). */
    private var fellBackAt: Long? = null

    /**
     * The queue [last] was played from, as the server recorded it for that device (null when it
     * can't say), so a fallback continues the whole queue, not just the one song.
     */
    suspend fun lastQueue(last: LastState): pe.boniface.medu.data.DeviceQueue? {
        val a = api ?: return null
        val d = _state.value.list?.byId(last.deviceId) ?: return null
        return runCatching { kotlinx.coroutines.withTimeoutOrNull(4_000) { a.deviceQueue(d) } }.getOrNull()
            ?.takeIf { q -> q.tracks.getOrNull(q.index)?.id == last.track.id }
    }

    /** A favourite changed: the followed or last-state track shows it too. */
    fun noteFavorite(id: String, favorite: Boolean) {
        fullTracks[id]?.let { fullTracks[id] = it.copy(favorite = favorite) }
        _remote.value?.let { r -> if (r.track?.id == id) _remote.value = r.copy(track = r.track.copy(favorite = favorite)) }
        refreshView()
    }

    /** Forget an offline device (`DELETE /devices/{id}`), then show the list without it. */
    suspend fun forget(device: Device): Result<Unit> {
        val a = api ?: return Result.failure(IllegalStateException("Not signed in"))
        val r = runCatching { a.forget(device) }
        if (r.isSuccess) repo.fetchNow()
        return r
    }

    /** Move what [from] plays to [to] (`POST /devices/transfer`), in order with the commands. */
    suspend fun transfer(to: Device, from: Device?): Result<pe.boniface.medu.data.Moved> {
        val a = api ?: return Result.failure(IllegalStateException("Not signed in"))
        val done = CompletableDeferred<Result<pe.boniface.medu.data.Moved>>()
        var moved = pe.boniface.medu.data.Moved()
        commands.submit(CommandQueue.Op(
            null, "transfer to ${to.name}", { moved = a.moveTo(to, from) },
            dropped = { done.complete(Result.failure(kotlinx.coroutines.CancellationException("Signed out"))) },
        ) { e ->
            done.complete(if (e == null) Result.success(moved) else Result.failure(e))
            afterCommand()
        })
        return done.await()
    }

    /** Ask [device] to tune in to MĒDU FM station [stationId] (a station moving there), in order with the commands. */
    suspend fun tune(device: Device, stationId: String): Result<Unit> {
        val a = api ?: return Result.failure(IllegalStateException("Not signed in"))
        val done = CompletableDeferred<Result<Unit>>()
        commands.submit(CommandQueue.Op(
            null, "tune ${device.name} to $stationId", { a.tune(device, stationId) },
            dropped = { done.complete(Result.failure(kotlinx.coroutines.CancellationException("Signed out"))) },
        ) { e ->
            done.complete(if (e == null) Result.success(Unit) else Result.failure(e))
            afterCommand()
        })
        return done.await()
    }

    // ------------------------------------------------------------ commands to the followed device

    /** Position of the followed device's song now, or null while local. */
    fun position(): Long? = _remote.value?.position(clock.elapsedMs())

    fun togglePlay() {
        val r = _remote.value ?: return
        setPlaying(!r.playing)
    }

    /** Play or pause the followed device. Sent as pause/resume (not a toggle), so a burst of taps merges to the last. */
    fun setPlaying(on: Boolean) {
        val r = _remote.value ?: return
        val now = clock.elapsedMs()
        // Frozen (or moving on) from where it is now, until the device reports it.
        want(r.device) { it.copy(playing = Wanted(on, now + QUEUED_HOLD_MS), seek = Wanted(Seek(r.position(now), now), now + QUEUED_HOLD_MS)) }
        send(r.device, if (on) PartyAction.RESUME else PartyAction.PAUSE, key = "playstate", fields = setOf(F.Playing, F.Seek))
    }

    fun seekTo(ms: Long) {
        val r = _remote.value ?: return
        val now = clock.elapsedMs()
        want(r.device) { it.copy(seek = Wanted(Seek(ms, now), now + QUEUED_HOLD_MS)) }
        send(r.device, PartyAction.SEEK, positionMs = ms, key = "seek", fields = setOf(F.Seek))
    }

    fun next() = _remote.value?.let { send(it.device, PartyAction.NEXT) }
    fun previous() = _remote.value?.let { send(it.device, PartyAction.PREVIOUS) }

    /** Set the followed device's volume (0–100). A dragged slider sends the first value, then the latest. */
    fun setVolume(percent: Int) {
        val r = _remote.value ?: return
        val v = percent.coerceIn(0, 100)
        val now = clock.elapsedMs()
        want(r.device) { it.copy(volume = Wanted(v, now + QUEUED_HOLD_MS), muted = null) }
        send(r.device, PartyAction.VOLUME, volume = v, key = "volume", fields = setOf(F.Volume))
    }

    /** A volume key while following: the new level, or null (with a notice) when the device doesn't say. */
    fun stepVolume(by: Int): Int? {
        val r = _remote.value ?: return null
        val v = stepVolume(r.volume, by)
        if (v == null) {
            notify("${r.device.name} doesn't report its volume")
            return null
        }
        setVolume(v)
        return v
    }

    fun toggleMute() {
        val r = _remote.value ?: return
        val now = clock.elapsedMs()
        want(r.device) { it.copy(muted = Wanted(!r.muted, now + QUEUED_HOLD_MS)) }
        send(r.device, PartyAction.TOGGLE_MUTE, fields = setOf(F.Muted))
    }

    fun setShuffle(on: Boolean) {
        val r = _remote.value ?: return
        val now = clock.elapsedMs()
        want(r.device) { it.copy(shuffle = Wanted(on, now + QUEUED_HOLD_MS)) }
        send(r.device, PartyAction.SHUFFLE, on = on, key = "shuffle", fields = setOf(F.Shuffle))
    }

    /** Player.REPEAT_MODE_* on the followed device. */
    fun setRepeat(mode: Int) {
        val r = _remote.value ?: return
        if (r.repeatMode == mode) return
        val now = clock.elapsedMs()
        want(r.device) { it.copy(repeat = Wanted(mode, now + QUEUED_HOLD_MS)) }
        send(r.device, PartyAction.REPEAT, repeatMode = mode, key = "repeat", fields = setOf(F.Repeat))
    }

    /** play / play_next / play_last on the followed device (ids already windowed to at most 200). */
    fun play(action: String, ids: List<String>, startIndex: Int = 0, positionMs: Long? = null) {
        val r = _remote.value ?: return
        send(r.device, action, positionMs = positionMs, itemIds = ids, startIndex = startIndex)
    }

    /**
     * Jump to entry [index] of the followed device's queue window: `queue_jump` with its queue
     * index (the server plays its recorded queue from there), else, on servers without it, `play`
     * with the window's ids from that entry.
     */
    fun jump(queue: pe.boniface.medu.data.DeviceQueue, index: Int) {
        val r = _remote.value ?: return
        val a = api ?: return
        if (index !in queue.tracks.indices) return
        val absolute = queue.absoluteIndex(index)
        val (ids, start) = pe.boniface.medu.data.playWindow(queue.tracks.map { it.id }, index)
        val d = r.device
        val label = "queue_jump → ${d.name}"
        commands.submit(CommandQueue.Op("${d.id}/jump", label, {
            val jumped = absolute != null && runCatching { a.queueJump(d, absolute) }.fold({ true }) { e ->
                // An older server (unknown action) or one that no longer knows the queue: play the window instead.
                if (e is pe.boniface.medu.data.ApiException && e.code in 400..599 && e.code != 401 && e.code != 403) {
                    log("Connect: queue_jump refused (${e.code} ${e.message}); playing the window")
                    false
                } else throw e
            }
            if (!jumped) a.command(d, PartyAction.PLAY, null, null, ids, start)
        }) { e ->
            if (e != null) {
                log("Connect: $label failed (${e.message})")
                notify(e.message ?: "${d.name} didn't answer")
            }
            refreshView()
            afterCommand()
        })
    }

    /** A command to any device (e.g. pausing the one the music was moved from), in order with the rest. */
    fun command(device: Device, action: String) = send(device, action)

    private fun want(d: Device, change: (Pending) -> Pending) {
        pending = change(pending?.takeIf { it.deviceId == d.id } ?: Pending(d.id))
        refreshView()
    }

    private fun send(
        d: Device, action: String, positionMs: Long? = null, volume: Int? = null, itemIds: List<String> = emptyList(),
        startIndex: Int = 0, on: Boolean? = null, repeatMode: Int? = null, key: String? = null,
        /** The [Pending] values this command is meant to bring about. */
        fields: Set<F> = emptySet(),
    ) {
        val a = api ?: return
        val label = "$action → ${d.name}"
        commands.submit(CommandQueue.Op(key?.let { "${d.id}/$it" }, label, {
            a.command(d, action, positionMs, volume, itemIds, startIndex, on, repeatMode)
        }) { e ->
            val p = pending?.takeIf { it.deviceId == d.id && fields.isNotEmpty() }
            if (e != null) {
                log("Connect: $label failed (${e.message})")
                notify(e.message ?: "${d.name} didn't answer")
            }
            // Sent: give the device a moment to report it. Failed: show its own state again.
            if (p != null) pending = p.settle(fields, if (e == null) clock.elapsedMs() + Pending.HOLD_MS else null)
            refreshView()
            afterCommand()
        })
    }

    /** The device needs a moment to act; the socket pushes what it did, or else we ask. */
    private fun afterCommand() {
        if (repo.live) return
        scope.launch {
            delay(refreshAfterMs)
            repo.refresh()
        }
    }

    // ------------------------------------------------------------ the reducer and its effects

    private fun onList(list: DeviceList, source: String, seq: Long) {
        val before = _state.value.activeId
        dispatch(ConnectEvent.DevicesReceived(list, seq, clock.elapsedMs(), clock.epochSec()))
        val after = _state.value.activeId
        if (before != after) log("Connect: active $before -> $after ($source #$seq)")
        val last = list.lastState?.let { "${it.track.title} on ${it.deviceName}${if (it.paused) " (paused)" else ""}" }
        if (last != lastLogged) {
            lastLogged = last
            log("Connect: last state ${last ?: "none"} ($source #$seq, reported=${list.lastStateReported}); shown=${_idle.value?.state?.track?.title}")
        }
    }

    private fun dispatch(e: ConnectEvent) {
        val before = _state.value
        val step = reduce(before, e)
        val s = step.state
        _state.value = s
        if (s.mode != before.mode) log("Connect: ${before.mode} -> ${s.mode}: ${step.reason}")
        step.ended?.let { log("Connect: transfer ${before.transfer} ended: $it") }
        for (n in step.notices) notify(n.text)
        _devices.value = s.list
        _activeId.value = s.activeId
        if (s.followingId != before.followingId) {
            // Another device (or none): what was on its way to the old one no longer applies.
            pending = null
            commands.clear()
            queues.reset()
        }
        _target.value = s.following
        refreshView()
        if ((s.followingId == null) != (before.followingId == null)) updateFeed()
    }

    private fun refreshView() {
        val s = _state.value
        val d = s.following
        val last = shownLastState(s, ownQueue)
        _idle.value = last?.let { l ->
            l.track.id.let { if (it !in fullTracks) fetchTrack(it) }
            IdleView(l.copy(track = shown(l.track)), resuming = s.transfer?.let { it.to == null } == true)
        }
        if (d == null) {
            _remote.value = null
            scheduleTick()
            return
        }
        val now = clock.elapsedMs()
        pending = pending?.reconcile(d, s.listAtMs, now)?.takeUnless { it.empty }
        _remote.value = remoteView(d, s.listAtMs, _remote.value, pending, ::shown, now)
        queues.onDevice(d)
        d.playing?.track?.let { if (it.id !in fullTracks) fetchTrack(it.id) }
        scheduleTick()
    }

    /** A Tick at the next transfer, grace or pending-command deadline. */
    private fun scheduleTick() {
        val at = listOfNotNull(nextDeadline(_state.value), pending?.nextDeadline).minOrNull()
        if (at == tickAt && tick?.isActive == true) return
        tick?.cancel()
        tickAt = at
        if (at == null) return
        tick = scope.launch {
            delay((at - clock.elapsedMs()).coerceAtLeast(0) + 1)
            tickAt = null
            dispatch(ConnectEvent.Tick(clock.elapsedMs()))
        }
    }

    /**
     * MĒDU Server: listen while the app is visible, follows a device, or plays here (a station
     * moved or changed from another device arrives on this feed, locked or not). Plain Jellyfin:
     * poll only while needed.
     */
    private fun updateFeed() {
        val s = current
        val a = api
        val following = _state.value.followingId != null
        val socket = a?.devicesSocketUrl() != null
        val want = s != null && if (socket) foreground || following || playingHere || reachable else following || watchers > 0
        repo.run(if (want) s else null, a)
    }

    // ------------------------------------------------------------ hydration: the followed device's tracks and queue

    /**
     * How a followed device's track is shown: hydrated from the library (its own cover, favourite,
     * artist link) once known; until then without art (a placeholder, not the album's cover, which
     * may be another song's); and with the device list's art if the track can't be fetched.
     */
    private fun shown(t: Track): Track = known(t) ?: if (t.id in unfetchable) t else t.copy(imageUrl = null)

    private val fullTracks = object : LinkedHashMap<String, Track>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>?) = size > 200
    }

    private fun known(t: Track): Track? = fullTracks[t.id]?.let { f ->
        t.copy(imageUrl = f.imageUrl ?: t.imageUrl, artistId = t.artistId ?: f.artistId, favorite = f.favorite)
    }

    private val fetchingTracks = HashSet<String>()
    /** Tracks the library wouldn't return after every retry: shown with the device list's art. */
    private val unfetchable = HashSet<String>()

    /** Fetch a followed track once (retrying a failure after 1, 3 and 10 s). */
    private fun fetchTrack(id: String) {
        val s = current ?: return
        if (id in unfetchable || !fetchingTracks.add(id)) return
        scope.launch {
            var t: Track? = null
            for (wait in TRACK_RETRY_MS) {
                if (wait > 0) delay(wait)
                // Moved on to another track (or stopped following): don't keep asking.
                if (wait > 0 && _remote.value?.track?.id != id && _idle.value?.state?.track?.id != id) break
                t = runCatching { tracks(s, listOf(id)) }
                    .onFailure { log("Connect: track $id not loaded (${it.message})") }
                    .getOrNull()?.firstOrNull()
                if (t != null) break
            }
            fetchingTracks.remove(id)
            if (current != s) return@launch
            if (t == null) {
                if (_remote.value?.track?.id == id || _idle.value?.state?.track?.id == id) unfetchable += id
            } else fullTracks[id] = t
            refreshView()
        }
    }

    /** The followed device's queue: fetched only when it can have changed, at most every 2 s ([QueueFetcher]). */
    private val queues = QueueFetcher(scope, clock, fetch = { d -> api?.deviceQueue(d) }, onQueue = ::gotQueue, log = log)

    private fun gotQueue(d: Device, q: pe.boniface.medu.data.DeviceQueue) {
        // The queue's tracks come with their own art: no need to fetch them one by one.
        for (t in q.tracks) if (t.id !in fullTracks) fullTracks[t.id] = t
        val r = _remote.value ?: return
        if (r.device.id == d.id) {
            _remote.value = r.copy(queue = q)
            refreshView()
        }
    }

    /** The queue view opened: fetch the followed device's queue again if the copy here is older than 10 s. */
    fun queueOpened() {
        _state.value.following?.let(queues::opened)
    }

    companion object {
        /** How long a command waiting in the queue is shown before the device's report wins anyway. */
        const val QUEUED_HOLD_MS = 15_000L
        /** After a [resumeHere] fell back to playing here, further presses are ignored this long. */
        const val RESUME_GUARD_MS = 3_000L
        private val TRACK_RETRY_MS = longArrayOf(0, 1_000, 3_000, 10_000)
    }
}

/** The account's last state as the player shows it; [resuming]: "play here" for it is on its way. */
data class IdleView(val state: LastState, val resuming: Boolean = false)
