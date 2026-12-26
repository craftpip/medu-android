package pe.boniface.medu.player

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pe.boniface.medu.BuildConfig
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.Band
import pe.boniface.medu.data.CAPTURE
import pe.boniface.medu.data.FM_BAND
import pe.boniface.medu.data.SavedFm
import pe.boniface.medu.data.bandFor
import pe.boniface.medu.data.FULL
import pe.boniface.medu.data.FmStation
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.TunedStation
import pe.boniface.medu.data.LOCK
import pe.boniface.medu.data.bandPlace
import pe.boniface.medu.data.byDial
import pe.boniface.medu.data.DRIFT
import pe.boniface.medu.data.trimSpeed
import pe.boniface.medu.data.clockOffset
import pe.boniface.medu.data.cutShort
import pe.boniface.medu.data.lagAtStart
import pe.boniface.medu.data.fmLabel
import pe.boniface.medu.data.home
import pe.boniface.medu.data.mix
import pe.boniface.medu.data.nearest
import pe.boniface.medu.data.onBand
import pe.boniface.medu.data.place
import pe.boniface.medu.data.positionIn
import pe.boniface.medu.data.scanTo
import pe.boniface.medu.data.signal
import pe.boniface.medu.data.tunePlan
import pe.boniface.medu.data.planIndex
import pe.boniface.medu.data.ClockSample
import pe.boniface.medu.data.Over
import pe.boniface.medu.data.bestOffset
import pe.boniface.medu.data.driftFix
import pe.boniface.medu.data.duckLevel
import pe.boniface.medu.data.nextOver
import pe.boniface.medu.data.overEnd
import pe.boniface.medu.data.overOffset
import pe.boniface.medu.data.DUCK_UP_MS
import pe.boniface.medu.data.NUDGE
import pe.boniface.medu.data.Fade
import pe.boniface.medu.data.stationCross
import kotlin.math.abs

/** A station's mark on the dial. */
data class DialMark(val mhz: Float, val live: Boolean)

/** What the player shows of MĒDU FM: the station on air and the frequency meter. */
data class FmUi(
    /** The station this phone is tuned to, or null. */
    val liveId: String? = null,
    /** Its name as the dial shows it: "98.3 Midnight FM". */
    val name: String = "",
    /** Its place on the dial (MHz), 0 when not on it. */
    val mhz: Float = 0f,
    /** A station is on its way (tuning in, or its song buffering): the needle hunts, the bar runs. */
    val loading: Boolean = false,
    /** The frequency meter shows in the seek bar's place. */
    val meter: Boolean = false,
    /** Where the needle is (MHz). */
    val needle: Float = 87.5f,
    val marks: List<DialMark> = emptyList(),
    /** The station under the needle ("" between stations). */
    val station: String = "",
    /** One line on what the tuner is doing, or why it can't tune. */
    val status: String = "",
    /** The dial can be moved (there are stations, and this phone plays them). */
    val ready: Boolean = false,
    /** The dial's range (MHz): the FM band, or wider to take in every station's number. */
    val low: Float = FM_BAND.lowMhz,
    val high: Float = FM_BAND.highMhz,
    /** A station is being tuned in: from Next, Previous or a card, before it is live. */
    val tuning: Boolean = false,
) {
    val live: Boolean get() = liveId != null
}

/**
 * MĒDU FM on this phone: stations that are always on air (MĒDU Server). The server runs each
 * station on its own clock. Tuning in fills the queue with the song on air and the ones planned
 * after it, and plays the first from where the clock says it has got to; the queue is topped up
 * from the station, and the player keeps to the station's clock. Skipping, seeking, shuffle and
 * repeat do nothing while live; Next and Previous scan the dial. Playing anything else leaves
 * the station. Also the frequency meter (the dial) and how loud the static and the music are.
 * Same rules as the desktop app (src/fm.rs, src/tuner.rs). Main thread only.
 */
