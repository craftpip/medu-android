package pe.boniface.medu.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs

/*
 * MĒDU FM: stations that are always on air (MĒDU Server). The server runs each station on
 * its own clock; tuning in plays the song on air from where the clock has got to. Same rules
 * as the desktop app (src/fm.rs).
 */

/** Off the station's clock by more than this (seconds): catch up. */
const val DRIFT = 3.0
/**
 * An item no longer than this (seconds) is spoken, or as good as: an ad, the news, a host's
 * link, a jingle. Its first words are the point of it, so it is always heard from its start.
 */
const val SPOKEN = 90.0
/**
 * A spoken item that comes on up to this late (seconds) plays from its start all the same,
 * this much behind the station's clock; the next song makes up for it. Later than this, or
 * an item coming on this early, it just follows the clock.
 */
const val LATE_OK = 8.0
/**
 * Tuning in with this little (seconds) left of the item on air: the next one instead, from
 * its start, a moment early. (The server gives a studio change a few seconds' notice, then
 * asks everyone tuned in to tune in again.)
 */
const val LEAD = 6.0
/** Tuning in to a spoken item this few seconds after it began: from its start. */
const val REWIND = 4.0

/**
 * A song on a station's clock: it starts at [start] (server ms) and is on air for [seconds],
 * less than the song when the studio cut it short. With a [fade], it comes in over the end of
 * the one before, which plays on that much past its time on air.
 */
data class OnAir(val track: Track, val start: Long, val seconds: Double, val fade: Fade? = null)

/** On air for [seconds] of a song [duration] seconds long: cut short in the studio, it ends when the clock says, not when the song does. */
fun cutShort(seconds: Double, duration: Double): Boolean = seconds < duration - DRIFT

/** A station: what's on air now, then what follows, in order. */
data class FmStation(
    val id: String,
    val name: String,
    /** What the dial shows, such as "98.3" ("" = none). */
    val frequency: String = "",
    val description: String = "",
    val onAir: List<OnAir> = emptyList(),
    /** The server's clock when it answered (ms). */
    val serverTime: Long = 0,
    /** What the studio plays over the station and hasn't finished yet. */
    val over: List<Over> = emptyList(),
)

/**
 * Audio the studio plays OVER a station (an announcement, an ad, a jingle) without changing its
 * plan: from [start] (server ms) for [seconds], with the station turned down to [duck] times its
 * volume under it (1 = not at all, 0 = silent). Its audio comes like any song's, by [id].
 */
data class Over(val id: String, val start: Long, val seconds: Double, val duck: Float, val name: String = "")

@Serializable
internal data class OnAirWire(
    val item: JfItem, val start: Long = 0, val seconds: Double = 0.0,
    val fade: Double = 0.0,
    @SerialName("cut_in") val cutIn: Boolean = false,
    val under: Double? = null,
) {
    /** How it comes in over the item before; null to follow it plainly. */
    fun fade(): Fade? = fade.takeIf { it > 0 && it.isFinite() }?.let {
        Fade(it, cutIn = cutIn && under == null, under = under?.toFloat()?.coerceIn(0f, 1f))
    }
}

@Serializable
internal data class OverWire(val id: String = "", val start: Long = 0, val seconds: Double = 0.0, val duck: Double = 1.0, val name: String = "")

/** A station as `GET /backend/v1/fm` and `/fm/{id}` carry it. */
@Serializable
internal data class FmWire(
    val id: String,
    val name: String = "",
    val frequency: String = "",
    val description: String = "",
    val now: OnAirWire,
    val next: List<OnAirWire> = emptyList(),
    @SerialName("server_time") val serverTime: Long = 0,
    val over: List<OverWire> = emptyList(),
)

@Serializable
internal data class FmListWire(val stations: List<FmWire> = emptyList())

