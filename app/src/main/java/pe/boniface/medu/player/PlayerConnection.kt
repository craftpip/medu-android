package pe.boniface.medu.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.connect.RemoteState
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.PartyAction
import pe.boniface.medu.data.SavedRadio
import pe.boniface.medu.data.PlaybackSource
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.madeIn
import pe.boniface.medu.data.playWindow

data class PlayerUi(
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    /** Player.REPEAT_MODE_OFF / ONE / ALL */
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val index: Int = 0,
    val queue: List<Track> = emptyList(),
    val error: String? = null,
    /** When the sleep timer stops playback (epoch ms), or 0. */
    val sleepAt: Long = 0,
    /** What is actually playing, e.g. "FLAC · 24-bit · 96 kHz"; null until the stream is known. */
    val quality: String? = null,
    /** An endless MĒDU Server radio keeps the queue going. */
    val radio: Boolean = false,
    val source: PlaybackSource? = null,
    /** The song on this phone is a station's (it may be between stations, nothing live for a moment). */
    val onStation: Boolean = false,
    /** Set while this phone is a remote for another device; the fields above then describe that device. */
    val remote: RemoteState? = null,
    /**
     * Set while nothing is active and the account's last state is shown (G2/G3): the fields above
     * describe it, paused, and play continues it on this phone.
     */
    val resume: pe.boniface.medu.data.LastState? = null,
) {
    val upcoming: List<Track> get() = if (queue.isEmpty()) emptyList() else queue.drop(index + 1)
    val history: List<Track> get() = queue.take(index)
}

/** UI-side handle on [PlaybackService]. */
class PlayerConnection(private val context: Context, private val app: AppContainer) {
    private val _state = MutableStateFlow(PlayerUi())
    /** What the UI shows: this phone's player, or the device it controls. */
    val state: StateFlow<PlayerUi> = _state
    /** This phone's own player. */
    private var localUi = PlayerUi()
        set(v) {
            field = v
            emit()
        }

    private fun emit() {
        val l = localUi
        val r = remote
        val q = r?.liveQueue
        val idle = if (r == null) connect.idle.value else null
        _state.value = if (idle != null) l.copy(
            track = idle.state.track, isPlaying = false, buffering = idle.resuming, durationMs = idle.state.track.durationMs,
            shuffle = idle.state.shuffle, repeatMode = idle.state.repeatMode, index = 0, queue = listOf(idle.state.track),
            error = null, quality = null, radio = false, source = null, remote = null, resume = idle.state,
        ) else if (r == null) l else l.copy(
            track = r.track, isPlaying = r.playing, buffering = false, durationMs = r.track?.durationMs ?: 0,
            shuffle = r.shuffle, repeatMode = r.repeatMode,
            index = q?.index ?: 0, queue = q?.tracks ?: listOfNotNull(r.track),
            error = null, quality = null, radio = false, source = null, remote = r,
        )
    }
    private var controller: MediaController? = null
    private val pending = ArrayList<MediaController.() -> Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sleepJob: Job? = null

    /** An endless MĒDU Server radio: the queue is topped up as it runs low. */
    private class Radio(
        /** Server session; empty until one is started. */
        var session: String,
        /** The session has nothing more: the next top-up starts a new one from a recent song. */
        var exhausted: Boolean,
        /** Tracks waiting to be queued before asking the server (a vibe radio's other matches). */
        val backlog: ArrayDeque<Track> = ArrayDeque(),
        var fetching: Boolean = false,
        /** Top-ups in a row that found nothing new; the radio stops after a few. */
        var dry: Int = 0,
        /** The library it plays from ("" = All Libraries): a new session starts there, whatever is selected. */
        val library: String = "",
    )
    private var radio: Radio? = null

    /** The queue in its unshuffled order, while shuffle is on. */
    private var original: List<Track>? = null

