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
/** Frequencies taken as meant for the dial at all (tenths of a MHz): an administrator's "69.7" is. */
const val ANY_LOW = 500
const val ANY_HIGH = 1500
/** Stations given no frequency of their own are placed at least this far from the others (tenths of a MHz), so each has clear static on both sides. */
const val SPACING = 8
/** Within this of a station (MHz) it comes in at full strength. */
const val FULL = 0.05f
/** Within this the needle is on the station: resting here tunes in, and letting go of the dial here pulls the needle onto it. */
const val LOCK = 0.15f
/** Beyond this the station is gone: nothing of it is heard, and it is left. */
const val CAPTURE = 0.34f

/**
 * The dial's range, in tenths of a MHz: the FM band, reaching further when a station is given a
 * frequency outside it, so every station sits at its own number and they follow one another up
 * the dial in order.
 */
data class Band(val low: Int = BAND_LOW, val high: Int = BAND_HIGH) {
    val lowMhz: Float get() = low / 10f
    val highMhz: Float get() = high / 10f
    val spanMhz: Float get() = (high - low).coerceAtLeast(10) / 10f
    /** Numbers every 4 MHz on the FM band, further apart on a wider dial. */
    val every: Int get() = if (spanMhz > 30f) 8 else 4
}

val FM_BAND = Band()

/** The frequency an administrator typed, in tenths of a MHz, when it is plainly one: "98.3", "98,3", "98.3 FM" and "69.7" all are. */
fun wanted(frequency: String): Int? {
    val number = frequency.trim().takeWhile { it in '0'..'9' || it == '.' || it == ',' }.replace(',', '.')
    val mhz = number.toDoubleOrNull() ?: return null
    val tenths = Math.round(mhz * 10.0).toInt()
    return tenths.takeIf { it in ANY_LOW..ANY_HIGH }
}

/** The dial wide enough for every station given a number (`(id, frequency)` pairs), in whole MHz. */
fun bandFor(stations: List<Pair<String, String>>): Band {
    val given = stations.mapNotNull { wanted(it.second) }
    val lo = given.filter { it < BAND_LOW }.minOfOrNull { Math.floorDiv(it - 5, 10) * 10 } ?: BAND_LOW
    val hi = given.filter { it > BAND_HIGH }.maxOfOrNull { Math.floorDiv(it + 14, 10) * 10 } ?: BAND_HIGH
    return Band(lo, hi)
}

/** A place on the dial from a station's id alone (FNV-1a, so the same on every device and build). */
internal fun fromId(id: String, band: Band = FM_BAND): Int {
    var hash = 0xcbf29ce484222325uL
    for (b in id.toByteArray(Charsets.UTF_8)) hash = (hash xor b.toUByte().toULong()) * 0x100000001b3uL
    return band.low + (hash % (band.high - band.low + 1).toULong()).toInt()
}

/** The free place nearest [want]: at least [spacing] from every place taken (upwards first). */
private fun freeNear(want: Int, taken: List<Int>, spacing: Int, band: Band): Int? {
    for (k in 0..band.high - band.low) {
        for (t in intArrayOf(want + k, want - k)) {
            if (t in band.low..band.high && taken.all { abs(it - t) >= spacing }) return t
        }
    }
    return null
}

/**
 * Where each station sits on the dial, in tenths of a MHz, for `(id, frequency)` pairs, on the
 * dial [bandFor] gives them.
 *
 * A station is always shown at the frequency it was given, however close another is (only two
 * given the very same one are told apart, by a tenth). A station with no usable frequency gets
 * a place worked out from its id, clear of the others. The answer depends only on the set of
 * stations, not their order, so a station is found at the same frequency every time.
 */
fun place(stations: List<Pair<String, String>>): List<Int> {
    val band = bandFor(stations)
    // Those with a frequency of their own choose first, then by id.
    val order = stations.indices.sortedWith(
        compareBy<Int>({ wanted(stations[it].second) == null }, { stations[it].first }, { stations[it].second })
    )
    val taken = ArrayList<Int>(stations.size)
    val places = IntArray(stations.size) { band.low }
    for (i in order) {
        val (id, frequency) = stations[i]
        val given = wanted(frequency)
        val want = given ?: fromId(id, band)
        // A band too full for the spacing packs closer rather than leaving a station out.
        val widest = if (given != null) 1 else SPACING
        val at = (widest downTo 0).firstNotNullOfOrNull { freeNear(want, taken, it, band) } ?: want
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
fun home(places: List<Float>, band: Band = FM_BAND): Float {
    val lo = band.lowMhz
    val hi = band.highMhz
    val edges = (places + listOf(lo, hi)).sorted()
    val (a, b) = edges.zipWithNext().maxByOrNull { it.second - it.first } ?: (lo to hi)
    return Math.round((a + b) / 2f * 10f) / 10f
}

/** [mhz] kept on the dial. */
fun onBand(mhz: Float, band: Band = FM_BAND): Float = mhz.coerceIn(band.lowMhz, band.highMhz)

/** Where on the dial [mhz] is, 0 at the bottom to 1 at the top. */
fun bandPlace(mhz: Float, band: Band = FM_BAND): Float = ((mhz - band.lowMhz) / band.spanMhz).coerceIn(0f, 1f)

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