internal fun FmWire.toStation(track: (JfItem) -> Track) = FmStation(
    id = id, name = name, frequency = frequency, description = description,
    onAir = (listOf(now) + next).map { OnAir(track(it.item), it.start, it.seconds, it.fade()) },
    serverTime = serverTime,
    over = over.filter { it.id.isNotEmpty() && it.seconds > 0 }
        .map { Over(it.id, it.start, it.seconds, it.duck.toFloat().coerceIn(0f, 1f), it.name) },
)

/** Where the station is in a song that started at [start], in seconds, at [serverNow]. */
fun positionIn(start: Long, serverNow: Long): Double = (serverNow - start) / 1000.0

/**
 * What to play on tuning in: the index of the song on air now, and where to start it. A song
 * that has all but ended gives way to the next, which then starts from its beginning, a moment
 * early; a spoken item only just begun is heard from its start. Null when nothing is left on air.
 */
fun tunePlan(onAir: List<OnAir>, serverNow: Long): Pair<Int, Double>? {
    for ((i, o) in onAir.withIndex()) {
        val at = positionIn(o.start, serverNow)
        val left = o.seconds - at
        val cut = cutShort(o.seconds, o.track.durationMs / 1000.0)
        val ending = left < 1.0 || (i < onAir.lastIndex && left < LEAD && (cut || at > REWIND))
        if (ending) continue
        return i to if (o.seconds <= SPOKEN && at <= REWIND) 0.0 else maxOf(at, 0.0)
    }
    return null
}

/**
 * Where, in a station's plan read again, the item playing here is (the one with [id] that began
 * at [start]), or null when it is no longer on air at [serverNow]: taken off, moved, or over
 * by more than a late start allows.
 */
fun planIndex(onAir: List<OnAir>, serverNow: Long, id: String?, start: Long?): Int? {
    val i = onAir.indexOfFirst { it.track.id == id && it.start == start }
    if (i < 0) return null
    // Heard a little behind the clock (a spoken item that came on late), it is let finish.
    return i.takeIf { positionIn(onAir[i].start, serverNow) < onAir[i].seconds + LATE_OK }
}

/**
 * A song heard from its start [late] seconds after the clock has it start (below 0: early): the
 * lag it plays on with, or null to catch up with the clock instead. A spoken item a few seconds
 * late still starts at its beginning; a song more than [DRIFT] late starts that far in, which is
 * how the lag left by a spoken item is made up. Starting early is let be: going back would play
 * the opening twice.
 */
fun lagAtStart(late: Double, seconds: Double): Double? {
    val most = if (seconds <= SPOKEN) LATE_OK else DRIFT
    return late.takeIf { it in -LATE_OK..most }
}

/** Server clock minus this phone's: the server answered half way through the round trip, as near as we can tell. */
fun clockOffset(serverTime: Long, asked: Long, answered: Long): Long = serverTime - (asked + answered) / 2

/** One reading of the server's clock (`GET /backend/v1/time`): its [serverTime], and this phone's clock when it was [asked] and [answered] (ms). */
data class ClockSample(val serverTime: Long, val asked: Long, val answered: Long) {
    val rtt: Long get() = answered - asked
}

/**
 * Server clock minus this phone's, from readings taken back to back: the quickest round trip
 * says it best, as a slow one may have waited on either leg. Null with nothing usable.
 */
fun bestOffset(samples: List<ClockSample>): Long? =
    samples.filter { it.serverTime > 0 && it.rtt >= 0 }.minByOrNull { it.rtt }?.let { clockOffset(it.serverTime, it.asked, it.answered) }

/** Off the station's clock by more than this (seconds), a song that plays on is put right. */
const val NUDGE = 0.35
/** Not put right this close (seconds) to the end of the song: it is about to give way anyway. */
const val NUDGE_END = 3.0

/**
 * Where to put a song that is at [position] when the clock says [expected] (seconds into it, on
 * air for [length]), or null to let it play on: near enough, not begun yet by the clock, or so
 * close to its end that a jump would only clip it.
 */
fun driftFix(position: Double, expected: Double, length: Double): Double? =
    expected.takeIf { it >= 0 && it < length - NUDGE_END && position < length - NUDGE_END && abs(it - position) > NUDGE }