    private val listener = object : Player.Listener {
        // The queue is read again only when the player says its items changed (added, removed,
        // moved or replaced, here or by another device through the session); every other event
        // (play, pause, buffering, a seek) still publishes at once, with the queue as it was.
        override fun onEvents(player: Player, events: Player.Events) = publish(
            queueChanged = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED),
        )
    }

    fun connect() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            pending.forEach { it(c) }
            pending.clear()
            publish()
        }, ContextCompat.getMainExecutor(context))
    }

    /** Run [block] on this phone's own player ([localPlayer]), connecting to the service first if needed. */
    private fun withController(block: Player.() -> Unit) {
        val c = controller
        if (c != null) block(localPlayer(c)) else {
            pending += { block(localPlayer(this)) }
            connect()
        }
    }

    /**
     * Where this phone's own playback commands go: the controller, except while the media session
     * holds [RemoteDevicePlayer] for the account's last state (nothing followed). The controller
     * then reaches that stand-in, which drops the queue (it has no such commands) and answers Play
     * with [resumeHere]; a resume that fell back to playing here went round that way forever (the
     * play/stop loop of 2026-11-20), and a song tapped in the library played the last state instead.
     */
    private fun localPlayer(c: MediaController): Player =
        localCommandTarget(following = remote != null, standIn = standIn(c), c, app.localPlayer)

    /**
     * The media session holds [RemoteDevicePlayer] (or is about to): while following another device
     * (its remote device info), and while the account's last state is shown ([idle]: the stand-in then
     * reports a local device, so its device info can't tell). This phone's own player reports a
     * remote device too while it plays through an output that isn't Android's media output (see
     * OutputVolume), so that alone doesn't mean the stand-in.
     */
    private fun standIn(c: MediaController): Boolean =
        idle || c.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE && (remote != null || !app.output.offRoute.value)

    fun position(): Long = connect.position() ?: connect.idle.value?.state?.positionMs ?: controller?.currentPosition ?: 0L

    /** The account's last state is shown instead of this phone's player: transport waits for play. */
    private val idle: Boolean get() = remote == null && connect.idle.value != null

    private fun items(tracks: List<Track>): List<MediaItem> = tracks.mapNotNull { playable(app, it) }

    /** The tracks that can play right now (all of them, unless offline mode hides some), with a notice when some can't. */
    private fun available(tracks: List<Track>): List<Track> {
        if (!app.store.settings.value.offline) return tracks
        val downloads = app.downloads
        val ok = tracks.filter { downloads.entry(it.id) != null }
        val missing = tracks.size - ok.size
        if (missing > 0) app.message(
            when {
                ok.isEmpty() -> if (tracks.size == 1) "Not downloaded — offline mode is on" else "None of these are downloaded — offline mode is on"
                missing == 1 -> "Skipping 1 track that isn't downloaded"
                else -> "Skipping $missing tracks that aren't downloaded"
            }
        )
        return ok
    }

    /** Replace the queue with [tracks] and start playing. */
    fun play(all: List<Track>, startIndex: Int = 0, shuffle: Boolean = false, positionMs: Long = 0L, source: PlaybackSource? = null) {
        if (all.isEmpty()) return
        if (remote != null) {
            val first = all.getOrNull(startIndex) ?: all.first()
            val ordered = if (shuffle) listOf(if (startIndex > 0) first else all.random()).let { f -> f + (all - f.toSet()).shuffled() } else all
            val (ids, start) = playWindow(ordered.map { it.id }, if (shuffle) 0 else ordered.indexOf(first).coerceAtLeast(0))
            return connect.play(PartyAction.PLAY, ids, start, positionMs.takeIf { it > 0 })
        }
        val wanted = all.getOrNull(startIndex)
        val tracks = available(all)
        if (tracks.isEmpty()) return
        // Playing anything else leaves an FM station.
        app.fm.stop()
        val start = tracks.indexOfFirst { it === wanted }.takeIf { it >= 0 } ?: 0
        val list = if (shuffle) {
            val first = if (startIndex > 0) tracks[start] else tracks.random()
            listOf(first) + (tracks - first).shuffled()
        } else tracks
        original = if (shuffle) tracks else null
        stopRadio()
        setSource(source)
        withController {
            shuffleModeEnabled = false
            setMediaItems(items(list), if (shuffle) 0 else start, if (list.getOrNull(if (shuffle) 0 else start) === wanted) positionMs else 0L)
            prepare()
            play()
        }
        localUi = localUi.copy(shuffle = shuffle)
    }

    /**
     * Keep the current track playing and replace everything after it with [tracks]
     * (for radio started on the playing song). Shuffle and any radio stop; the caller restarts radio.
     */
    fun replaceUpcoming(tracks: List<Track>, source: PlaybackSource? = null) {
        remote?.let { r ->
            // Another device: play the current song again from where it is, followed by the picks.
            val current = r.track ?: return play(tracks, source = source)
            val (ids, _) = playWindow(listOf(current.id) + upcomingAfter(current.id, tracks).map { it.id }, 0)
            return connect.play(PartyAction.PLAY, ids, 0, position())
        }
        // On a station the song playing is the station's, not one to carry on as an ordinary song.
        if (app.fm.isLive || onStationSong()) return play(tracks, source = source)
        app.fm.stop()
        stopRadio()
        original = null
        setSource(source)
        withController {
            shuffleModeEnabled = false
            val next = currentMediaItemIndex + 1
            if (next < mediaItemCount) removeMediaItems(next, mediaItemCount)
            val current = currentMediaItem?.mediaId
            addMediaItems(items(available(upcomingAfter(current, tracks))))
            publish()
        }
        localUi = localUi.copy(shuffle = false)
    }

    fun playNext(all: List<Track>) {
        if (remote != null) return connect.play(PartyAction.PLAY_NEXT, all.take(PartyAction.MAX_IDS).map { it.id })
        playNextLocal(all)
    }

    private fun playNextLocal(all: List<Track>) = withController {
        val tracks = available(all).ifEmpty { return@withController }
        // Leaving a station takes its songs out: the player starts afresh with these.
        if (app.fm.isLive || onStationSong()) return@withController play(tracks)
        app.fm.stop()
        if (mediaItemCount == 0) return@withController play(tracks)
        addMediaItems(currentMediaItemIndex + 1, items(tracks))
        original = original?.let { o -> o + tracks }
    }

    fun addToQueue(all: List<Track>) {
        if (remote != null) return connect.play(PartyAction.PLAY_LAST, all.take(PartyAction.MAX_IDS).map { it.id })
        addToQueueLocal(all)
    }

    private fun addToQueueLocal(all: List<Track>) = withController {
        val tracks = available(all).ifEmpty { return@withController }
        if (app.fm.isLive || onStationSong()) return@withController play(tracks)
        app.fm.stop()
        if (mediaItemCount == 0) return@withController play(tracks)
        addMediaItems(items(tracks))
        original = original?.let { o -> o + tracks }
    }

    fun removeAt(index: Int) = if (remoteOnly() || fmRefuses("order")) Unit else withController {
        if (index in 0 until mediaItemCount) {
            val t = trackOf(getMediaItemAt(index))
            removeMediaItem(index)
            if (t != null) original = original?.let { o -> o - t }
        }
    }

    /** Put [t] back at queue position [index] (Undo after a remove), or at the end if the queue got shorter. */
    fun insertAt(index: Int, t: Track) = if (remoteOnly() || fmRefuses("order")) Unit else withController {
        val item = available(listOf(t)).firstOrNull()?.let { playable(app, it) } ?: return@withController
        addMediaItem(index.coerceIn(0, mediaItemCount), item)
        original = original?.let { o -> o + t }
    }

    fun move(from: Int, to: Int) = if (remoteOnly() || fmRefuses("order")) Unit else withController {
        if (from in 0 until mediaItemCount && to in 0 until mediaItemCount) moveMediaItem(from, to)
    }

    fun clearUpcoming() = if (remoteOnly() || fmRefuses("order")) Unit else withController {
        val next = currentMediaItemIndex + 1
        if (next < mediaItemCount) removeMediaItems(next, mediaItemCount)
        original = null
        stopRadio()
        publish()
    }

    fun stop() {
        connect.stop()
        app.fm.stop()
        stopLocal()
    }

    private fun stopLocal() = withController {
        stop()
        clearMediaItems()
        original = null
        stopRadio()
        cancelSleep()
    }

    fun toggle() {
        if (remote != null) return connect.togglePlay()
        // A station is on its way here: pressed once it comes in paused, again and it plays after all.
        if (app.fm.tuningIn) {
            val pause = !app.fm.arrivingPaused
            return withController { if (pause) pause() else play() }
        }
        if (idle) return resumeHere()
        toggleLocal()
    }

    /**
     * Continue the account's last state here (G3): the server moves its queue and position to this
     * phone. If it can't, play that song here from where it was.
     */
    fun resumeHere() = connect.resumeHere(
        app.store.settings.value.allowRemote,
        // The server moves the music by pushing "play" down this phone's socket: make sure it's up.
        reachable = { app.remoteLink?.ensureLive(6_000) == true },
    ) { last ->
        // A station comes back as the station, on what is on air now.
        last.fm?.let { return@resumeHere app.fm.tuneIn(it.id) }
        scope.launch {
            // Here directly: the device's queue from that song when the server has it, else the song.
            val q = connect.lastQueue(last)
            if (q != null) play(q.tracks, startIndex = q.index, positionMs = last.positionMs)
            else play(listOf(last.track), positionMs = last.positionMs)
        }
    }

    private fun toggleLocal() = withController {
        if (isPlaying) pause() else {
            if (playbackState == Player.STATE_IDLE) prepare()
            if (playbackState == Player.STATE_ENDED) seekTo(currentMediaItemIndex, 0)
            play()
        }
    }

    /** The next track; at the end of the queue says so, as the desktop app does. While FM is live, the next station up the dial. */
    fun next() = if (remote != null) Unit.also { connect.next() } else if (idle) Unit else if (app.fm.skipsStations()) app.fm.scan(true) else withController {
        if (hasNextMediaItem()) seekToNext() else app.message("End of the queue")
    }
    /** Restarts the track after three seconds, otherwise goes back one. While FM is live, the next station down the dial. */
    fun previous() = if (remote != null) Unit.also { connect.previous() } else if (idle) Unit else if (app.fm.skipsStations()) app.fm.scan(false) else withController { seekToPrevious() }
    /** Always the previous track (for swipes), never a restart; at the first track, starts it over. */
    fun previousTrack() = if (remote != null) Unit.also { connect.previous() } else if (idle) Unit else if (app.fm.skipsStations()) app.fm.scan(false) else withController { if (hasPreviousMediaItem()) seekToPreviousMediaItem() else seekTo(0L) }
    fun seekTo(ms: Long) {
        if (remote != null) return if (fmRefuses("seek")) Unit else connect.seekTo(ms)
        if (idle || fmRefuses("seek")) return
        withController { seekTo(ms) }
    }

    /**
     * While tuned to an FM station (this phone, or the device it controls), seeking, skipping,
     * shuffle, repeat and queue edits do nothing, and say why.
     */
    private fun fmRefuses(what: String): Boolean {
        val r = remote
        if (if (r != null) r.fm == null else !app.fm.isLive) return false
        app.message(
            when (what) {
                "seek" -> "Radio is live: it can't be rewound or skipped ahead"
                "skip" -> "Radio is live: songs can't be skipped"
                else -> "Radio is live: it plays in the station's order"
            }
        )
        return true
    }
    fun jumpTo(index: Int) {
        remote?.let { r ->
            if (fmRefuses("skip")) return
            // Another device: play its recorded queue from that entry (queue_jump, or the window's ids).
            val q = r.liveQueue ?: return
            return connect.jump(q, index)
        }
        if (idle || fmRefuses("skip")) return
        jumpToLocal(index)
    }

    private fun jumpToLocal(index: Int) = withController {
        if (index in 0 until mediaItemCount) {
            seekTo(index, 0L)
            play()
        }
    }

    /** Shuffle reorders the upcoming tracks themselves, so the queue shows the real play order. */
    fun toggleShuffle() {
        if (fmRefuses("shuffle")) return
        remote?.let { r -> return connect.setShuffle(!r.shuffle) }
        withController { toggleShuffleLocal() }
    }

    private fun Player.toggleShuffleLocal() {
        val count = mediaItemCount
        if (count == 0) return
        val idx = currentMediaItemIndex
        val all = (0 until count).mapNotNull { trackOf(getMediaItemAt(it)) }
        val current = all.getOrNull(idx) ?: return
        val orig = original
        if (orig == null) {
            original = all
            val rest = all.drop(idx + 1).shuffled()
            if (rest.isNotEmpty()) replaceMediaItems(idx + 1, count, items(rest))
            localUi = localUi.copy(shuffle = true)
        } else {
            original = null
            val at = orig.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }
            if (at != null) {
                val before = orig.take(at)
                val after = orig.drop(at + 1)
                replaceMediaItems(idx + 1, count, items(after))
                replaceMediaItems(0, idx, items(before))
            }
            localUi = localUi.copy(shuffle = false)
        }
        publish()
    }

    /** Repeat on the followed device (from the media session). */
    fun setRemoteRepeat(mode: Int) = if (fmRefuses("repeat")) Unit else connect.setRepeat(mode)

    /** The queue view opened: while following, the device's queue is fetched again if the copy here is old. */
    fun queueOpened() = connect.queueOpened()

    /** Off → one → all → off, as on the desktop app. */
    fun cycleRepeat() {
        if (fmRefuses("repeat")) return
        remote?.let { r -> return connect.setRepeat(nextRepeat(r.repeatMode)) }
        withController { repeatMode = nextRepeat(repeatMode) }
    }

    /** Keep the heart in the queue and notification in step after a favourite changes. */
    fun updateFavorite(id: String, favorite: Boolean) {
        // The shown track may be another device's (G4): its heart follows too.
        connect.noteFavorite(id, favorite)
        // While following, the controller reaches the other device's stand-in: update this phone's own player directly.
        val p = app.localPlayer
        if (remote != null && p != null) p.updateFavoriteIn(id, favorite) else withController { updateFavoriteIn(id, favorite) }
    }

    private fun Player.updateFavoriteIn(id: String, favorite: Boolean) {
        for (i in 0 until mediaItemCount) {
            val item = getMediaItemAt(i)
            val t = trackOf(item) ?: continue
            if (t.id == id && t.favorite != favorite) {
                val updated = t.copy(favorite = favorite)
                replaceMediaItem(i, item.buildUpon().setMediaMetadata(metadata(updated)).build())
            }
        }
    }

    // ------------------------------------------------------------ radio

    /**
     * The queue was just filled from a radio session: keep it going. [backlog] is queued before
     * asking for more. [library] is where the radio plays from (null = the selected library).
     */
    fun startRadio(session: String, exhausted: Boolean, backlog: List<Track> = emptyList(), library: String? = null) {
        // Another device plays the first batch; it doesn't top up a radio.
        if (remote != null) return
        radio = Radio(session, exhausted, ArrayDeque(backlog), library = library ?: madeIn(app.store.settings.value.libraryId))
        localUi = localUi.copy(radio = true)
        refillRadio()
    }

    fun setSource(source: PlaybackSource?) {
        localUi = localUi.copy(source = source)
    }

    /** The running radio, as saved with the queue (null when none). */
    fun radioSnapshot(): SavedRadio? = radio?.let { SavedRadio(it.session, it.exhausted, it.backlog.toList(), it.library) }

    /**
     * Carry on a radio saved with the queue just put back: top-ups resume when it plays. Not
     * while following another device, as [startRadio].
     */
    fun resumeRadio(saved: SavedRadio?) {
        if (saved == null || remote != null) return stopRadio()
        radio = Radio(saved.session, saved.exhausted, ArrayDeque(saved.backlog), library = saved.libraryId)
        localUi = localUi.copy(radio = true)
    }

    fun stopRadio() {
        if (radio == null) return
        radio = null
        localUi = localUi.copy(radio = false)
    }

    /** Remove every upcoming copy of [id] from a radio queue, and skip it if it is playing. */
    fun dropFromRadio(id: String) = withController {
        if (radio == null) return@withController
        for (i in mediaItemCount - 1 downTo currentMediaItemIndex + 1) {
            if (getMediaItemAt(i).mediaId == id) removeMediaItem(i)
        }
        if (currentMediaItem?.mediaId == id) seekToNextMediaItem()
    }

    /** Add tracks to the end of the queue, skipping ones already in it; how many were new. */
    private fun appendRadio(tracks: List<Track>): Int {
        val c = controller ?: return 0
        val have = (0 until c.mediaItemCount).mapTo(HashSet()) { c.getMediaItemAt(it).mediaId }
        val fresh = available(tracks.filter { have.add(it.id) })
        if (fresh.isEmpty()) return 0
        c.addMediaItems(items(fresh))
        original = original?.let { o -> o + fresh }
        return fresh.size
    }

    /**
     * Append the next radio batch when this few tracks are left after the current one. A radio
     * never ends on its own: waiting tracks go first, then the server session, and when a session
     * runs dry a new one starts from a song it played recently. Same as the desktop app.
     */
    private fun refillRadio() {
        val r = radio ?: return
        val c = controller ?: return
        if (r.fetching || r.dry >= 3 || c.mediaItemCount == 0) return
        if (c.mediaItemCount - (c.currentMediaItemIndex + 1) > RADIO_LOW_WATER) return
        if (r.backlog.isNotEmpty()) {
            val batch = List(minOf(RADIO_BATCH, r.backlog.size)) { r.backlog.removeFirst() }
            appendRadio(batch)
            // Everything was already queued: go on to the server.
            return refillRadio()
        }
        // A new session starts in the radio's own library, never the current selection.
        val backend = app.backendFor(r.library) ?: return
        val reseed = if (r.exhausted || r.session.isEmpty()) {
            val recent = (maxOf(0, c.mediaItemCount - 8) until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
            recent.randomOrNull() ?: return
        } else null
        r.fetching = true
        scope.launch {
            val result = runCatching {
                val session = reseed?.let { backend.radioStart(it) } ?: r.session
                session to backend.radioNext(session, RADIO_BATCH)
            }
            r.fetching = false
            // Replaced or stopped while we waited: drop the batch.
            if (radio !== r) return@launch
            val added = result.fold(
                onSuccess = { (session, picks) ->
                    r.session = session
                    r.exhausted = picks.exhausted
                    appendRadio(picks.tracks)
                },
                onFailure = {
                    android.util.Log.w("MEDU", "MĒDU Server: radio refill failed", it)
                    0
                },
            )
            if (added == 0) {
                // Nothing new from this session: start another.
                r.exhausted = true
                r.dry++
                refillRadio()
            } else {
                r.dry = 0
            }
        }
    }

    fun sleep(minutes: Int) {
        cancelSleep()
        if (minutes <= 0) return
        val at = System.currentTimeMillis() + minutes * 60_000L
        localUi = localUi.copy(sleepAt = at)
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            if (remote != null) connect.setPlaying(false) else controller?.pause()
            localUi = localUi.copy(sleepAt = 0)
        }
    }

    fun cancelSleep() {
        sleepJob?.cancel()
        sleepJob = null
        localUi = localUi.copy(sleepAt = 0)
    }

    // ------------------------------------------------------------ one player per account: ConnectManager

    private val connect get() = app.connect
    /** The device this phone follows, as shown (with commands still on their way), or null while local. */
    private val remote: RemoteState? get() = app.connect.remote.value

    /** The device this phone follows (shows and controls), or null for this phone itself. */
    val target: StateFlow<Device?> get() = connect.target
    /** The account's devices, as last pushed or polled; null until the first list. */
    val devices: StateFlow<DeviceList?> get() = connect.devices
    /** The account's active device (the server's, or worked out here when it doesn't say). */
    val activeId: StateFlow<String?> get() = connect.activeId

    init {
        // The followed device changed or moved on: show it. Back to local: show this phone's own player again.
        scope.launch { connect.remote.collect { emit() } }
        scope.launch { connect.idle.collect { emit() } }
        scope.launch { connect.target.map { it != null }.distinctUntilChanged().collect { if (!it) publish() } }
    }

    /** This phone's own player, whatever the UI shows. */
    val local: PlayerUi get() = localUi

    /**
     * Pause this phone's own playback (the music moved to another device). Straight on the
     * service's ExoPlayer: while following, the controller reaches the other device's stand-in.
     */
    fun pauseLocal() {
        // A station stops with its songs: nothing of it is left to play here as an ordinary song.
        if (app.fm.isLive || onStationSong()) app.fm.stop()
        val p = app.localPlayer
        if (p != null) p.pause() else if (remote == null) withController { pause() }
    }

    /** Play or pause the followed device (the media session's play/pause). */
    fun setRemotePlaying(on: Boolean) = connect.setPlaying(on)

    /** A queue command from another device replaced the queue: shuffle and radio no longer apply. */
    fun forgetQueueState() {
        original = null
        stopRadio()
        localUi = localUi.copy(shuffle = false, source = null)
    }

    /** Shuffle from another device (SetShuffleQueue). */
    fun setShuffle(on: Boolean) {
        if (on != (original != null)) withController { if (remote == null) toggleShuffleLocal() }
    }

    /** The user picked where music plays: [device] another device, or null (or this phone) for "Play here". */
    fun pinTo(device: Device?) = connect.pick(device)

    /** The transfer for the pick in [pinTo] failed: stop holding it. */
    fun transferFailed() = connect.transferFailed()

    /** This phone's player holds a station's song (left between stations, or live). */
    private fun onStationSong(): Boolean = app.localPlayer?.currentMediaItem?.let(Fm::fromStation) == true

    /** Move what [from] plays to [to], in order with the commands sent before. */
    suspend fun transfer(to: Device, from: Device?): Result<pe.boniface.medu.data.Moved> = connect.transfer(to, from)

    /** Ask [device] to tune in to MĒDU FM station [stationId], in order with the commands sent before. */
    suspend fun tuneThere(device: Device, stationId: String): Result<Unit> = connect.tune(device, stationId)

    /** Forget an offline device. */
    suspend fun forget(device: Device): Result<Unit> = connect.forget(device)

    /** A command to another device (not necessarily the followed one). */
    fun command(device: Device, action: String) = connect.command(device, action)

    /** The app is visible (the device feed runs) or not. */
    fun setForeground(on: Boolean) = connect.setForeground(on)

    /** The device sheet or Now Playing is open: on plain Jellyfin, poll the sessions meanwhile. */
    fun watchClosely(on: Boolean) = connect.watchClosely(on)

    /** Fetch the device list now, even while the socket pushes it (the device sheet opening); the failure, if any. */
    suspend fun fetchDevices(): Throwable? = connect.fetchNow()

    /** Set the followed device's volume (0–100). */
    fun setRemoteVolume(percent: Int) = connect.setVolume(percent)

    /** A volume key while following: step the device's volume; returns the new level, or null if unknown. */
    fun stepRemoteVolume(by: Int): Int? = connect.stepVolume(by)

    fun toggleRemoteMute() = connect.toggleMute()

    /** Queue editing happens on the device itself. */
    private fun remoteOnly(): Boolean {
        val r = remote ?: return false
        app.message("Change the queue on ${r.device.name}")
        return true
    }

    private var playerMeant = false
    private var fmTuning = false

    /**
     * This phone's ExoPlayer is meant to be playing (from [PlaybackService]; true while it
     * buffers, and even while the session shows another device).
     */
    fun setLocalPlaying(on: Boolean) {
        playerMeant = on
        connect.localPlaying(playerMeant || fmTuning)
    }

    /** A station is being tuned in here: that is playing here too, before its song is on the player. */
    fun setFmTuning(on: Boolean) {
        if (fmTuning == on) return
        fmTuning = on
        connect.localPlaying(playerMeant || fmTuning)
    }

    /** The queue as last read from the controller, and which controller it was read from. */
    private var readQueue: List<Track> = emptyList()
    private var readFrom: MediaController? = null

    private fun publish(queueChanged: Boolean = true) {
        val c = controller ?: return
        // While following, or while the account's last state is shown, the media session (and so this
        // controller) shows the stand-in: that isn't this phone's player, so keep the last local state.
        if (standIn(c)) {
            // Changes made meanwhile weren't read: read the queue afresh next time.
            readFrom = null
            return
        }
        refillRadio()
        val queue = if (!queueChanged && readFrom === c && readQueue.size == c.mediaItemCount) readQueue
        else (0 until c.mediaItemCount).mapNotNull { trackOf(c.getMediaItemAt(it)) }.also { readQueue = it; readFrom = c }
        connect.setOwnQueue(queue.isNotEmpty())
        localUi = localUi.copy(
            source = localUi.source.takeUnless { queue.isEmpty() || c.currentMediaItem?.let(Fm::fromStation) == true },
            onStation = c.currentMediaItem?.let(Fm::fromStation) == true,
            track = c.currentMediaItem?.let(::trackOf),
            isPlaying = c.isPlaying,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            durationMs = c.duration.takeIf { it > 0 } ?: (c.currentMediaItem?.let(::trackOf)?.durationMs ?: 0L),
            shuffle = original != null,
            repeatMode = c.repeatMode,
            index = c.currentMediaItemIndex.coerceAtLeast(0),
            queue = queue,
            quality = c.currentTracks.groups.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }
                ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat) }
                ?.let(::describeAudio),
            radio = radio != null,
            error = c.playerError?.let { "Can't play this track (${it.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})" },
        )
    }

    companion object {
        private const val EXTRA_TRACK = "medu.track"
        private const val RADIO_LOW_WATER = 3
        const val RADIO_BATCH = 20

        private fun metadata(t: Track): MediaMetadata = MediaMetadata.Builder()
            .setTitle(t.title)
            .setArtist(t.artist)
            .setAlbumTitle(t.album)
            .setArtworkUri(t.imageUrl?.let(Uri::parse))
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setExtras(Bundle().apply { putString(EXTRA_TRACK, Net.json.encodeToString(Track.serializer(), t)) })
            .build()

        /**
         * The media item for [t]: its downloaded file when there is one (with the saved cover),
         * otherwise the server stream; null in offline mode or when signed out.
         */
        fun playable(app: AppContainer, t: Track): MediaItem? {
            app.downloads.entry(t.id)?.let { e -> return item(app.downloads.local(t, e), Uri.fromFile(app.downloads.file(e)).toString()) }
            val settings = app.store.settings.value
            if (settings.offline) return null
            val backend = app.backend.value ?: return null
            return item(t, backend.streamUrl(t.id, settings.maxBitrate))
        }

        fun item(t: Track, uri: String): MediaItem {
            val u = Uri.parse(uri)
            return MediaItem.Builder()
                .setMediaId(t.id)
                .setUri(u)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(u).build())
                .setMediaMetadata(metadata(t))
                .build()
        }

        /** Decoded tracks by their stored JSON: the whole queue is read on every player event, so each is decoded once. */
        private val decoded = java.util.concurrent.ConcurrentHashMap<String, Track>()

        fun trackOf(item: MediaItem): Track? {
            val json = item.mediaMetadata.extras?.getString(EXTRA_TRACK)
            return json?.let {
                decoded[it] ?: runCatching { Net.json.decodeFromString(Track.serializer(), it) }.getOrNull()?.also { t ->
                    if (decoded.size > 20_000) decoded.clear()
                    decoded[it] = t
                }
            }
                ?: Track(
                    id = item.mediaId,
                    title = item.mediaMetadata.title?.toString().orEmpty(),
                    artist = item.mediaMetadata.artist?.toString().orEmpty(),
                    album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
                    imageUrl = item.mediaMetadata.artworkUri?.toString(),
                )
        }
    }
}