class Fm(private val app: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The station this phone is tuned to: by queue position, each song's id and when it starts on the station's clock (ms). */
    private class Live(
        val id: String, val name: String,
        /** Server clock minus this phone's (ms): measured on tuning in, and again now and then. */
        var offset: Long, val ids: MutableList<String>, val starts: MutableList<Long>,
        /** The station as playback reports name it to other devices. */
        val tag: TunedStation,
        /** How long each is on air (seconds): less than the song when the studio cut it short. */
        val lengths: MutableList<Double> = ArrayList(),
    ) {
        var fetching = false
        /** A tune request came while the plan was being read: read it again once that is done, as it may be older than the request. */
        var again = false
        /** What the studio plays over the station, as last read. */
        var over: List<Over> = emptyList()
        /** How each item comes in over the one before, by when it starts (server ms); none listed = plainly. */
        val fades = HashMap<Long, Fade>()

        /** Note the fades in a plan as read. */
        fun fadesFrom(onAir: List<pe.boniface.medu.data.OnAir>) {
            val from = onAir.firstOrNull()?.start ?: return
            // Those long gone are let go.
            fades.keys.removeAll { it < from - 3_600_000 }
            for (o in onAir) if (o.fade != null) fades[o.start] = o.fade else fades.remove(o.start)
        }

        /** How the item after queue position [i] comes in over it, or null. */
        fun fadeAfter(i: Int): Fade? = starts.getOrNull(i + 1)?.let { fades[it] }
        /** The queue position last seen, when its place was last judged or set (elapsed ms), and how often it was put right. */
        var item = -1
        var judged = 0L
        var nudges = 0
        var resumed = false
        /**
         * How far behind the clock (seconds; below 0, ahead) the song at this queue position is
         * let play, so that it was heard from its start (see [lagAtStart]).
         */
        var lag: Pair<Int, Double>? = null
    }

    private var live: Live? = null
    /** The station can't be played right now (the connection went): still tuned to it, and asked for again until it comes in. */
    private var lost = false
    private var rejoin: Job? = null
    private var sinceRead = 0
    /** The listener pressed Play on a station that couldn't be reached: it is still wanted. */
    private var wanted = false
    private var player: Player? = null
    private var static: StaticPlayer? = null
    /** Repeat as it was before tuning in: a station plays in its own order, and repeat comes back after. */
    private var repeatBefore = Player.REPEAT_MODE_OFF

    private val _stations = MutableStateFlow<List<FmStation>?>(null)
    /** The FM page's stations up the dial; null until first loaded. */
    val stations: StateFlow<List<FmStation>?> = _stations
    private val _note = MutableStateFlow("")
    /** Why there are no stations to show, or "". */
    val note: StateFlow<String> = _note
    private val _available = MutableStateFlow(false)
    /** The server has MĒDU FM. */
    val available: StateFlow<Boolean> = _available
    private val _ui = MutableStateFlow(FmUi())
    val ui: StateFlow<FmUi> = _ui
    private val _music = MutableStateFlow(1f)
    /** How far the music is turned up (0 to 1) under the static: the player multiplies its volume by this. */
    val music: StateFlow<Float> = _music

    /** The picked output's own volume changed: the over item follows it (the main player is the service's). */
    fun outputGainChanged() { overPlayer?.volume = _music.value * app.output.gain.value }

    // ---- the dial
    /** Where the needle is (MHz); 0 until the stations have been seen. */
    private var needle = 0f
    /** Each station's id and place (MHz), up the dial. */
    private var places: List<Pair<String, Float>> = emptyList()
    /** The dial's range: the FM band, wider when a station's number is off it. */
    private var band: Band = FM_BAND
    /** Stations the dial has asked for and not yet heard back about. */
    private val dialled = ArrayList<String>()
    /** The station under the needle couldn't be tuned in; not asked again until the needle moves off. */
    private var failed: String? = null
    private var liveSeen: String? = null
    private var onScreenSeen = false
    private var meter = false
    private var foreground = false
    /** A station is being tuned in (since this elapsed ms): static covers the wait. */
    private var tuning: Long? = null
        set(v) {
            field = v
            tellPlaying()
        }

    /**
     * To the device tracking, this phone plays while a station is tuning in, and while the one it
     * is on is only out of reach: a lost connection doesn't hand the music to another device.
     */
    private fun tellPlaying() =
        app.player.setFmTuning(tuning != null || (live != null && lost && (player?.playWhenReady == true || wanted)))
    /** The station asked for is on the player: hearing it ends the tuning. */
    private var applied = false
    private var touched = 0L
    private var rest: Job? = null
    private var leave: Job? = null
    private var idle: Job? = null
    private var ticker: Job? = null
    private var tuneJob: Job? = null
    /** Paused while the station was still tuning in: it comes in paused, rather than not at all. */
    private var arrivePaused = false
    private var asked: Pair<Float, Float>? = null
    private var placeHeard = -1f
    private var retriedAt = 0L
    /** Set around this class's own pauses, which are not the listener pausing. */
    private var selfPausing = false
    /** The station being asked for, while it is. */
    private var tuningId: String? = null
    /** Static covers a tune-in at least until then (elapsed ms), so it is heard however quickly the station comes in. */
    private var holdUntil = 0L
    /** Since when (elapsed ms) the live station has been heard, or null. */
    private var heardAt: Long? = null
    /** Server clock minus this phone's (ms), as last measured. */
    private var skew = 0L
    private var sinceClock = 0
    private var clockJob: Job? = null
    /** The station's song was last put right on the clock then (elapsed ms): the moment it buffers after is not a station coming in. */
    private var nudged = 0L

    // ---- over items: what the studio plays over the station, on a player of their own
    private var overPlayer: Player? = null
    /** The over item on that player, and the station it is over. */
    private var overOn: Over? = null
    private var overStation: String? = null
    /** Over items played to their end, or that wouldn't play: never again. */
    private val overDone = LinkedHashSet<String>()
    /** Over items the station is turned down for: loaded, playing, or fading back up. */
    private val ducking = ArrayList<Over>()
    /** Once an over item has begun to sound, it is put on the clock (once). */
    private var overAligned = false
    private var overJob: Job? = null
    private var duckJob: Job? = null
    private val _duck = MutableStateFlow(1f)
    /** How far the station is turned down under an over item (0 to 1): the player multiplies its volume by this. */
    val duck: StateFlow<Float> = _duck

    val isLive: Boolean get() = live != null
    /** A station is coming in (not live yet). */
    val tuningIn: Boolean get() = tuneJob?.isActive == true
    val arrivingPaused: Boolean get() = arrivePaused

    /** The station this phone is tuned to, for playback reports (so other devices show it as live); null when not. */
    val tuned: TunedStation? get() = live?.tag

    /** This phone is on station [id], or is tuning in to it. */
    fun isOn(id: String): Boolean = live?.id == id || (tuningId == id && tuneJob?.isActive == true)

    /** The server's clock as near as this phone knows it (epoch s). */
    fun serverNowSec(): Double = (now() + skew) / 1000.0

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) checkQueue(p)
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) keepUp()
            val l = live
            if (events.contains(Player.EVENT_PLAYER_ERROR) && p.playerError != null && l != null &&
                SystemClock.elapsedRealtime() - retriedAt > 10_000
            ) {
                // A song that won't play: back to what is on air, as resuming does (not over and over).
                retriedAt = SystemClock.elapsedRealtime()
                log("song failed (${p.playerError?.errorCodeName}); tuning in again")
                lost = true
                tune(l.id, quiet = true)
            } else if (events.contains(Player.EVENT_PLAYER_ERROR) && p.playerError != null && l != null) {
                lost = true
                rejoinWhenBack(l.id)
            }
            sync(false)
            overCheck()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Paused by the listener (or the headphones coming out): no static over the silence.
            if (!playWhenReady && !selfPausing) quiet()
        }
    }

    init {
        // Which servers have FM: asked once per sign-in.
        scope.launch {
            combine(app.backend, app.medu) { b, m -> if (m) b else null }.distinctUntilChanged().collect { b ->
                _available.value = false
                _stations.value = null
                if (b != null) _available.value = runCatching { b.fm() }.getOrDefault(false)
            }
        }
    }

    private val overListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val o = overOn ?: return
            if (state == Player.STATE_ENDED) {
                log("over: ${o.name} played out")
                endOver(o)
            } else if (state == Player.STATE_READY) alignOver()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) alignOver()
        }

        override fun onPlayerError(error: PlaybackException) {
            val o = overOn ?: return
            // Not tried again: the station comes back up at once rather than stay down over silence.
            log("over: ${o.name} won't play (${error.errorCodeName})")
            overDone += o.id
            stopOver()
        }
    }

    /** The playback service's player and static, and the player for over items, while it runs. */
    fun attach(p: Player, s: StaticPlayer, over: Player) {
        player = p
        static = s
        overPlayer = over
        over.addListener(overListener)
        asked = null
        placeHeard = -1f
        p.addListener(listener)
        sync(false)
    }

    fun detach(p: Player) {
        if (player !== p) return
        stop()
        stopOver()
        p.removeListener(listener)
        overPlayer?.removeListener(overListener)
        overPlayer = null
        player = null
        static = null
    }

    /** The app is on screen (the meter can be seen) or not. */
    fun setForeground(on: Boolean) {
        foreground = on
        sync(false)
    }

    private val online: Boolean
        get() = app.backend.value != null && app.medu.value && !app.store.settings.value.offline

    private fun now() = System.currentTimeMillis()

    private fun log(text: String) {
        if (BuildConfig.DEBUG) android.util.Log.d("MEDU-FM", text)
    }

    // ------------------------------------------------------------ tuning in

    /** Tune in to station [id]: play what is on air now, from where it has got to. */
    fun tune(id: String, quiet: Boolean = false) {
        // Tuning in on the phone plays it here: stop controlling the other device, and pause it.
        app.connect.target.value?.let { there ->
            app.player.pinTo(null)
            if (there.playing != null) app.player.command(there, pe.boniface.medu.data.PartyAction.PAUSE)
            app.message("Playing on this phone")
        }
        val b = app.backend.value
        if (b == null || !online) {
            if (!quiet) app.message("Radio needs a connection to your MĒDU Server")
            return failedTo(id)
        }
        // Asking again for the station already here makes no static: it just comes back.
        if (!quiet) {
            tuning = SystemClock.elapsedRealtime()
            holdUntil = SystemClock.elapsedRealtime() + HOLD_MS
        }
        applied = false
        tuningId = id
        sync(false)
        scope.launch {
            // The hold is over: the station may be heard now, if it has come in.
            delay(HOLD_MS + 20)
            sync(false)
        }
        arrivePaused = false
        tuneJob?.cancel()
        tuneJob = scope.launch {
            log("tuning in to $id")
            // The server's clock, read while the station is asked for: where to start depends on it.
            val clock = async { measureClock(b) }
            val asked = now()
            val station = runCatching { b.fmStation(id) }
                .onFailure { android.util.Log.w("MEDU", "MĒDU FM: tuning in failed", it) }
                .getOrNull()
            val answered = now()
            if (station == null) {
                clock.cancel()
                if (!quiet) app.message(if (live?.id == id) "Lost the station. It comes back when the connection does." else "That station can't be tuned in right now")
                return@launch failedTo(id)
            }
            // A server without the clock: its time in the answer, late by however long it took to make it.
            val measured = clock.await()
            val offset = measured ?: clockOffset(station.serverTime, asked, answered)
            if (measured != null || station.serverTime > 0) skew = offset
            log("clock: server ${if (offset >= 0) "+" else ""}$offset ms (${if (measured != null) "measured" else "from the station's answer"})")
            play(station, offset, quiet = quiet && live?.id == id)
        }
    }

    /**
     * Tune in to station [id] from the FM page, a move from another device, or a tune request:
     * with the app on screen the meter shows, its needle gliding to the station and hunting about
     * it, through the static, until the station is heard.
     */
    fun tuneIn(id: String, paused: Boolean = false) {
        app.store.update { it.copy(fmRecent = pe.boniface.medu.data.fmHeard(it.fmRecent, id)) }
        val at = placeOf(id)
        if (foreground && app.connect.target.value == null && online && at != null && live?.id != id) {
            open()
            needle = at
            // Only the latest station asked for is waited on.
            dialled.clear()
            dialled += id
            sync(false)
        }
        tune(id)
        if (paused) arrive(paused = true)
    }

    private fun play(station: FmStation, offset: Long, quiet: Boolean = false) {
        val plan = tunePlan(station.onAir, now() + offset)
        if (plan == null) {
            if (!quiet) app.message("That station has nothing on air right now")
            return failedTo(station.id)
        }
        val (first, at) = plan
        val onAir = station.onAir.drop(first).mapNotNull { o -> onAirItem(o.track)?.let { o to it } }
        val p = player
        if (p == null || onAir.isEmpty()) {
            // The service isn't up yet (the first thing played since the app opened): start it, then try again.
            if (p == null) app.player.connect()
            scope.launch {
                repeat(50) {
                    delay(100)
                    if (player != null) return@launch play(station, offset, quiet)
                }
                failedTo(station.id)
            }
            return
        }
        // Leave any radio or station that was playing (keeping a long track's place), then be live
        // before the first song is asked for, so the change of queue isn't taken for leaving.
        app.places.keep(p)
        app.player.forgetQueueState()
        if (live == null) repeatBefore = p.repeatMode
        live = Live(
            station.id, fmLabel(station), offset, onAir.mapTo(ArrayList()) { it.first.track.id }, onAir.mapTo(ArrayList()) { it.first.start },
            TunedStation(station.id, station.name, station.frequency),
            onAir.mapTo(ArrayList()) { it.first.seconds },
        ).also {
            it.over = station.over
            it.fadesFrom(station.onAir)
        }
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.setMediaItems(onAir.map { it.second }, 0, (at * 1000).toLong())
        p.prepare()
        if (arrivePaused) p.pause() else p.play()
        arrivePaused = false
        applied = true
        lost = false
        wanted = false
        sinceRead = 0
        sinceClock = 0
        log("live: ${fmLabel(station)} from ${"%.1f".format(java.util.Locale.US, at)} s into ${onAir.first().first.track.title}")
        if (!quiet) app.message("Live: ${fmLabel(station)}")
        // The dial needs the stations, even when the FM page hasn't been opened.
        if (_stations.value == null) load()
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(1_000)
                keepUp()
                // The server says what is on air: its plan is read again now and then.
                if (++sinceRead >= READ_EVERY) refresh()
                // And its clock: this phone's may drift from it.
                if (++sinceClock >= CLOCK_EVERY) resync()
                sync(false)
                overCheck()
            }
        }
        sync(false)
        overCheck()
    }

    /**
     * Server clock minus this phone's (ms), from a few readings of the server's clock back to
     * back; null when it has no clock to read (an older server) or doesn't answer in time.
     */
    private suspend fun measureClock(b: pe.boniface.medu.data.MusicBackend): Long? {
        val samples = ArrayList<ClockSample>()
        withTimeoutOrNull(CLOCK_WAIT_MS) {
            repeat(CLOCK_SAMPLES) {
                samples += runCatching { b.fmClock() }.getOrNull() ?: return@withTimeoutOrNull
            }
        }
        return bestOffset(samples)
    }

    /** Read the server's clock again while a station is on; a failed reading keeps the last. */
    private fun resync() {
        sinceClock = 0
        if (clockJob?.isActive == true) return
        val b = app.backend.value ?: return
        clockJob = scope.launch {
            val offset = measureClock(b) ?: return@launch
            if (offset != skew) log("clock: server ${if (offset >= 0) "+" else ""}$offset ms (was $skew)")
            skew = offset
            live?.let { if (it.starts.isNotEmpty()) it.offset = offset }
        }
    }

    /**
     * Leave the station (the listener played something else, the music moved to another device,
     * or it stopped). Its songs go with it: they are the station's plan, never ordinary songs to
     * play or seek in, so nothing of the station is left in the queue to "play here" later.
     */
    fun stop() {
        arrivePaused = false
        tuneJob?.cancel()
        tuneJob = null
        tuning = null
        tuningId = null
        dialled.clear()
        leaveStation()
        // Also when no station was live yet: the static goes with the tune-in it covered.
        sync(false)
    }

    /**
     * The music moved to another device, or was stopped from one: silent here, at once. The dial
     * goes too. Left up with nothing tuned it plays static, and one opened for a station moved
     * here was still waiting for that station, so the static never ended (2026-12-17 20:00).
     */
    fun silence() {
        stop()
        close()
    }

    /**
     * [keepSongs]: the needle has moved off the station and the meter is up. Its songs stay on
     * the player, paused, only while the listener is between stations (so the player doesn't
     * vanish mid-scan); the next station replaces them, and closing the meter takes them out.
     */
    private fun leaveStation(keepSongs: Boolean = false) {
        val p = player
        if (live == null) {
            if (keepSongs) return
            // Not live, but a station's songs may still be there (restored, or left mid-tune): never as ordinary songs.
            if (p != null && removeStationSongs(p) > 0) log("took the station's songs out of the queue")
            return
        }
        player?.let { if (it.playbackParameters.speed != 1f) it.setPlaybackSpeed(1f) }
        live = null
        lost = false
        wanted = false
        stopOver()
        rejoin?.cancel()
        rejoin = null
        heardAt = null
        ticker?.cancel()
        ticker = null
        p?.let { if (it.repeatMode == Player.REPEAT_MODE_OFF) it.repeatMode = repeatBefore }
        val removed = if (keepSongs) 0 else p?.let(::removeStationSongs) ?: 0
        log("left the station ($removed of its songs taken out of the queue)")
        sync(false)
    }

    /**
     * After a restart: still on the station that was live, its songs back on [p] (paused) from
     * [tracks] at [index]. Nothing is known of its clock yet, so Play tunes in afresh. False when
     * there is nothing to put back.
     */
    fun restore(p: Player, saved: SavedFm, tracks: List<Track>, index: Int): Boolean {
        val items = tracks.mapNotNull { t -> onAirItem(t)?.let { t to it } }
        if (items.isEmpty()) return false
        val tag = TunedStation(saved.id, saved.name, saved.frequency)
        if (live == null) repeatBefore = p.repeatMode
        live = Live(
            saved.id, if (saved.frequency.isEmpty()) saved.name else "${saved.frequency} ${saved.name}", 0L,
            items.mapTo(ArrayList()) { it.first.id }, ArrayList(), tag,
        )
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.setMediaItems(items.map { it.second }, index.coerceIn(0, items.lastIndex), 0L)
        p.prepare()
        log("restored: ${live?.name} (play tunes in afresh)")
        if (_stations.value == null) load()
        sync(false)
        return true
    }

    /** The queue changed under the station (a command from another device, say): that leaves it. */
    private fun checkQueue(p: Player) {
        val l = live ?: return
        val same = p.mediaItemCount == l.ids.size && (0 until p.mediaItemCount).all { p.getMediaItemAt(it).mediaId == l.ids[it] }
        if (!same) stop()
    }

    /** The song on the player has begun to sound and is not waiting for the network. */
    private fun heard(): Boolean {
        val p = player ?: return false
        return p.playbackState == Player.STATE_READY && p.isPlaying
    }

    /**
     * Resuming a station goes back to what is on air now, as a radio does. While the paused song
     * is still on air that is only a jump within it (false: the caller plays on, and [keepUp]
     * catches up with the clock); otherwise the station is asked again (true).
     */
    fun resumes(): Boolean {
        val p = player ?: return false
        val l = live
        if (l == null) {
            // Between stations, what is left of the last one is paused there: Play tunes in to the
            // station under the needle (or the nearest), never plays that song as an ordinary one.
            val item = p.currentMediaItem ?: return false
            if (!fromStation(item)) return false
            val near = nearest(places.map { it.second }, needle)?.let { places[it.first].first }
            if (near != null) tune(near) else removeStationSongs(p)
            return true
        }
        // The connection went while it played: what is here is stale, so ask the station again.
        if (lost || p.playerError != null) {
            wanted = true
            tune(l.id)
            return true
        }
        if (p.playWhenReady) return false
        // Restored after a restart: nothing known of the station's clock, so ask it.
        if (l.starts.isEmpty()) {
            tune(l.id)
            return true
        }
        val i = p.currentMediaItemIndex
        val at = l.starts.getOrNull(i)?.let { positionIn(it, now() + l.offset) }
        val length = songSeconds(p)
        if (p.playbackState != Player.STATE_IDLE && at != null && at >= 0 && at < length - 5) {
            // Straight to where the station has got to, before a sound is heard: played on from
            // where it was paused, it would be moved a few seconds later, which is heard as a skip.
            p.seekTo((at * 1000).toLong())
            l.lag = null
            l.resumed = true
            l.judged = SystemClock.elapsedRealtime()
            return false
        }
        tune(l.id)
        return true
    }

    /**
     * The item on air now, for the notification's bar: its length on air and how far into it
     * the station's clock is (ms, less the lag it was let start with, so it matches what is
     * heard). Null while tuning in, through static, off the plan, or with no length known.
     */
    fun onAirProgress(): OnAirProgress? {
        val l = live?.takeIf { it.starts.isNotEmpty() && !lost } ?: return null
        if (tuning != null) return null
        val p = player ?: return null
        val i = p.currentMediaItemIndex
        if (i < 0 || i >= p.mediaItemCount || p.getMediaItemAt(i).mediaId != l.ids.getOrNull(i)) return null
        val start = l.starts.getOrNull(i) ?: return null
        val lag = l.lag?.takeIf { it.first == i }?.second ?: 0.0
        return onAirProgress(start, l.lengths.getOrNull(i) ?: songSeconds(p), now() + l.offset, lag)
    }

    private fun songSeconds(p: Player): Double =
        p.duration.takeIf { it > 0 }?.let { it / 1000.0 }
            ?: (p.currentMediaItem?.let(PlayerConnection::trackOf)?.durationMs ?: 0L) / 1000.0

    /** Keep to the station's clock, and top the queue up. On every song change and every second. */
    private fun keepUp() {
        // Restored after a restart and not tuned in yet: no clock to keep to.
        val l = live?.takeIf { it.starts.isNotEmpty() } ?: return
        val p = player ?: return
        val i = p.currentMediaItemIndex
        if (i < 0) return
        val left = p.mediaItemCount - (i + 1)
        val expected = l.starts.getOrNull(i)?.let { positionIn(it, now() + l.offset) }
        val position = p.currentPosition / 1000.0
        val duration = songSeconds(p)
        // Not while the song is still on its way: a seek then would cut the loading short.
        val heard = heard()
        // How far behind the clock this song plays: settled once, as it is first heard.
        val lag = l.lag?.takeIf { it.first == i }?.second ?: if (expected != null && heard) {
            // From its start (a song begun part way in, on tuning in, keeps to the clock).
            // Resumed: the moment it took to sound again is kept, not made up with another jump.
            val late = expected - position
            (if (l.resumed) late.takeIf { abs(it) < RESUME_LAG } ?: 0.0
            else if (position < 2.0) lagAtStart(late, duration) ?: 0.0 else 0.0).also { l.lag = i to it; l.resumed = false }
        } else 0.0
        // Only within the song: a song that ended early leaves a gap, waited out by playing the next early.
        // A song that is playing is never moved (that is heard as a skip, or as words said twice):
        // off the clock, it plays a touch faster or slower until it is back (below).
        // Cut short in the studio: on to the next when its time on air is up.
        val length = l.lengths.getOrNull(i) ?: duration
        // A new song, like a jump, is judged only once it has played a while.
        val clock = SystemClock.elapsedRealtime()
        if (l.item != i) {
            l.item = i
            l.judged = clock
            l.nudges = 0
            if (p.playbackParameters.speed != 1f) p.setPlaybackSpeed(1f)
        }
        // With the next coming in over its end, the rest of the file is only a tail to fade under it
        // (played by the crossfade): this item's time is up when its slot is. Moving on is the
        // crossfade's to do, on the dot; this is in case it didn't.
        val fadesNext = l.fadeAfter(i) != null
        if (heard && left > 0 && (cutShort(length, duration) || fadesNext) && position >= length + if (fadesNext) HANDOVER_SLACK else 0.0) {
            log("${if (fadesNext) "its slot is over" else "cut short in the studio"} at ${"%.1f".format(java.util.Locale.US, length)} s: on to the next")
            l.judged = clock
            p.seekTo(i + 1, 0L)
        } else if (heard && expected != null && l.lag?.first == i) {
            // A song a little off the clock (buffering held it back, or this phone's clock was
            // read better since) is brought back onto it, as every device tuned in should be
            // heard together: by playing a touch faster or slower until it is there, never by
            // a jump, which was heard as words skipped or said twice. The lag a spoken item was
            // let start with stays.
            val trimming = p.playbackParameters.speed != 1f
            val settled = trimming || clock - l.judged >= JUDGE_MS
            val want = if (settled) trimSpeed(position, expected - lag, minOf(length, duration), trimming) else 1f
            if (p.playbackParameters.speed != want) {
                log("off the clock by %d ms at %.2f s: playing at %.2f".format(java.util.Locale.US, ((expected - lag - position) * 1000).toLong(), position, want))
                p.setPlaybackSpeed(want)
            }
        }
        if (left <= LOW_WATER) fetch(l)
    }

    /**
     * The station this phone is on couldn't be reached: ask again every few seconds while the
     * listener wants to hear it, so it comes back by itself, on what is on air by then.
     */
    private fun rejoinWhenBack(id: String) {
        if (rejoin?.isActive == true) return
        rejoin = scope.launch {
            while (isActive) {
                delay(REJOIN_MS)
                val p = player ?: return@launch
                if (live?.id != id || !lost) return@launch
                // Paused: Play asks the station again.
                if (!p.playWhenReady && !wanted) return@launch
                if (tuneJob?.isActive != true) tune(id, quiet = true)
            }
        }
    }

    /** Paused from another device: the station here is, or comes in, paused. */
    fun hold() {
        if (arrive(paused = true)) return
        player?.pause()
        quiet()
    }

    /** The station here (or coming in) was asked for again: it plays, if it was paused. */
    fun playOn() {
        if (arrive(paused = false)) return
        if (player?.playWhenReady == false && !resumes()) player?.play()
    }

    /**
     * Read the station's plan again and go by it: the studio changed it (a tune request for the
     * station this phone is already on), the connection came back, or just time passed. On what is
     * on air already, only what follows is replaced; otherwise it moves to what is on air.
     */
    fun refresh() {
        val l = live ?: return
        sinceRead = 0
        val p = player ?: return
        if (lost || l.starts.isEmpty()) {
            if (p.playWhenReady && tuneJob?.isActive != true) tune(l.id, quiet = true)
            return
        }
        val b = app.backend.value ?: return
        if (tuneJob?.isActive == true) return
        // A tune request may bring an over item a few seconds off: never dropped for a read already under way.
        if (l.fetching) {
            l.again = true
            return
        }
        l.fetching = true
        scope.launch {
            val station = runCatching { b.fmStation(l.id) }.getOrNull()
            l.fetching = false
            if (live !== l || station == null) return@launch readAgain(l)
            // What the studio plays over it changes nothing of what plays here.
            l.over = station.over
            l.fadesFrom(station.onAir)
            overCheck()
            readAgain(l)
            val i = p.currentMediaItemIndex
            val at = planIndex(station.onAir, now() + l.offset, l.ids.getOrNull(i), l.starts.getOrNull(i))
            if (at == null) {
                // Something else is on air now. Paused, Play finds that out for itself.
                if (p.playWhenReady) {
                    log("the station has moved on: going to what is on air")
                    play(station, l.offset, quiet = true)
                } else lost = true
                return@launch
            }
            while (l.lengths.size <= i) l.lengths += station.onAir[at].seconds
            l.lengths[i] = station.onAir[at].seconds
            val rest = station.onAir.drop(at + 1).mapNotNull { o -> onAirItem(o.track)?.let { o to it } }
            val held = (i + 1 until l.ids.size).map { l.ids[it] to l.starts.getOrNull(it) }
            if (held == rest.map { it.first.track.id to it.first.start }) return@launch
            while (l.ids.size > i + 1) l.ids.removeAt(l.ids.lastIndex)
            while (l.starts.size > i + 1) l.starts.removeAt(l.starts.lastIndex)
            while (l.lengths.size > i + 1) l.lengths.removeAt(l.lengths.lastIndex)
            l.ids += rest.map { it.first.track.id }
            l.starts += rest.map { it.first.start }
            l.lengths += rest.map { it.first.seconds }
            p.replaceMediaItems(i + 1, p.mediaItemCount, rest.map { it.second })
            log("the station's plan changed: ${rest.size} to come replaced")
        }
    }

    /**
     * While a station is live, how the item playing on [p] gives way to the next: the position of
     * the next in the queue, where (ms into this one) it comes in, and how. Only by what the
     * station's server says: the listener's crossfade setting never applies to a station. Null
     * for a plain change, or when not on a station.
     */
    fun crossHere(p: Player): Triple<Int, Long, Fade>? {
        val l = live?.takeIf { it.starts.isNotEmpty() && !lost } ?: return null
        val i = p.currentMediaItemIndex
        if (i < 0 || i + 1 >= p.mediaItemCount || p.getMediaItemAt(i).mediaId != l.ids.getOrNull(i)) return null
        val length = l.lengths.getOrNull(i) ?: return null
        val (at, fade) = stationCross(length, p.duration.takeIf { it > 0 } ?: 0L, l.fadeAfter(i)) ?: return null
        return Triple(i + 1, at, fade)
    }

    /** The station's next item was just moved to by the crossfade: the moment it may buffer is not the station coming in. */
    fun handedOver() {
        nudged = SystemClock.elapsedRealtime()
    }

    /** A tune request came during a read: the plan is read again now. */
    private fun readAgain(l: Live) {
        if (!l.again) return
        l.again = false
        if (live === l) refresh()
    }

    private fun fetch(l: Live) {
        if (l.fetching) return
        val b = app.backend.value ?: return
        l.fetching = true
        scope.launch {
            val station = runCatching { b.fmStation(l.id) }.getOrNull()
            l.fetching = false
            // Tuned elsewhere (or off) while we waited.
            if (live !== l || station == null) return@launch readAgain(l)
            l.over = station.over
            l.fadesFrom(station.onAir)
            overCheck()
            readAgain(l)
            val last = l.starts.lastOrNull() ?: Long.MIN_VALUE
            val fresh = station.onAir.filter { it.start > last }.mapNotNull { o -> onAirItem(o.track)?.let { o to it } }
            if (fresh.isEmpty()) return@launch
            val p = player ?: return@launch
            l.ids += fresh.map { it.first.track.id }
            l.starts += fresh.map { it.first.start }
            l.lengths += fresh.map { it.first.seconds }
            p.addMediaItems(fresh.map { it.second })
            log("topped up with ${fresh.size} songs")
        }
    }

    /**
     * Play or pause from another device while a station tunes in here: it comes in as asked (and
     * silently meanwhile when paused). False when none is tuning in.
     */
    fun arrive(paused: Boolean): Boolean {
        if (!tuningIn) return false
        arrivePaused = paused
        if (paused) quiet()
        return true
    }

    /** The listener paused: no static over the silence, even if a station was on its way. */
    fun quiet() {
        wanted = false
        if (tuning != null || tuneJob?.isActive == true) {
            if (!arrivePaused) tuneJob?.cancel()
            tuning = null
            tuningId = null
            dialled.clear()
            // No station here yet: the dial would play static over the silence.
            if (live == null) close()
            sync(false)
        }
    }

    private fun failedTo(id: String) {
        tuning = null
        tuningId = null
        // Still tuned to it: it is asked for again until it comes in.
        if (live?.id == id) {
            lost = true
            rejoinWhenBack(id)
        }
        if (dialled.remove(id)) failed = id
        sync(false)
    }

    // ------------------------------------------------------------ over items

    /**
     * What the studio plays over the station (an announcement, an ad, a jingle), on a player of
     * its own: got ready ahead, started when the station's clock says, the station turned down
     * under it. Only while the station plays here; otherwise it stops and the station's volume
     * comes back. On every player event, every second, and whenever the plan is read.
     */
    private fun overCheck() {
        val op = overPlayer ?: return
        // Not held back while a station comes in: the over item is down under the static with the music.
        val l = live?.takeIf { !lost && it.starts.isNotEmpty() && playingNow(player) }
        if (l == null) {
            if (overOn != null || ducking.isNotEmpty() || _duck.value != 1f) stopOver()
            return
        }
        if (overOn != null && overStation != l.id) stopOver()
        if (overOn != null) return
        val serverNow = now() + l.offset
        val o = nextOver(l.over, serverNow, overDone, OVER_AHEAD_MS) ?: return
        val from = overOffset(o, serverNow) ?: return
        val b = app.backend.value ?: return
        overOn = o
        overStation = l.id
        overAligned = false
        ducking.removeAll { it.id == o.id }
        ducking += o
        // Its audio comes as any song's does, by its id. Not in the queue: never shown, kept or reported.
        val uri = b.streamUrl(o.id, app.store.settings.value.maxBitrate)
        op.volume = _music.value * app.output.gain.value
        op.setMediaItem(MediaItem.Builder().setMediaId(o.id).setUri(uri).build(), (from * 1000).toLong())
        op.playWhenReady = false
        op.prepare()
        val wait = o.start - serverNow
        log(if (wait > 0) "over: ${o.name} in %.1f s".format(java.util.Locale.US, wait / 1000.0) else "over: ${o.name} from %.1f s in".format(java.util.Locale.US, from))
        overJob?.cancel()
        overJob = scope.launch {
            // Ready ahead, it starts on the clock; begun already, at once from where it has got to.
            delay(wait.coerceAtLeast(0))
            if (overOn !== o) return@launch
            op.play()
            // Its time is up when the clock says, whatever is left of the file.
            delay((overEnd(o) - (now() + l.offset)).coerceAtLeast(0))
            if (overOn === o) {
                log("over: ${o.name} done")
                endOver(o)
            }
        }
        startDuck()
    }

    /** As the over item begins to sound (late, if it was slow to come): put on the clock, once. */
    private fun alignOver() {
        val op = overPlayer ?: return
        val o = overOn ?: return
        val l = live ?: return
        if (overAligned || !op.isPlaying) return
        overAligned = true
        val expected = (now() + l.offset - o.start) / 1000.0
        val position = op.currentPosition / 1000.0
        if (abs(expected - position) > NUDGE && expected >= 0 && expected < o.seconds - 1.0) {
            log("over: ${o.name} off the clock by %d ms: put right".format(java.util.Locale.US, ((expected - position) * 1000).toLong()))
            op.seekTo((expected * 1000).toLong())
        }
    }

    /** The over item [o] has played: never again, and the station comes back up from now. */
    private fun endOver(o: Over) {
        overDone += o.id
        while (overDone.size > 500) overDone.remove(overDone.first())
        overJob?.cancel()
        overJob = null
        overOn = null
        overStation = null
        overPlayer?.run {
            stop()
            clearMediaItems()
        }
        // Over before its time (a shorter file): the fade back up starts now, not at the listed end.
        val i = ducking.indexOfFirst { it.id == o.id }
        val l = live
        if (i >= 0 && l != null) {
            val played = (now() + l.offset - o.start) / 1000.0
            ducking[i] = o.copy(seconds = played.coerceIn(0.0, o.seconds))
        }
        startDuck()
    }

    /** Stop any over item (the station paused, left, or moved to another device) and give the station its volume back at once. */
    private fun stopOver() {
        overJob?.cancel()
        overJob = null
        duckJob?.cancel()
        duckJob = null
        overOn?.let { log("over: ${it.name} stopped") }
        overOn = null
        overStation = null
        ducking.clear()
        overPlayer?.run {
            stop()
            clearMediaItems()
        }
        _duck.value = 1f
    }

    /** Follow the station's level under its over items, smoothly, until it is back up. */
    private fun startDuck() {
        if (duckJob?.isActive == true) return
        duckJob = scope.launch {
            while (isActive) {
                val serverNow = now() + (live?.offset ?: skew)
                ducking.removeAll { overEnd(it) + DUCK_UP_MS < serverNow && it !== overOn }
                _duck.value = duckLevel(ducking, serverNow)
                if (ducking.isEmpty()) break
                delay(DUCK_STEP_MS)
            }
            _duck.value = 1f
        }
    }

    // ------------------------------------------------------------ the FM page

    /** The FM page: every station this listener can hear, with what's on air. */
    fun load(): Job = scope.launch {
        val b = app.backend.value
        if (b == null || !online) return@launch setStations(emptyList(), "Radio stations come from a MĒDU Server.")
        val list = runCatching { b.fmStations() }
            .onFailure { android.util.Log.w("MEDU", "MĒDU FM: stations failed", it) }
            .getOrNull()
        when {
            list == null -> setStations(emptyList(), "Stations can't be loaded.\nIs your MĒDU Server up to date?")
            list.isEmpty() -> setStations(list, "No stations on air yet.\nYour server's administrator sets them up on the MĒDU Server dashboard, under Radio stations.")
            else -> setStations(list, "")
        }
    }

    private fun setStations(list: List<FmStation>, note: String) {
        val sorted = byDial(list)
        val pairs = sorted.map { it.id to it.frequency }
        val at = place(pairs)
        band = bandFor(pairs)
        // Up the dial, in the order the stations sit on it.
        places = sorted.zip(at) { s, p -> s.id to p / 10f }.sortedBy { it.second }
        _note.value = note
        _stations.value = sorted.sortedBy { s -> places.indexOfFirst { it.first == s.id } }
        if (needle == 0f && places.isNotEmpty()) needle = placeOf(live?.id) ?: home(places.map { it.second }, band)
        sync(false)
    }

    private fun placeOf(id: String?): Float? = id?.let { places.firstOrNull { p -> p.first == id }?.second }

    // ------------------------------------------------------------ the dial

    /** Show the meter (the listener reached for the dial, pressed Next or Previous, or paused the station). */
    fun open() {
        touched = SystemClock.elapsedRealtime()
        if (meter) return
        meter = true
        idle?.cancel()
        idle = scope.launch {
            while (isActive) {
                delay(500)
                idleCheck()
            }
        }
        sync(false)
    }

    private fun close() {
        if (!meter) return
        meter = false
        idle?.cancel()
        idle = null
        // Left between stations: what is left of the last one goes.
        if (live == null) player?.let { if (removeStationSongs(it) > 0) log("took the last station's songs out of the queue") }
        sync(false)
    }

    private fun playingNow(p: Player?) =
        p != null && p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    private fun loadedNow(p: Player?) = p?.currentMediaItem != null && p.playbackState != Player.STATE_IDLE

    /** While the meter shows: has it done its job? */
    private fun idleCheck() {
        if (!foreground) return close()
        val p = player
        val since = SystemClock.elapsedRealtime() - touched
        val waiting = rest != null || leave != null || dialled.isNotEmpty()
        val liveId = live?.id
        when {
            // A paused station keeps its place on the dial in view.
            liveId != null && !playingNow(p) -> {}
            liveId != null -> {
                val onIt = placeOf(liveId)?.let { abs(it - needle) <= FULL } == true
                // Back to the bar once the station has been playing a while, and the dial left alone.
                val playingFor = heardAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L
                if (onIt && heard() && tuning == null && since >= SETTLE && playingFor >= SETTLE) close()
            }
            // Other music has taken over.
            loadedNow(p) && playingNow(p) && !waiting -> close()
            since >= GIVE_UP && !waiting -> close()
        }
    }

    /** The meter is up and has the say: Next and Previous scan, even in the moment between stations when nothing is live. */
    private fun scanning(): Boolean = meter && !(loadedNow(player) && playingNow(player) && live == null)

    /** Next and Previous go to the neighbouring station rather than through the queue. */
    fun skipsStations(): Boolean = live != null || scanning()

    /** Next or Previous while a station is live: on to the next station up (or down) the band, round to the other end after the last. */
    fun scan(up: Boolean) {
        if (places.size < 2) {
            if (_stations.value == null) {
                // The stations haven't been listed since the app started.
                scope.launch {
                    load().join()
                    if (places.size >= 2) scan(up) else app.message("No other station to scan to")
                }
                return
            }
            return app.message("No other station to scan to")
        }
        // Mid-scan nothing is live for a moment: the station nearest the needle stands in.
        val from = live?.id ?: nearest(places.map { it.second }, needle)?.let { places[it.first].first } ?: return
        val (id, mhz) = scanTo(places, from, up) ?: return
        if (foreground && app.connect.target.value == null && online) {
            // The needle glides there, through the static, and the station is tuned in.
            open()
            move(mhz)
        } else {
            needle = mhz
            tune(id)
        }
    }

    /** Why the dial can't tune right now, in words for the display. */
    private fun dialNote(): String = when {
        app.connect.target.value != null -> "Another device is playing. Switch playback to this phone to use the tuner."
        !online -> "The tuner needs a connection to your MĒDU Server."
        places.isEmpty() -> _note.value.ifEmpty { "Looking for stations…" }
        else -> ""
    }

    /** The listener moved the needle to [mhz] (dragging: it may yet move on). */
    fun move(mhz: Float) {
        if (dialNote().isNotEmpty()) return
        touched = SystemClock.elapsedRealtime()
        needle = onBand(Math.round(mhz * 50f) / 50f, band)
        sync(true)
    }

    /** The listener let go of the dial at [mhz]: a needle that is all but on a station is pulled onto it. */
    fun drop(mhz: Float) {
        val at = onBand(mhz, band)
        val near = nearest(places.map { it.second }, at)
        move(if (near != null && near.second <= LOCK) places[near.first].second else at)
    }

    /** Fine tuning: [steps] tenths of a MHz up (or down) the band. */
    fun step(steps: Int) = move((Math.round(needle * 10f) + steps) / 10f)

    /** The needle has rested on station [id]: tune in, if it is still there. */
    private fun rested(id: String) {
        val onIt = placeOf(id)?.let { abs(it - needle) <= LOCK } == true
        if (onIt && meter && foreground && dialNote().isEmpty() && live?.id != id) {
            // Only the latest station asked for is waited on: a burst of presses ends on the last.
            dialled.clear()
            dialled += id
            tune(id)
        }
        sync(false)
    }

    /** The station the needle left has faded out: stop it. */
    private fun left() {
        val off = placeOf(live?.id)?.let { abs(it - needle) }
        if (off != null && off > CAPTURE && meter && foreground) {
            leaveStation(keepSongs = true)
            selfPausing = true
            try { player?.pause() } finally { selfPausing = false }
        }
        sync(false)
    }

    /**
     * Work out, from where the needle is and what is playing, what to tune in to or leave, how
     * loud the static and the music are, and what the dial shows. [moved]: the listener has just
     * moved the needle (only that can tune a station in).
     */
    private fun sync(moved: Boolean) {
        tellPlaying()
        val p = player
        val liveId = live?.id
        val playing = playingNow(p)
        val loaded = loadedNow(p)
        // A paused station shows where it sits on the dial.
        if (liveId != null && !meter && foreground && loaded && !playing) {
            touched = SystemClock.elapsedRealtime()
            meter = true
            idle?.cancel()
            idle = scope.launch {
                while (isActive) {
                    delay(500)
                    idleCheck()
                }
            }
        }
        val onScreen = meter && foreground
        val opened = onScreen && !onScreenSeen
        onScreenSeen = onScreen
        val changed = liveSeen != liveId
        liveSeen = liveId
        // A station the dial didn't ask for (a card, or one live before the meter opened): the
        // needle goes to it. One the dial did ask for is judged by where the needle is now.
        val dialledIt = changed && liveId != null && dialled.remove(liveId)
        if ((opened || (changed && !dialledIt)) && !moved) placeOf(liveId)?.let { needle = it }
        if (needle == 0f && places.isNotEmpty()) needle = home(places.map { it.second }, band)
        if (needle != placeHeard && needle != 0f) {
            placeHeard = needle
            static?.setPlace(bandPlace(needle, band))
        }
        val note = if (onScreen) dialNote() else ""
        val active = onScreen && note.isEmpty()
        val near = nearest(places.map { it.second }, needle)
        val under = near?.takeIf { it.second <= LOCK }?.let { places[it.first].first }
        val liveOff = placeOf(liveId)?.let { abs(it - needle) }
        if (failed != null && failed != under) failed = null

        // ---- tune in once the needle has rested on a station
        val want = under?.takeIf { active && it != liveId && it !in dialled && it != failed }
        if (want == null) {
            rest?.cancel()
            rest = null
        } else if (moved) {
            rest?.cancel()
            rest = scope.launch {
                delay(REST_MS)
                rest = null
                rested(want)
            }
        }

        // ---- leave a station the needle has clearly moved away from, once it has faded
        val away = active && liveOff != null && liveOff > CAPTURE
        if (!away) {
            leave?.cancel()
            leave = null
        } else if (leave == null) {
            leave = scope.launch {
                delay(FADE_MS)
                leave = null
                left()
            }
        }

        // ---- levels
        val clock = SystemClock.elapsedRealtime()
        // Just put right on the clock, the song buffers a moment: still on air, no static over it.
        val nudging = clock - nudged < NUDGE_QUIET_MS
        val heard = liveId != null && loaded && playing && (heard() || nudging)
        // One being tuned in has arrived when its song is heard (or it has taken too long), and
        // not before the static has been heard a moment, however quickly it came.
        tuning = tuning?.takeIf { clock - it < 90_000 && !(heard && applied && clock >= holdUntil) }
        if (tuning == null) tuningId = null
        heardAt = if (heard && tuning == null) heardAt ?: clock else null
        val loading = tuning != null || (liveId != null && playing && !heard)
        val (musicMix, fade) = mix(liveOff?.let(::signal) ?: 1f)
        val suppressed = p != null && p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val hiss = when {
            // Another app has the sound (a call, say): nothing of ours over it.
            suppressed -> 0f
            // Static covers the wait, as on a radio, wherever the station was asked for and however
            // long it takes: tuning in, or the station's song still buffering.
            loading -> 1f
            // Off screen, other music playing, or the station paused: no static.
            !active || (loaded && playing && liveId == null) || (liveId != null && !playing) -> 0f
            heard -> fade
            // Nothing tuned, or a station still on its way: static covers the wait.
            else -> 1f
        }
        // What was playing gives way to the static at once.
        val music = if (tuning != null) 0f else if (active && liveId != null) musicMix else 1f
        if (asked != hiss to music) {
            asked = hiss to music
            static?.setLevel(hiss)
            _music.value = music
            // An over item is part of the station: it fades with it as the needle moves off.
            overPlayer?.volume = music * app.output.gain.value
            log("levels: static=%.2f music=%.2f (loading=$loading heard=$heard playing=$playing needle=%.2f)".format(java.util.Locale.US, hiss, music, needle))
        }

        // ---- what the dial shows
        val shownId = liveId?.takeIf { liveOff != null && liveOff <= CAPTURE } ?: under
        val stations = _stations.value.orEmpty()
        val station = stations.firstOrNull { it.id == shownId }
        val isLive = station != null && station.id == liveId
        val status = when {
            note.isNotEmpty() -> note
            station == null -> "Drag the dial to find a station"
            isLive && heard -> "On air"
            isLive && !playing -> "Paused"
            station.id == failed -> "This station can't be tuned in right now"
            isLive || rest != null || station.id in dialled -> "Tuning in…"
            else -> "Nudge the dial to tune in"
        }
        _ui.value = FmUi(
            liveId = liveId,
            name = live?.name.orEmpty(),
            mhz = placeOf(liveId) ?: 0f,
            loading = loading,
            meter = onScreen,
            needle = if (needle == 0f) band.lowMhz else needle,
            marks = places.map { (id, mhz) -> DialMark(mhz, id == liveId) },
            station = station?.name.orEmpty(),
            status = status,
            ready = note.isEmpty() && places.isNotEmpty(),
            low = band.lowMhz,
            high = band.highMhz,
            tuning = tuningId != null,
        )
    }

    /** A station's song for the queue, marked as one so its place on the station's clock isn't kept as the listener's own. */
    private fun onAirItem(t: Track): MediaItem? = PlayerConnection.playable(app, t)?.let(::onAir)

    companion object {
        private const val EXTRA_ON_AIR = "medu.onAir"

        /** [item] marked as a station's song. */
        fun onAir(item: MediaItem): MediaItem {
            val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply { putBoolean(EXTRA_ON_AIR, true) }
            return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
        }

        /**
         * The queue to keep for a restart, from the player's [items]. While a station is live
         * ([live]): its songs, marked as the station's (Play then tunes in afresh). Otherwise a
         * station's songs (left between stations) are never kept: they would come back as ordinary songs.
         */
        fun savedQueue(
            items: List<MediaItem>, index: Int, positionMs: Long, live: TunedStation?, radio: pe.boniface.medu.data.SavedRadio?,
            track: (MediaItem) -> Track? = PlayerConnection::trackOf,
        ): pe.boniface.medu.data.SavedQueue {
            if (live != null) {
                return pe.boniface.medu.data.SavedQueue(items.mapNotNull(track), index.coerceAtLeast(0), 0L, null, SavedFm(live.id, live.name, live.frequency))
            }
            val kept = items.withIndex().filter { !fromStation(it.value) }
            val at = kept.indexOfFirst { it.index == index }
            return pe.boniface.medu.data.SavedQueue(kept.mapNotNull { track(it.value) }, at.coerceAtLeast(0), if (at >= 0) positionMs.coerceAtLeast(0) else 0L, radio)
        }

        /** [item] came from a station (whether or not it is still live). */
        fun fromStation(item: MediaItem): Boolean = item.mediaMetadata.extras?.getBoolean(EXTRA_ON_AIR) == true

        /**
         * Take every station song out of [p]: a station's songs are its plan, never ordinary songs
         * to play or seek in. Whatever else is queued stays, in order. How many were taken out.
         */
        fun removeStationSongs(p: Player): Int {
            var removed = 0
            var i = p.mediaItemCount - 1
            while (i >= 0) {
                if (!fromStation(p.getMediaItemAt(i))) {
                    i--
                    continue
                }
                var from = i
                while (from > 0 && fromStation(p.getMediaItemAt(from - 1))) from--
                p.removeMediaItems(from, i + 1)
                removed += i + 1 - from
                i = from - 1
            }
            if (removed > 0 && p.mediaItemCount == 0) p.stop()
            return removed
        }

        /** Static covers a tune-in at least this long (the needle's glide), however quickly the station comes in. */
        const val HOLD_MS = 800L

        /** Ask the station for more songs once this few are left after the current one. */
        private const val LOW_WATER = 2
        /** How often a station that can't be reached is asked for again (ms). */
        private const val REJOIN_MS = 5_000L
        /** How often the station's plan is read again while tuned in (ticks of a second). */
        private const val READ_EVERY = 20
        /** How often the server's clock is read again while tuned in (ticks of a second). */
        private const val CLOCK_EVERY = 300
        /** Readings of the server's clock taken back to back, and how long tuning in waits for them (ms). */
        private const val CLOCK_SAMPLES = 5
        private const val CLOCK_WAIT_MS = 1_500L
        /** A song's place on the clock is judged this often (ms), and not again this soon after a jump. */
        private const val JUDGE_MS = 10_000L
        /** A song is put right on the clock at most this often. */
        private const val NUDGES = 3
        /** Resumed this little (seconds) off the clock, a song plays on as it is. */
        private const val RESUME_LAG = 1.5
        /** After a song is put right, its moment of buffering is not taken for the station coming in (ms). */
        private const val NUDGE_QUIET_MS = 2_000L
        /** The crossfade moves a station on at its slot's end; failing that, this long after it (seconds). */
        private const val HANDOVER_SLACK = 0.5
        /** An over item is got ready this long (ms) before it starts. */
        private const val OVER_AHEAD_MS = 15_000L
        /** The station's level under an over item is set this often (ms) while it fades. */
        private const val DUCK_STEP_MS = 40L
        /** The needle rests this long on a station before the server is asked for it. */
        private const val REST_MS = 300L
        /** A station that has been left is stopped once its music has faded. */
        private const val FADE_MS = 350L
        /** The meter gives the seek bar its place back this long after the dial was last touched, once the station is playing. */
        private const val SETTLE = 2_500L
        /** Left between stations this long, the meter and its static give up. */
        private const val GIVE_UP = 20_000L
    }
}

/** An item on air: its length on air and how far into it the station is (ms). */
data class OnAirProgress(val lengthMs: Long, val positionMs: Long)

/** [start] (server ms), [lengthS] on air (seconds), at [serverNow], heard [lagS] behind the clock; null without a length. */
fun onAirProgress(start: Long, lengthS: Double, serverNow: Long, lagS: Double = 0.0): OnAirProgress? {
    if (!(lengthS > 0.0)) return null
    val length = (lengthS * 1000).toLong()
    val at = ((positionIn(start, serverNow) - lagS) * 1000).toLong().coerceIn(0L, length)
    return OnAirProgress(length, at)
}