/** How much faster or slower a song plays while it is brought back onto the clock. */
const val TRIM = 0.04f
/** Back on the clock when this near it (seconds). */
const val TRIM_DONE = 0.05

/**
 * The speed to play a song at, [position] when the clock says [expected] (seconds into it, on
 * air for [length]): a touch faster when it is behind, slower when ahead, 1 when it is near
 * enough, not begun yet by the clock, or close to its end. [trimming]: it is being brought back
 * already, which goes on until it is there.
 */
fun trimSpeed(position: Double, expected: Double, length: Double, trimming: Boolean): Float {
    if (expected < 0 || expected >= length - NUDGE_END || position >= length - NUDGE_END) return 1f
    val off = expected - position
    if (abs(off) <= if (trimming) TRIM_DONE else NUDGE) return 1f
    return if (off > 0) 1f + TRIM else 1f - TRIM
}

/** An over item starting with this little (seconds) left is not worth starting. */
const val OVER_LAST = 0.5
/** The station turns down over this long (ms) before an over item starts... */
const val DUCK_DOWN_MS = 500L
/** ...and back up over this long (ms) after it ends. */
const val DUCK_UP_MS = 1_000L

/** When [o] ends (server ms). */
fun overEnd(o: Over): Long = o.start + (o.seconds * 1000).toLong()

/** Where (seconds) to start [o] from at [serverNow]: 0 before it begins, null once it has (all but) ended. */
fun overOffset(o: Over, serverNow: Long): Double? {
    val at = (serverNow - o.start) / 1000.0
    return if (at >= o.seconds - OVER_LAST) null else maxOf(at, 0.0)
}

/**
 * The over item to get ready at [serverNow]: the first not [done] that has not ended and starts
 * within [ahead] ms (or has begun already). Null when none is due.
 */
fun nextOver(over: List<Over>, serverNow: Long, done: Set<String>, ahead: Long): Over? =
    over.filter { it.id !in done && overOffset(it, serverNow) != null && it.start - serverNow <= ahead }.minByOrNull { it.start }

/**
 * How loud the station is (times its own volume) at [serverNow] under the over items [over]: down
 * to each one's duck over [DUCK_DOWN_MS] before it starts, held, and back up over [DUCK_UP_MS]
 * after it ends. Where two overlap, the lower wins.
 */
fun duckLevel(over: List<Over>, serverNow: Long): Float = over.minOfOrNull { o ->
    val end = overEnd(o)
    // How far down it is, 0 (not at all) to 1 (all the way to its duck).
    val down = when {
        serverNow < o.start - DUCK_DOWN_MS -> 0f
        serverNow < o.start -> (serverNow - (o.start - DUCK_DOWN_MS)).toFloat() / DUCK_DOWN_MS
        serverNow <= end -> 1f
        serverNow < end + DUCK_UP_MS -> 1f - (serverNow - end).toFloat() / DUCK_UP_MS
        else -> 0f
    }
    1f - down * (1f - o.duck.coerceIn(0f, 1f))
} ?: 1f

/** What a station's dial shows: "98.3 Midnight FM", or the name alone. */
fun fmLabel(s: FmStation): String = if (s.frequency.isEmpty()) s.name else "${s.frequency} ${s.name}"

/** Up the dial: by frequency, then those without one, by name. */
fun byDial(list: List<FmStation>): List<FmStation> {
    fun f(s: FmStation) = s.frequency.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    return list.sortedWith { a, b ->
        val (x, y) = f(a) to f(b)
        val byFrequency = when {
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> 0
        }
        if (byFrequency != 0) byFrequency else a.name.lowercase().compareTo(b.name.lowercase())
    }
}

/**
 * The songs coming up on a station, each once and not the one playing: a station that loops
 * one song would otherwise list it over and over.
 */
fun upcomingOnce(upcoming: List<Track>, playingId: String?): List<Track> {
    val seen = HashSet<String>()
    return upcoming.filter { it.id != playingId && seen.add(it.id) }
}
