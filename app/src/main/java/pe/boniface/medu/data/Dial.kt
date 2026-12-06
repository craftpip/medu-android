package pe.boniface.medu.data

import kotlin.math.abs

/*
 * The FM dial: where stations sit on the band, how well one comes in as the needle nears it,
 * and which is next up or down. Pure, and the same as the desktop app (src/tuner.rs), so a
 * station is at the same frequency on every device.
 */

/** The FM band, in tenths of a MHz: 87.5 to 108.0. */
const val BAND_LOW = 875
const val BAND_HIGH = 1080
/** Stations are kept at least this far apart (tenths of a MHz), so each has clear static on both sides. */
const val SPACING = 8
/** Within this of a station (MHz) it comes in at full strength. */
const val FULL = 0.05f
/** Within this the needle is on the station: resting here tunes in, and letting go of the dial here pulls the needle onto it. */
const val LOCK = 0.15f
/** Beyond this the station is gone: nothing of it is heard, and it is left. */
const val CAPTURE = 0.34f

/** The frequency an administrator typed, in tenths of a MHz, when it is on the FM band: "98.3", "98,3" and "98.3 FM" all are. */
fun wanted(frequency: String): Int? {
    val number = frequency.trim().takeWhile { it in '0'..'9' || it == '.' || it == ',' }.replace(',', '.')
    val mhz = number.toDoubleOrNull() ?: return null
    val tenths = Math.round(mhz * 10.0).toInt()
    return tenths.takeIf { it in BAND_LOW..BAND_HIGH }
}

/** A place on the band from a station's id alone (FNV-1a, so the same on every device and build). */
internal fun fromId(id: String): Int {
    var hash = 0xcbf29ce484222325uL
    for (b in id.toByteArray(Charsets.UTF_8)) hash = (hash xor b.toUByte().toULong()) * 0x100000001b3uL
    return BAND_LOW + (hash % (BAND_HIGH - BAND_LOW + 1).toULong()).toInt()
}

/** The free place nearest [want]: at least [spacing] from every place taken (upwards first). */
private fun freeNear(want: Int, taken: List<Int>, spacing: Int): Int? {
    for (k in 0..BAND_HIGH - BAND_LOW) {
        for (t in intArrayOf(want + k, want - k)) {
            if (t in BAND_LOW..BAND_HIGH && taken.all { abs(it - t) >= spacing }) return t
        }
    }
    return null
}

/**
 * Where each station sits on the dial, in tenths of a MHz, for `(id, frequency)` pairs.
 *
 * A station keeps the frequency it was given when that is on the band and no other station is
 * within [SPACING] of it. Of two that clash, the one with the lower id stays and the other moves
 * to the nearest free place. A station with no usable frequency gets a place worked out from its
 * id. The answer depends only on the set of stations, not their order.
 */
fun place(stations: List<Pair<String, String>>): List<Int> {
    // Those with a frequency of their own choose first, then by id.
    val order = stations.indices.sortedWith(
        compareBy<Int>({ wanted(stations[it].second) == null }, { stations[it].first }, { stations[it].second })
    )
    val taken = ArrayList<Int>(stations.size)
    val places = IntArray(stations.size) { BAND_LOW }
    for (i in order) {
        val (id, frequency) = stations[i]
        val want = wanted(frequency) ?: fromId(id)
        // A band too full for the spacing packs closer rather than leaving a station out.
        val at = (SPACING downTo 0).firstNotNullOfOrNull { freeNear(want, taken, it) } ?: want
        taken += at
        places[i] = at
    }
    return places.toList()
}

/** How well a station [distance] MHz from the needle comes in: 1 on it, 0 out of range. */
fun signal(distance: Float): Float {
    val t = ((abs(distance) - FULL) / (CAPTURE - FULL)).coerceIn(0f, 1f)
    // Eased at both ends, so the station neither snaps in nor drops out.
    return 1f - t * t * (3f - 2f * t)
}

/**
 * The music's and the static's level for a signal: an equal-power crossfade, so the two
 * together sound as loud all the way across. Clean music on the station, static alone off it.
 */
fun mix(signal: Float): Pair<Float, Float> {
    val a = signal.coerceIn(0f, 1f) * (Math.PI.toFloat() / 2f)
    return kotlin.math.sin(a) to if (signal >= 1f) 0f else kotlin.math.cos(a)
}

/** The station nearest [needle] and how far off it is (MHz). */
fun nearest(places: List<Float>, needle: Float): Pair<Int, Float>? =
    places.withIndex().map { it.index to abs(it.value - needle) }.minByOrNull { it.second }

/** Where the needle waits before it has been moved: the middle of the widest empty stretch. */
fun home(places: List<Float>): Float {
    val lo = BAND_LOW / 10f
    val hi = BAND_HIGH / 10f
    val edges = (places + listOf(lo, hi)).sorted()
    val (a, b) = edges.zipWithNext().maxByOrNull { it.second - it.first } ?: (lo to hi)
    return Math.round((a + b) / 2f * 10f) / 10f
}

/** [mhz] kept on the band. */
fun onBand(mhz: Float): Float = mhz.coerceIn(BAND_LOW / 10f, BAND_HIGH / 10f)

/** Where on the band [mhz] is, 0 at the bottom to 1 at the top. */
fun bandPlace(mhz: Float): Float = ((mhz - BAND_LOW / 10f) / ((BAND_HIGH - BAND_LOW) / 10f)).coerceIn(0f, 1f)

/**
 * Next (or Previous) while a station is live: the next station up (or down) the band from
 * [from], round to the other end after the last. [places] is each station's id and place (MHz).
 */
fun scanTo(places: List<Pair<String, Float>>, from: String, up: Boolean): Pair<String, Float>? {
    if (places.size < 2) return null
    val sorted = places.sortedBy { it.second }
    val at = sorted.indexOfFirst { it.first == from }.coerceAtLeast(0)
    return sorted[(at + if (up) 1 else sorted.size - 1) % sorted.size]
}
