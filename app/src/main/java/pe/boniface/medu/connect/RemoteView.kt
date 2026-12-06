package pe.boniface.medu.connect

import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.DeviceQueue
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.TunedStation
import pe.boniface.medu.data.extrapolate

/** What another device is playing, while this phone follows it. */
data class RemoteState(
    val device: Device,
    val track: Track?,
    val playing: Boolean,
    val positionMs: Long,
    /** Elapsed ms when [positionMs] was true. */
    val at: Long,
    val volume: Int?,
    val muted: Boolean,
    val queueLength: Int?,
    val shuffle: Boolean = false,
    /** Player.REPEAT_MODE_* */
    val repeatMode: Int = 0,
    /** The device's queue, once fetched and while it still matches the playing track. */
    val queue: DeviceQueue? = null,
    /** The MĒDU FM station the device is tuned to, or null: shown live, as this phone's own station is. */
    val fm: TunedStation? = null,
) {
    /** The fetched queue, if its current entry is the track playing now. */
    val liveQueue: DeviceQueue?
        get() = queue?.takeIf { q -> track != null && q.tracks.getOrNull(q.index)?.id == track.id }

    fun position(now: Long): Long = extrapolate(positionMs, !playing, at, now, track?.durationMs ?: 0)
}

/** A value set from here that the device hasn't reported yet; shown instead of the report until [untilMs]. */
data class Wanted<T>(val value: T, val untilMs: Long)

/** A seek from here: [positionMs] at elapsed [atMs]. */
data class Seek(val positionMs: Long, val atMs: Long)

/**
 * Commands sent to the followed device whose effect hasn't come back in a device list yet
 * (one-player.md "pending until confirmed"). Each is shown instead of the device's report until
 * a list confirms it or its deadline passes, so a push that is older than the command doesn't
 * make the icon bounce.
 */
data class Pending(
    val deviceId: String,
    val playing: Wanted<Boolean>? = null,
    val seek: Wanted<Seek>? = null,
    val volume: Wanted<Int>? = null,
    val muted: Wanted<Boolean>? = null,
    val shuffle: Wanted<Boolean>? = null,
    val repeat: Wanted<Int>? = null,
) {
    val empty: Boolean get() = playing == null && seek == null && volume == null && muted == null && shuffle == null && repeat == null

    /** The earliest deadline, for a recompute when it passes. */
    val nextDeadline: Long? get() = listOfNotNull(playing, seek, volume, muted, shuffle, repeat).minOfOrNull { it.untilMs }

    /**
     * Drop what [d]'s report (received at [listAt]) confirms and what timed out by [now]. A seek
     * is confirmed once the reported position is within [SEEK_SLACK_MS] of where it should be.
     */
    fun reconcile(d: Device?, listAt: Long, now: Long): Pending {
        if (d == null || d.id != deviceId) return Pending(deviceId)
        val p = d.playing ?: d.resume?.copy(paused = true)
        fun <T> Wanted<T>?.keep(reported: T?): Wanted<T>? = this?.takeIf { now < it.untilMs && it.value != reported }
        val playingKept = playing.keep(p?.let { !it.paused })
        val seekKept = seek?.takeIf { w ->
            if (now >= w.untilMs) return@takeIf false
            // A pause or resume holds its position until the device reports the new state.
            if (playingKept != null) return@takeIf true
            val reported = p?.let { extrapolate(it.positionMs, it.paused, listAt, now, it.track.durationMs) } ?: return@takeIf true
            val wantedNow = extrapolate(w.value.positionMs, p.paused, w.value.atMs, now, p.track.durationMs)
            kotlin.math.abs(reported - wantedNow) > SEEK_SLACK_MS
        }
        return copy(
            playing = playingKept,
            seek = seekKept,
            volume = volume.keep(d.volume),
            muted = muted.keep(d.muted),
            shuffle = shuffle.keep(d.shuffle),
            repeat = repeat.keep(d.repeatMode),
        )
    }

    /** What a command can be waiting on. */
    enum class Field { Playing, Seek, Volume, Muted, Shuffle, Repeat }

    /** The command for [fields] went out ([until]: show them that much longer) or failed (null: drop them). */
    fun settle(fields: Set<Field>, until: Long?): Pending {
        fun <T> Wanted<T>?.s(f: Field): Wanted<T>? = if (this == null || f !in fields) this else until?.let { copy(untilMs = it) }
        return copy(
            playing = playing.s(Field.Playing), seek = seek.s(Field.Seek), volume = volume.s(Field.Volume),
            muted = muted.s(Field.Muted), shuffle = shuffle.s(Field.Shuffle), repeat = repeat.s(Field.Repeat),
        )
    }

    companion object {
        /** How long a command's effect is shown before the device's own report wins again. */
        const val HOLD_MS = 4_000L
        const val SEEK_SLACK_MS = 2_500L
    }
}

