package pe.boniface.medu.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * MĒDU FM: stations that are always on air (MĒDU Server). The server runs each station on
 * its own clock; tuning in plays the song on air from where the clock has got to. Same rules
 * as the desktop app (src/fm.rs).
 */

/** A song on a station's clock: it starts at [start] (server ms) and lasts [seconds]. */
data class OnAir(val track: Track, val start: Long, val seconds: Double)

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
)

@Serializable
internal data class OnAirWire(val item: JfItem, val start: Long = 0, val seconds: Double = 0.0)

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
)

@Serializable
internal data class FmListWire(val stations: List<FmWire> = emptyList())

internal fun FmWire.toStation(track: (JfItem) -> Track) = FmStation(
    id = id, name = name, frequency = frequency, description = description,
    onAir = (listOf(now) + next).map { OnAir(track(it.item), it.start, it.seconds) },
    serverTime = serverTime,
)

/** Where the station is in a song that started at [start], in seconds, at [serverNow]. */
fun positionIn(start: Long, serverNow: Long): Double = (serverNow - start) / 1000.0

/**
 * What to play on tuning in: the index of the song on air now, and where to start it. A song
 * that has all but ended gives way to the next; null when nothing is left on air.
 */
fun tunePlan(onAir: List<OnAir>, serverNow: Long): Pair<Int, Double>? {
    for ((i, o) in onAir.withIndex()) {
        val at = positionIn(o.start, serverNow)
        if (at < o.seconds - 1.0) return i to maxOf(at, 0.0)
    }
    return null
}

/** Server clock minus this phone's: the server answered half way through the round trip, as near as we can tell. */
fun clockOffset(serverTime: Long, asked: Long, answered: Long): Long = serverTime - (asked + answered) / 2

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
