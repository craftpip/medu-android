// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/gen.rs).
package pe.boniface.medu.orbits

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The orbit generator: a port of AudiOrbits' level worker (js/worker/levelWorker.js, by Hexxon,
 * GPLv3), through the desktop app's Rust port. Each level is a set of subsets of points from Barry
 * Martin's Hopalong iteration (one of three variants), with its parameters a–e drawn at random
 * between the wallpaper's default limits, rescaled to ±[SCALE] and opened up in the middle (its
 * "tunnel").
 */
object Gen {
    /** Half the width a level is scaled to (AudiOrbits' `scaling_factor`). */
    const val SCALE = 1800f
    /** The tunnel's inner and outer radius, as fractions of [SCALE] (its defaults, 2 %). */
    const val TUNNEL_INNER = 0.02f
    const val TUNNEL_OUTER = 0.02f

    // The parameters' limits (AudiOrbits' project defaults).
    private val A = -25f to 25f
    private val B = 0.25f to 1.7f
    private val C = 5f to 16f
    private val D = 1f to 9f
    private val E = 1f to 10f

    /**
     * One level: [subsets] runs of [points] (x, y) pairs each, subset after subset, into [out]
     * (x0, y0, x1, y1, …), which must hold `subsets * points * 2` floats.
     */
    fun level(rng: Rng, subsets: Int, points: Int, out: FloatArray) {
        val a = rng.between(A).toDouble()
        val b = rng.between(B).toDouble()
        val c = rng.between(C).toDouble()
        val d = rng.between(D).toDouble()
        val e = rng.between(E).toDouble()
        val choice = rng.next()
        var xMin = 0.0
        var xMax = 0.0
        var yMin = 0.0
        var yMax = 0.0
        var o = 0
        for (s in 0 until subsets) {
            // Each subset starts somewhere else.
            var x = s / 100.0 * (0.5 - rng.next().toDouble())
            var y = s / 100.0 * (0.5 - rng.next().toDouble())
            repeat(points) {
                val r = sqrt(abs(b * x - c))
                val z = when {
                    choice < 0.5f -> d + r
                    choice < 0.75f -> d + sqrt(r)
                    else -> d + ln(2.0 + r)
                }
                val x1 = when {
                    x > 0.0 -> y - z
                    x == 0.0 -> y
                    else -> y + z
                }
                xMin = minOf(xMin, x)
                xMax = maxOf(xMax, x)
                yMin = minOf(yMin, y)
                yMax = maxOf(yMax, y)
                y = a - x
                x = x1 + e
                out[o++] = x.toFloat()
                out[o++] = y.toFloat()
            }
        }
        val scaleX = 2.0 * SCALE / maxOf(xMax - xMin, 1e-9)
        val scaleY = 2.0 * SCALE / maxOf(yMax - yMin, 1e-9)
        var i = 0
        while (i < o) {
            var x = (scaleX * (out[i] - xMin) - SCALE).toFloat()
            var y = (scaleY * (out[i + 1] - yMin) - SCALE).toFloat()
            // Points near the middle are moved outwards, leaving a tunnel to fly down.
            val dist = sqrt(x * x + y * y) / SCALE
            if (dist < TUNNEL_INNER && dist > 0f) {
                val scaling = dist / TUNNEL_INNER
                val outer = scaling / TUNNEL_OUTER
                x = x / scaling + x * outer
                y = y / scaling + y * outer
            }
            if (!x.isFinite() || !y.isFinite()) {
                x = SCALE * 4f
                y = SCALE * 4f
            }
            out[i] = x
            out[i + 1] = y
            i += 2
        }
    }
}

/** A small, fast generator, the same on every device (and as the desktop's) for the same seed. */
class Rng(seed: Long) {
    private var state = seed xor GOLDEN

    /** The next number in 0..1 (splitmix64). */
    fun next(): Float {
        state += GOLDEN
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xbf58476d1ce4e5b9
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94d049bb133111eb
        z = z xor (z ushr 31)
        return (z ushr 40).toFloat() / (1 shl 24).toFloat()
    }

    fun between(range: Pair<Float, Float>): Float = range.first + next() * (range.second - range.first)

    private companion object {
        const val GOLDEN = -0x61c8864680b583ebL // 0x9e3779b97f4a7c15
    }
}