/**
 * How [d] is shown, from its report (received at [listAt]), the commands still [pending] and the
 * view [before] (for a blank push between tracks, and the fetched queue). [known] hydrates a track
 * from the library (its own cover rather than the album's).
 */
fun remoteView(d: Device, listAt: Long, before: RemoteState?, pending: Pending?, known: (Track) -> Track, now: Long): RemoteState {
    val p = d.playing ?: d.resume?.copy(paused = true)
    val same = before?.device?.id == d.id
    val w = pending?.takeIf { it.deviceId == d.id }
    // A blank push (the device between tracks, or a stopped report) keeps the last track, paused,
    // rather than hiding the player for a moment.
    val held = if (p == null && same) before?.track else null
    val reportedPlaying = p != null && !p.paused
    val playing = w?.playing?.value ?: reportedPlaying
    val track = p?.track?.let(known) ?: held
    val duration = track?.durationMs ?: 0
    // Where the song is now, then frozen or moving on from here as [playing] says.
    val (pos, at) = when {
        w?.seek != null -> w.seek.value.positionMs to w.seek.value.atMs
        p != null && w?.playing == null && keepsClock(before.takeIf { same }, p, listAt, now) -> before!!.positionMs to before.at
        p != null -> p.positionMs to listAt
        held != null -> before!!.position(now) to now
        else -> 0L to now
    }
    val moving = if (w?.seek != null) w.playing?.value ?: reportedPlaying else reportedPlaying
    val posNow = extrapolate(pos, !moving, at, now, duration)
    val volume = w?.volume?.value
    return RemoteState(
        device = d,
        track = track,
        playing = playing,
        positionMs = if (playing == moving) pos else posNow,
        at = if (playing == moving) at else now,
        volume = volume ?: d.volume,
        muted = w?.muted?.value ?: if (volume != null) false else d.muted,
        queueLength = p?.queueLength,
        shuffle = w?.shuffle?.value ?: d.shuffle ?: before?.takeIf { same }?.shuffle ?: false,
        repeatMode = w?.repeat?.value ?: d.repeatMode ?: before?.takeIf { same }?.repeatMode ?: 0,
        queue = before?.takeIf { same }?.queue,
        // A blank push between a station's songs keeps it live.
        fm = p?.fm ?: if (held != null) before?.fm else null,
    )
}

/**
 * How far a report may disagree with the position shown, while the same song keeps playing,
 * before the bar jumps to it (G1 in docs/USER-REQUESTS.md). The bar moves on with this phone's
 * clock between reports. The server now keeps one position clock per device (deployed
 * 2026-11-19), so its estimates only differ from ours by network delay and report rounding;
 * smaller corrections are ignored and the bar never steps back. A seek on the device moves it
 * further than this, and a seek from here, a track change and a pause or resume always take
 * the report.
 */
const val DRIFT_TOLERANCE_MS = 3_000L

/**
 * Keep the clock of [before] (the view shown until now) instead of [p]'s report received at
 * [listAt]: both say the same song is playing and the report is within [DRIFT_TOLERANCE_MS] of
 * where the bar is now.
 */
fun keepsClock(before: RemoteState?, p: DevicePlayback, listAt: Long, now: Long): Boolean {
    if (before == null || !before.playing || p.paused) return false
    if (before.track?.id != p.track.id) return false
    val shown = before.position(now)
    val reported = extrapolate(p.positionMs, false, listAt, now, p.track.durationMs)
    // At the end of the song the bar waits there; the next song's report takes over.
    return kotlin.math.abs(reported - shown) <= DRIFT_TOLERANCE_MS
}