/**
 * The player this phone's own commands (play a list, queue, seek, pause) go to: [controller], or the
 * service's [exo] directly while the session shows the account's last state through the stand-in
 * ([standIn] and not [following]). While following, the stand-in is the other device and local
 * commands keep going to the controller (where it ignores them), as before.
 */
fun <P> localCommandTarget(following: Boolean, standIn: Boolean, controller: P, exo: P?): P =
    if (standIn && !following && exo != null) exo else controller

/** Off → one → all → off, as on the desktop app. */
fun nextRepeat(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
    else -> Player.REPEAT_MODE_OFF
}

/** Radio or a mix seeded by the song that is already playing keeps it playing instead of restarting it. */
fun keepsCurrent(currentId: String?, seedId: String?): Boolean = seedId != null && currentId == seedId

/** The tracks to queue after the current one: the picks without the current track. */
fun upcomingAfter(currentId: String?, picks: List<Track>): List<Track> = picks.filter { it.id != currentId }

/**
 * A short description of an audio stream for the player, e.g. "FLAC · 24-bit · 96 kHz" or "MP3 · 44.1 kHz".
 * No bitrate: ExoPlayer reads it from the first MP3 frame, which says 64 kbps for high-quality VBR files.
 */
fun describeAudio(f: androidx.media3.common.Format): String? = describeAudio(f.sampleMimeType, f.pcmEncoding, f.sampleRate)

