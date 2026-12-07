package pe.boniface.medu.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The static's level, shape and ramps, as the desktop app's (src/audio/noise.rs). */
class StaticTest {
    private fun run(s: StaticNoise, target: Float, frames: Int): FloatArray = FloatArray(frames * 2).also { s.fill(it, frames, target) }

    private fun rms(x: FloatArray): Float = sqrt(x.sumOf { it.toDouble() * it } / x.size).toFloat()

    @Test
    fun staticIsAsLoudAsPromisedAtAnySampleRate() {
        for (rate in listOf(44_100, 48_000, 96_000)) {
            val s = StaticNoise(rate)
            run(s, 1f, rate / 10)
            val db = 20 * log10(rms(run(s, 1f, rate * 2)) / STATIC_RMS)
            assertTrue("$rate Hz: $db dB off the promised level", abs(db) < 0.5f)
            // Half level is half the amplitude.
            val h = StaticNoise(rate)
            run(h, 0.5f, rate / 10)
            val half = rms(run(h, 0.5f, rate * 2))
            assertTrue("$rate Hz: half level gave $half", abs(half / STATIC_RMS - 0.5f) < 0.03f)
        }
    }

    @Test
    fun staticIsAsLoudWhereverTheNeedleIs() {
        // Duller and sharper places along the band pass different shares of the noise: the
        // static is still at its one loudness everywhere (it came out 4 dB quiet at some).
        val rate = 48_000
        for (i in 0..20) {
            val place = i / 20f
            val s = StaticNoise(rate)
            s.tune(place, 0f)
            // The hiss settles on the new place's sound first.
            run(s, 1f, rate)
            val db = 20 * log10(rms(run(s, 1f, rate)) / STATIC_RMS)
            assertTrue("place $place: $db dB off the promised level", abs(db) < 1f)
        }
    }

    @Test
    fun staticHasNoDcAndStaysFarInsideFullScale() {
        val x = run(StaticNoise(48_000), 1f, 48_000 * 4)
        val mean = x.sumOf { it.toDouble() } / x.size
        assertTrue("DC offset $mean", abs(mean) < 1e-4)
        val peak = x.maxOf { abs(it) }
        assertTrue("peak $peak", peak < 0.8f)
        // It does crackle: something stands well clear of the hiss.
        assertTrue("peak $peak", peak > 5 * STATIC_RMS)
        // Left and right are different noise, so it sounds wide rather than in the head.
        var same = 0.0
        for (i in x.indices step 2) same += x[i].toDouble() * x[i + 1]
        assertTrue(abs(same / (x.size / 2)) < 0.3 * STATIC_RMS * STATIC_RMS)
    }

    @Test
    fun theLevelRampsSoNothingClicks() {
        val rate = 48_000
        val step = 1f / (RAMP_SECS * rate)
        val r = Ramp(0f, rate)
        var last = 0f
        var n = 0
        while (r.now < 1f) {
            val v = r.next(1f)
            assertTrue(v - last <= step * 1.001f)
            last = v
            n++
        }
        assertEquals((RAMP_SECS * rate).roundToInt(), n)
        assertEquals(1f - step, r.next(0.25f))

        // The static comes in under that ramp: no sample jumps further from the one before than
        // steady static does, and the first ones are next to nothing.
        val steady = StaticNoise(rate).let { t ->
            run(t, 1f, rate / 10)
            val x = run(t, 1f, rate)
            (2 until x.size step 2).maxOf { abs(x[it] - x[it - 2]) }
        }
        val s = StaticNoise(rate)
        assertTrue(s.silent(0f))
        val frames = (RAMP_SECS * rate).toInt() + 2
        val up = run(s, 1f, frames)
        assertTrue("a burst as the static starts", (0 until 2 * 24).all { abs(up[it]) < 0.002f })
        var prev = 0f
        for (i in up.indices step 2) {
            assertTrue("a step of ${abs(up[i] - prev)} as the static comes in", abs(up[i] - prev) <= steady)
            prev = up[i]
        }
        assertEquals(1f, s.levelNow)
        // And out again: silent, and free, a ramp later.
        val down = run(s, 0f, frames)
        for (i in down.indices step 2) {
            assertTrue(abs(down[i] - prev) <= steady)
            prev = down[i]
        }
        assertEquals(0f, down[down.size - 2], 0f)
        assertEquals(0f, down[down.size - 1], 0f)
        assertTrue(s.silent(0f))
        assertTrue(!s.silent(0.1f))
    }
}
