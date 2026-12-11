package pe.boniface.medu.orbits

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The desktop's tests for its Orbits port (src/orbits), here for the Kotlin one. */
class OrbitsTest {
    private fun sine(hz: Float, rate: Int, amp: Float) = FloatArray(Spectrum.N) { i -> amp * sin(2 * PI * hz * i / rate).toFloat() }

    private fun music(t: Int) = FloatArray(Spectrum.N) { i ->
        val x = (t * 1600 + i) / 48_000f
        val kick = if ((x * 2f) % 1f < 0.1f) 0.8f else 0f
        (0.3f * sin(2 * PI * 110 * x).toFloat() * (1f + kick) + 0.1f * sin(2 * PI * 2500 * x).toFloat())
    }

    private fun input(playing: Boolean, samples: FloatArray?) =
        SceneInput(playing, samples, 48_000, Rgb(0.9f, 0.4f, 0.1f), Rgb(0.2f, 0.3f, 0.6f), Rgb(0.05f, 0.05f, 0.1f))

    // ------------------------------------------------------------ generator

    @Test fun theSameSeedMakesTheSameLevel() {
        fun make(seed: Long) = FloatArray(4 * 500 * 2).also { Gen.level(Rng(seed), 4, 500, it) }
        assertArrayEquals(make(7), make(7), 0f)
        assertFalse(make(7).contentEquals(make(8)))
    }

    @Test fun theGeneratorMatchesTheDesktops() {
        // splitmix64 from the same seed gives the same numbers as the desktop's Rng.
        val r = Rng(1)
        val first = FloatArray(3) { r.next() }
        // Worked out with the desktop's formula (seed ^ golden, + golden, mix, top 24 bits).
        fun reference(seed: Long, n: Int): FloatArray {
            var s = java.math.BigInteger.valueOf(seed).xor(java.math.BigInteger("9e3779b97f4a7c15", 16))
            val mask = java.math.BigInteger.ONE.shiftLeft(64).subtract(java.math.BigInteger.ONE)
            return FloatArray(n) {
                s = s.add(java.math.BigInteger("9e3779b97f4a7c15", 16)).and(mask)
                var z = s
                z = z.xor(z.shiftRight(30)).multiply(java.math.BigInteger("bf58476d1ce4e5b9", 16)).and(mask)
                z = z.xor(z.shiftRight(27)).multiply(java.math.BigInteger("94d049bb133111eb", 16)).and(mask)
                z = z.xor(z.shiftRight(31))
                z.shiftRight(40).toLong().toFloat() / (1 shl 24)
            }
        }
        assertArrayEquals(reference(1, 3), first, 0f)
    }

    @Test fun levelsFillTheirSquareAndKeepTheMiddleOpen() {
        for (seed in 0L until 40L) {
            val pts = FloatArray(12 * 400 * 2)
            Gen.level(Rng(seed), 12, 400, pts)
            val n = pts.size / 2
            assertTrue(pts.all { it.isFinite() })
            var inside = 0
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            for (i in 0 until n) {
                val x = pts[2 * i]
                val y = pts[2 * i + 1]
                if (abs(x) <= Gen.SCALE * 1.001f && abs(y) <= Gen.SCALE * 1.001f) inside++
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                assertTrue(sqrt(x * x + y * y) >= Gen.SCALE * Gen.TUNNEL_INNER * 0.999f || (x == 0f && y == 0f))
            }
            assertTrue("seed $seed: $inside of $n inside", inside > n * 9 / 10)
            assertTrue("seed $seed: spans only ${maxX - minX}", maxX - minX > Gen.SCALE)
        }
    }

    @Test fun theGeneratorIsEvenEnough() {
        val r = Rng(1)
        val n = 10_000
        var sum = 0f
        repeat(n) { sum += r.next() }
        assertEquals(0.5f, sum / n, 0.02f)
        repeat(n) { val v = r.next(); assertTrue(v >= 0f && v < 1f) }
    }

    // ------------------------------------------------------------ spectrum

    @Test fun bandsAreInOrderAndEachReadsAtLeastOneBin() {
        for (rate in listOf(44_100, 48_000, 96_000)) {
            val bins = Spectrum.bandBins(rate, Spectrum.N, Spectrum.BANDS)
            assertEquals(Spectrum.BANDS, bins.size)
            bins.forEachIndexed { i, (lo, hi) ->
                assertTrue("band $i at $rate: $lo..$hi", lo >= 1 && hi > lo && hi <= Spectrum.N / 2)
                if (i > 0) assertTrue(lo >= bins[i - 1][0])
            }
            val topHz = bins.last()[1].toFloat() * rate / Spectrum.N
            assertEquals(Spectrum.HIGH_HZ, topHz, 100f)
        }
    }

