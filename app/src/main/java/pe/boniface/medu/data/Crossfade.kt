package pe.boniface.medu.data

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * Crossfade: the next item begins while the one before it is still ending. Ordinary playback
 * does it by the listener's setting, a station by what its server says of each item.
 */

/** The longest crossfade the setting offers (seconds). */
const val CROSSFADE_MAX = 12

/** A track shorter than this many crossfades plays whole, without one: it would be mostly fade. */
const val CROSSFADE_TRACKS = 3

/** The incoming item under the hosts' talk rises to full level over this much (seconds) at the end of the overlap. */
const val UNDER_RISE = 1.0

/**
 * How an item comes in over the end of the one before it, for [seconds].
 * Plain: both fade, equal power, so the level doesn't dip. [cutIn]: the incoming is at full level
 * from its start (the hosts, an ad, a jingle) and only the outgoing fades out under it. [under]:
 * the outgoing (the hosts' talk) stays at full level to its end, and the incoming (a song) is held
 * at this level under it, rising to full over the last [UNDER_RISE] seconds.
 */
data class Fade(val seconds: Double, val cutIn: Boolean = false, val under: Float? = null)

/**
 * The levels (0 to 1) of the outgoing and the incoming item [t] seconds into an overlap as [fade]
 * says. Before it, the outgoing is at full level; after it, the incoming is, and the outgoing is gone.
 */
fun crossLevels(t: Double, fade: Fade): Pair<Float, Float> {
    val length = fade.seconds
    if (length <= 0 || t >= length) return 0f to 1f
    val x = (t / length).coerceIn(0.0, 1.0)
    val under = fade.under
    return when {
        under != null -> {
            val rise = minOf(UNDER_RISE, length)
            val r = ((t - (length - rise)) / rise).coerceIn(0.0, 1.0)
            // Eased, so the song comes up from under the voice without a step.
            val eased = sin(PI / 2 * r).let { it * it }
            val low = under.coerceIn(0f, 1f).toDouble()
            1f to (low + (1 - low) * eased).toFloat()
        }
        fade.cutIn -> cos(PI / 2 * x).toFloat() to 1f
        else -> cos(PI / 2 * x).toFloat() to sin(PI / 2 * x).toFloat()
    }
}

/**
 * Where (ms into a track of [durationMs]) ordinary playback crosses to the next with the listener's
 * [crossfade] (seconds, 0 = off), or null when it plays to its end: no crossfade set, nothing
 * after it, the track repeating, its length unknown, or too short for one.
 */
fun crossfadeAt(crossfade: Int, durationMs: Long, hasNext: Boolean, repeatOne: Boolean): Long? {
    if (crossfade <= 0 || !hasNext || repeatOne || durationMs <= 0) return null
    val fadeMs = crossfade.coerceAtMost(CROSSFADE_MAX) * 1000L
    if (durationMs < CROSSFADE_TRACKS * fadeMs) return null
    return durationMs - fadeMs
}

/**
 * On a station: where (ms) the item on air for [lengthSec] gives way to the next, which comes in
 * as [next] says, and how. The tail beyond its time on air is in the file (the server made the
 * slot that much shorter), but only as much of it as the file of [durationMs] has is used (its
 * length unknown: as the server says). Null without a fade, or with no tail to play.
 */
fun stationCross(lengthSec: Double, durationMs: Long, next: Fade?): Pair<Long, Fade>? {
    if (next == null || next.seconds <= 0 || lengthSec <= 0) return null
    val at = (lengthSec * 1000).toLong()
    val tail = if (durationMs > 0) minOf(next.seconds, (durationMs - at) / 1000.0) else next.seconds
    if (tail < MIN_TAIL) return null
    return at to next.copy(seconds = tail)
}

/** Less tail than this (seconds) is not worth a second player. */
private const val MIN_TAIL = 0.2