fun describeAudio(mime: String?, pcmEncoding: Int, sampleRate: Int): String? {
    val codec = when (mime) {
        "audio/flac" -> "FLAC"
        "audio/alac" -> "ALAC"
        "audio/raw" -> "WAV"
        "audio/mpeg" -> "MP3"
        "audio/mp4a-latm" -> "AAC"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        null -> return null
        else -> mime.substringAfter('/').uppercase()
    }
    val lossless = codec == "FLAC" || codec == "ALAC" || codec == "WAV"
    val bits = when (pcmEncoding) {
        androidx.media3.common.C.ENCODING_PCM_8BIT -> 8
        androidx.media3.common.C.ENCODING_PCM_16BIT, androidx.media3.common.C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        androidx.media3.common.C.ENCODING_PCM_24BIT, androidx.media3.common.C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        androidx.media3.common.C.ENCODING_PCM_32BIT, androidx.media3.common.C.ENCODING_PCM_32BIT_BIG_ENDIAN,
        androidx.media3.common.C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }
    val rate = sampleRate.takeIf { it > 0 }?.let { r ->
        val k = r / 1000.0
        (if (k == Math.floor(k)) "%.0f kHz" else "%.1f kHz").format(java.util.Locale.US, k)
    }
    return listOfNotNull(codec, if (lossless) bits?.let { "$it-bit" } else null, rate).joinToString(" · ")
}
