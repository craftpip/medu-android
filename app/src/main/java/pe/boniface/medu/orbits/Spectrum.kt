// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/spectrum.rs).
package pe.boniface.medu.orbits

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The spectrum the Orbits picture moves to: the newest music from the audio tap, through an FFT,
 * gathered into log-spaced bands, levelled over time and between neighbours, much as AudiOrbits'
 * audio helper does with what Wallpaper Engine hands it.
 */
class Spectrum(rate: Int) {
    private val window = FloatArray(N) { i -> (0.5 - 0.5 * cos(2.0 * PI * i / N)).toFloat() }
    private val rev = IntArray(N) { i -> Integer.reverse(i) ushr (32 - BITS) }
    private val twR = FloatArray(N / 2) { k -> cos(-2.0 * PI * k / N).toFloat() }
    private val twI = FloatArray(N / 2) { k -> sin(-2.0 * PI * k / N).toFloat() }
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    internal var bins: Array<IntArray> = emptyArray()
        private set
    /** The bands' centres, for the tilt that evens out music's fall towards the top. */
    private var tilt = FloatArray(BANDS)
    private var rate = 0
    internal val raw = FloatArray(BANDS)
    /** The bands as the picture uses them, 0..1. */
    val data = FloatArray(BANDS)
    var max = 0f
        private set
    /** How hard it hits, weighted to the bass (AudiOrbits' "intensity"); about 0..30. */
    var intensity = 0f
        private set
    var silent = true
        private set

    init {
        setRate(rate)
    }

    private fun setRate(rate: Int) {
        if (rate == this.rate || rate == 0) return
        this.rate = rate
        bins = bandBins(rate, N, BANDS)
        // +3 dB an octave about 1 kHz: pink noise reads flat.
        tilt = FloatArray(BANDS) { b -> 3f * log2(bandEdge(b + 0.5f) / 1000f) }
    }

    /** Take in the newest [N] samples ([rate] Hz), [dt] seconds after the last. */
    fun update(samples: FloatArray, rate: Int, dt: Float) {
        setRate(rate)
        for (i in 0 until N) {
            val s = if (i < samples.size) samples[i] else 0f
            val j = rev[i]
            re[j] = s * window[i]
            im[j] = 0f
        }
        fft(re, im)
        // A full-scale sine reads 1 (the Hann window halves it).
        val norm = 4f / N
        for (b in 0 until BANDS) {
            val (lo, hi) = bins[b].let { it[0] to it[1] }
            var peak = 0f
            for (k in lo until hi) peak = maxOf(peak, re[k] * re[k] + im[k] * im[k])
            val db = 10f * log10(maxOf(peak * norm * norm, 1e-12f)) + tilt[b]
            raw[b] = ((db - FLOOR_DB) / (TOP_DB - FLOOR_DB)).coerceIn(0f, 1f)
        }
        level(dt)
    }

    /** Nothing playing: the bands fall away as they would to silence. */
    fun quiet(dt: Float) {
        raw.fill(0f)
        level(dt)
    }

    private fun level(dt: Float) {
        val keep = TIME_SMOOTHING.pow(dt * 60f)
        // Neighbours share a little ("value smoothing"), then each band eases from where it was.
        for (b in 0 until BANDS) {
            val lo = maxOf(b - 1, 0)
            val hi = minOf(b + 1, BANDS - 1)
            val near = (raw[lo] + 2f * raw[b] + raw[hi]) / 4f
            data[b] = near - (near - data[b]) * keep
        }
        var sum = 0f
        var max = 0f
        var bass = 0f
        var mids = 0f
        var peaks = 0f
        for (b in 0 until BANDS) {
            val v = data[b]
            max = maxOf(max, v)
            sum += v
            when {
                b < BANDS / 8 -> bass += v
                b > BANDS * 5 / 8 -> peaks += v / 1.5f
                else -> mids += v / 1.25f
            }
        }
        val average = sum / BANDS
        this.max = max
        silent = max < SILENT
        // AudiOrbits' own formula, over twice the bands this has.
        intensity = if (silent) 0f else (2f * (bass * 6f - mids + peaks) / 6f / average).coerceIn(0f, 30f)
    }

    /** In-place radix-2 FFT; the input is already in bit-reversed order. */
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                for (k in 0 until half) {
                    val wr = twR[k * step]
                    val wi = twI[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += size
            }
            size *= 2
        }
    }

    companion object {
        /** Samples per spectrum (the tap keeps at least this many). */
        const val N = 2048
        private const val BITS = 11
        /** Bands, lowest first. */
        const val BANDS = 64
        const val LOW_HZ = 30f
        const val HIGH_HZ = 16_000f
        /** What the bands read on a scale of 0 to 1: this many dB below full scale is 0, [TOP_DB] is 1. */
        private const val FLOOR_DB = -72f
        private const val TOP_DB = -12f
        /** Each band's new value keeps this much of the old one per 1/60 s ("time smoothing"). */
        private const val TIME_SMOOTHING = 0.65f
        /** The loudest band below this is silence. */
        private const val SILENT = 0.02f

        /** Frequency at band position [b] (0 = [LOW_HZ], [BANDS] = [HIGH_HZ]). */
        private fun bandEdge(b: Float): Float = LOW_HZ * (HIGH_HZ / LOW_HZ).pow(b / BANDS)

        /**
         * The FFT bins (`lo until hi`) each band reads at [rate]: log-spaced, every band at least
         * one bin, in order, and never past the top of the spectrum.
         */
        fun bandBins(rate: Int, n: Int, bands: Int): Array<IntArray> {
            val hzPerBin = rate.toFloat() / n
            val top = n / 2
            var next = 1
            return Array(bands) { b ->
                val loF = LOW_HZ * (HIGH_HZ / LOW_HZ).pow(b.toFloat() / bands)
                val hiF = LOW_HZ * (HIGH_HZ / LOW_HZ).pow((b + 1).toFloat() / bands)
                var lo = minOf(maxOf((loF / hzPerBin).roundToInt(), 1), top - 1)
                var hi = minOf((hiF / hzPerBin).roundToInt(), top)
                // The low bands are narrower than a bin: they read the nearest one, which may be shared.
                lo = minOf(maxOf(lo, minOf(next, lo + 1)), top - 1)
                hi = minOf(maxOf(hi, lo + 1), top)
                next = hi
                intArrayOf(lo, hi)
            }
        }
    }
}