    @Test fun aToneLightsTheBandItIsIn() {
        for (hz in listOf(60f, 440f, 1000f, 5000f, 12_000f)) {
            val s = Spectrum(48_000)
            s.update(sine(hz, 48_000, 0.5f), 48_000, 1f)
            val loudest = (0 until Spectrum.BANDS).maxBy { s.raw[it] }
            val bin = (hz / (48_000f / Spectrum.N)).roundToInt()
            val (lo, hi) = s.bins[loudest].let { it[0] to it[1] }
            assertTrue("$hz Hz (bin $bin): loudest band $loudest reads $lo..$hi", lo <= bin + 1 && bin < hi + 1)
            val far = if (loudest > Spectrum.BANDS / 2) 0 else Spectrum.BANDS - 1
            assertTrue(s.raw[far] < 0.2f)
            assertFalse(s.silent)
        }
    }

    @Test fun silenceReadsSilentAndBandsEaseRatherThanJump() {
        val s = Spectrum(44_100)
        s.update(FloatArray(Spectrum.N), 44_100, 1f / 30f)
        assertTrue(s.silent)
        assertEquals(0f, s.intensity, 0f)
        s.update(sine(1000f, 44_100, 0.8f), 44_100, 1f / 60f)
        val first = s.data.max()
        s.update(sine(1000f, 44_100, 0.8f), 44_100, 1f / 60f)
        val second = s.data.max()
        assertTrue("$first then $second", first > 0f && second > first)
        assertTrue("jumped straight to $first", first < 0.5f)
    }

    // ------------------------------------------------------------ scene

    @Test fun hslRoundTrips() {
        for (c in listOf(Rgb(0.9f, 0.4f, 0.1f), Rgb(0.2f, 0.3f, 0.6f), Rgb(0.5f, 0.5f, 0.5f), Rgb(0.1f, 0.8f, 0.3f))) {
            val (h, s, l) = Scene.hsl(c)
            val back = Scene.hslToRgb(h, s, l)
            assertEquals(c.r, back.r, 1e-4f); assertEquals(c.g, back.g, 1e-4f); assertEquals(c.b, back.b, 1e-4f)
        }
    }

    @Test fun theSameSeedMovesTheSameWay() {
        fun run(seed: Long): List<Float> {
            val s = Scene.with(seed)
            repeat(10) { s.step(1f / 30f, input(false, null)) }
            return s.children.flatMap { listOf(it.z, it.hue, it.light, it.points[0]) }
        }
        assertEquals(run(3), run(3))
        assertTrue(run(3) != run(4))
    }

    @Test fun brightnessNeverFlashes() {
        // Seizure safety: however the music jumps, no subset's lightness moves faster than the limit.
        val s = Scene.with(1)
        val loud = music(0)
        val silent = FloatArray(Spectrum.N)
        val dt = 1f / 60f
        for (t in 0 until 600) {
            val before = s.children.map { Triple(it.light, it.sat, it.hue) }
            s.step(dt, input(true, if ((t / 3) % 2 == 0) loud else silent))
            s.children.forEachIndexed { i, c ->
                assertTrue(abs(c.light - before[i].first) <= Scene.MAX_LIGHT_RATE * dt + 1e-5f)
                assertTrue(abs(c.sat - before[i].second) <= Scene.MAX_SAT_RATE * dt + 1e-5f)
                assertTrue(abs(Scene.hueDiff(before[i].third, c.hue)) <= Scene.MAX_HUE_RATE * dt + 1e-5f)
                assertTrue(c.light <= Scene.MAX_LIGHT + 1e-5f)
            }
        }
    }

    @Test fun noSettingLoosensTheFlashLimits() {
        val s = Scene.with(6, SceneSettings(reaction = 4f, brightness = 2f, speed = 3f))
        val loud = FloatArray(Spectrum.N) { i -> 0.9f * sin(i * 0.05f) }
        val silent = FloatArray(Spectrum.N)
        val dt = 1f / 120f
        for (t in 0 until 1200) {
            val before = s.children.map { it.light }
            s.step(dt, input(true, if ((t / 2) % 2 == 0) loud else silent))
            s.children.forEachIndexed { i, c ->
                assertTrue(abs(c.light - before[i]) <= Scene.MAX_LIGHT_RATE * dt + 1e-5f)
                assertTrue(c.light <= Scene.MAX_LIGHT + 1e-5f)
            }
        }
    }

