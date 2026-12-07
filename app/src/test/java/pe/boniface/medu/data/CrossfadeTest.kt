package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.sqrt

class CrossfadeTest {
    private fun assertLevels(out: Float, into: Float, actual: Pair<Float, Float>) {
        assertEquals("outgoing", out, actual.first, 1e-4f)
        assertEquals("incoming", into, actual.second, 1e-4f)
    }

    @Test
    fun songIntoSongFadesBothWaysWithoutADip() {
        val f = Fade(4.0)
        assertLevels(1f, 0f, crossLevels(0.0, f))
        assertLevels(sqrt(0.5f), sqrt(0.5f), crossLevels(2.0, f))
        // Equal power all the way: the two together are as loud as either alone.
        for (t in listOf(0.3, 1.1, 2.7, 3.9)) {
            val (o, i) = crossLevels(t, f)
            assertEquals(1f, o * o + i * i, 1e-4f)
        }
        // Over: only the incoming.
        assertLevels(0f, 1f, crossLevels(4.0, f))
        assertLevels(0f, 1f, crossLevels(9.0, f))
    }

    @Test
    fun aCutInIsAtFullLevelAtOnceOverTheFadingTail() {
        val f = Fade(4.0, cutIn = true)
        assertLevels(1f, 1f, crossLevels(0.0, f))
        assertLevels(sqrt(0.5f), 1f, crossLevels(2.0, f))
        assertLevels(0f, 1f, crossLevels(4.0, f))
    }

    @Test
    fun aSongUnderTheHostsIsHeldLowThenRisesOverTheLastSecond() {
        val f = Fade(5.0, under = 0.25f)
        // The talk stays at full level throughout; the song waits under it.
        assertLevels(1f, 0.25f, crossLevels(0.0, f))
        assertLevels(1f, 0.25f, crossLevels(4.0, f))
        // Half way up the last second (eased: the middle of the rise is the middle of the level).
        assertLevels(1f, 0.625f, crossLevels(4.5, f))
        assertEquals(1f, crossLevels(4.999, f).second, 1e-3f)
        assertLevels(0f, 1f, crossLevels(5.0, f))
        // A short overlap rises over all of it.
        val short = Fade(0.5, under = 0f)
        assertLevels(1f, 0f, crossLevels(0.0, short))
        assertLevels(1f, 0.5f, crossLevels(0.25, short))
        assertLevels(0f, 1f, crossLevels(0.5, short))
    }

    @Test
    fun noFadeIsAPlainChange() {
        assertLevels(0f, 1f, crossLevels(0.0, Fade(0.0)))
    }

    @Test
    fun aTrackCrossesOnlyAtItsNaturalEndWithSomethingAfterIt() {
        // 200 s with 6 s: from 194 s.
        assertEquals(194_000L, crossfadeAt(6, 200_000, hasNext = true, repeatOne = false))
        // Off, nothing after it, repeating one, length unknown.
        assertNull(crossfadeAt(0, 200_000, hasNext = true, repeatOne = false))
        assertNull(crossfadeAt(6, 200_000, hasNext = false, repeatOne = false))
        assertNull(crossfadeAt(6, 200_000, hasNext = true, repeatOne = true))
        assertNull(crossfadeAt(6, 0, hasNext = true, repeatOne = false))
        // Shorter than three crossfades: played whole.
        assertNull(crossfadeAt(6, 17_999, hasNext = true, repeatOne = false))
        assertEquals(12_000L, crossfadeAt(6, 18_000, hasNext = true, repeatOne = false))
        // Never longer than the setting allows.
        assertEquals(200_000L - CROSSFADE_MAX * 1000, crossfadeAt(40, 200_000, hasNext = true, repeatOne = false))
    }

    @Test
    fun aStationCrossesAtTheSlotsEndOverTheTailTheFileHas() {
        // On air 180 s, the next fading in over 5 s; the file has the tail.
        assertEquals(180_000L to Fade(5.0), stationCross(180.0, 186_000, Fade(5.0)))
        // Its length not known yet: as the server says.
        assertEquals(180_000L to Fade(5.0, cutIn = true), stationCross(180.0, 0, Fade(5.0, cutIn = true)))
        // Less tail in the file than the fade: what there is.
        assertEquals(180_000L to Fade(2.0, under = 0.3f), stationCross(180.0, 182_000, Fade(5.0, under = 0.3f)))
        // No tail, or no fade: a plain change.
        assertNull(stationCross(180.0, 180_100, Fade(5.0)))
        assertNull(stationCross(180.0, 186_000, null))
        assertNull(stationCross(180.0, 186_000, Fade(0.0)))
    }
}