    @Test fun pausedItDriftsSlowlyAtTheRestingBrightness() {
        val s = Scene.with(2)
        val loud = music(0)
        repeat(120) { s.step(1f / 30f, input(true, loud)) }
        val playing = s.speed
        repeat(300) { s.step(1f / 30f, input(false, null)) }
        assertTrue(s.speed < playing)
        assertEquals("still moves, gently", Scene.ZOOM / 1.5f, s.speed, 0.01f)
        assertTrue(s.children.all { abs(it.light - Scene.DEF_BRI) < 0.01f && abs(it.sat - Scene.DEF_SAT) < 0.01f })
    }

    @Test fun levelsComeRoundAgainWithNewShapes() {
        val s = Scene.with(5)
        val first = s.children[0].points.copyOf()
        repeat(60 * 120) { s.step(1f / 30f, input(false, null)) }
        assertFalse(s.children[0].points.contentEquals(first))
        assertTrue(s.children[0].shape > 0)
        assertTrue(s.children.all { it.z <= Scene.CAM_Z && it.z > Scene.CAM_Z - Scene.LEVELS * Scene.LEVEL_DEPTH - 1f })
    }

    @Test fun onlyAChangeOfDetailMakesNewOrbits() {
        var s = Scene.with(4)
        val before = s.children[3].points.copyOf()
        s = s.setSettings(SceneSettings(speed = 2f, rotation = 0f, glow = false, colors = OrbitColors.Rainbow))
        assertArrayEquals(before, s.children[3].points, 0f)
        s = s.setSettings(s.settings.copy(points = 512))
        assertTrue(s.children.all { it.points.size == 512 * 2 })
        assertEquals(2f, s.settings.speed)
        s.step(1f / 60f, input(false, null))
    }

    @Test fun oneColourGivesEverySubsetItsHue() {
        val one = Rgb(0.2f, 0.4f, 0.95f)
        val s = Scene.with(2, SceneSettings(colors = OrbitColors.One(one)))
        repeat(600) { s.step(1f / 30f, input(false, null)) }
        val want = Scene.hsl(one).first
        assertTrue(s.children.all { abs(Scene.hueDiff(it.hue, want)) < 0.01f })
    }

    @Test fun nearSubsetsAreDrawnAndThoseBehindTheViewerAreNot() {
        val s = Scene.with(1)
        repeat(30) { s.step(1f / 30f, input(false, null)) }
        val shown = s.children.mapNotNull { s.drawParams(it, 800) }
        assertTrue(shown.isNotEmpty())
        assertTrue(shown.all { it.radius > 0f && it.radius <= maxOf(800 * 0.012f, 2f) && it.r <= 1f && it.k > 0f })
        val behind = Child(0, 0, Scene.CAM_Z + 10f, FloatArray(2))
        assertEquals(null, s.drawParams(behind, 800))
    }

    // ------------------------------------------------------------ settings

    @Test fun theSavedDefaultsAreTheUsualLook() {
        assertEquals(SceneSettings(), Orbits.sceneSettings(OrbitsPrefs(), Rgb(1f, 0f, 0f)))
        assertEquals(16_666_667L, Orbits.frameNanos(OrbitsPrefs().frameRate))
        val wild = OrbitsPrefs(colors = 9, reaction = 50f, brightness = -1f, speed = 0f, rotation = -3f, detail = 7, frameRate = 5)
        val s = Orbits.sceneSettings(wild, null)
        assertEquals(OrbitColors.Cover, s.colors)
        assertEquals(2f, s.reaction); assertEquals(0.5f, s.brightness); assertEquals(0.25f, s.speed); assertEquals(0f, s.rotation)
        assertEquals(2048, s.points)
        assertEquals(33_333_333L, Orbits.frameNanos(0))
        assertEquals(8_333_333L, Orbits.frameNanos(2))
        assertEquals(0L, Orbits.frameNanos(3))
        assertEquals(OrbitColors.One(Rgb(0f, 0f, 1f)), Orbits.sceneSettings(OrbitsPrefs(colors = 2), Rgb(0f, 0f, 1f)).colors)
    }

    @Test fun largeViewsAreDrawnSmallerAndKeepTheirShape() {
        assertEquals(400 to 400, Orbits.renderSize(400, 400))
        val (w, h) = Orbits.renderSize(1080, 2400)
        assertTrue("${w}x$h", w * h <= Orbits.MAX_PIXELS && w * h > Orbits.MAX_PIXELS * 9 / 10)
        assertEquals(1080f / 2400f, w.toFloat() / h, 0.01f)
        assertEquals(2 to 2, Orbits.renderSize(0, 0))
    }
}
