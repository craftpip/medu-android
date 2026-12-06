package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The same cases as the desktop app's tuner tests (src/tuner.rs), so both put stations in the same places. */
class DialTest {
    private fun apart(places: List<Int>): Int = places.sorted().zipWithNext { a, b -> b - a }.minOrNull() ?: Int.MAX_VALUE

    @Test
    fun aTypedFrequencyIsUsedWhenItIsOnTheBand() {
        assertEquals(983, wanted("98.3"))
        assertEquals(983, wanted(" 98,3 FM"))
        assertEquals(875, wanted("87.5"))
        assertEquals(1080, wanted("108"))
        assertNull(wanted("108.1"))
        assertNull(wanted("87.4"))
        assertNull(wanted("1035"))
        assertNull(wanted(""))
        assertNull(wanted("Rock FM"))
        assertNull(wanted("-98.3"))
        assertNull(wanted("98.3.1"))
    }

    @Test
    fun stationsKeepTheirFrequencyAndTheRestFindAFreePlace() {
        val places = place(listOf("a" to "88.1", "b" to "", "c" to "101.5", "d" to "101.7", "e" to "kiss", "f" to "250"))
        assertEquals(881, places[0])
        assertEquals(1015, places[2])
        // "d" is too close to "c" to tell apart: it moves just clear of it, upwards first.
        assertEquals(1015 + SPACING, places[3])
        assertTrue(places.all { it in BAND_LOW..BAND_HIGH })
        assertTrue(apart(places) >= SPACING)
    }

    @Test
    fun aStationLandsOnTheSameFrequencyEveryTime() {
        val stations = listOf("a" to "88.1", "b" to "", "c" to "101.5", "d" to "101.7", "e" to "", "f" to "101.5")
        val places = place(stations)
        assertEquals(places, place(stations))
        // Whatever order the server lists them in.
        assertEquals(places, place(stations.reversed()).reversed())
        // Of two on one frequency the lower id keeps it.
        assertEquals(1015 to 1015 - SPACING, places[2] to places[5])
        // From the id alone, the same on any device: these are the desktop app's values (FNV-1a).
        assertEquals(924, fromId("b"))
        assertEquals(961, fromId("e"))
        assertEquals(listOf(1041), place(listOf("0c2d" to "")))
        assertNotEquals(fromId("b"), fromId("e"))
    }

    @Test
    fun aStationAtTheEdgeOfTheBandMovesInwards() {
        assertEquals(listOf(1080, 1080 - SPACING, 875, 875 + SPACING), place(listOf("a" to "108.0", "b" to "108.0", "c" to "87.5", "d" to "87.6")))
    }

    @Test
    fun aCrowdedBandStillPlacesEveryStation() {
        val stations = (0 until 60).map { "station-$it" to "" }
        val places = place(stations)
        assertTrue(places.all { it in BAND_LOW..BAND_HIGH })
        assertTrue(apart(places) >= 1)
        assertTrue(apart(place(stations.take(20))) >= SPACING)
    }

    @Test
    fun signalIsFullOnTheStationAndGoneOutOfRange() {
        assertEquals(1f, signal(0f))
        assertEquals(1f, signal(FULL))
        assertEquals(1f, signal(-FULL))
        assertEquals(0f, signal(CAPTURE))
        assertEquals(0f, signal(1f))
        val steps = (0..30).map { signal(it / 100f) }
        assertTrue(steps.zipWithNext().all { (a, b) -> b <= a })
        assertTrue(signal(LOCK) > 0.5f && signal(LOCK) < 1f)
        // Two stations at the least spacing leave clear static between them.
        assertTrue(SPACING / 10f > 2 * CAPTURE + 0.1f)
    }

    @Test
    fun theStationComesUpThroughTheStatic() {
        assertEquals(1f to 0f, mix(1f))
        val (music, hiss) = mix(0f)
        assertTrue(abs(music) < 1e-6f && hiss == 1f)
        var last = mix(0f)
        for (i in 1..20) {
            val now = mix(i / 20f)
            assertTrue(now.first >= last.first && now.second <= last.second)
            // Equal power: together as loud all the way across.
            assertTrue(i == 20 || abs(now.first * now.first + now.second * now.second - 1f) < 1e-5f)
            last = now
        }
    }

    @Test
    fun theNearestStationAndAQuietPlaceToStart() {
        val places = listOf(88.1f, 101.5f, 102.3f)
        val (i, off) = nearest(places, 101.8f)!!
        assertEquals(1, i)
        assertEquals(0.3f, off, 1e-4f)
        assertNull(nearest(emptyList(), 98f))
        // The widest gap is 88.1 to 101.5.
        assertEquals(94.8f, home(places))
        assertEquals(97.8f, home(emptyList()))
        assertTrue(nearest(places, home(places))!!.second > CAPTURE)
    }

    @Test
    fun nextAndPreviousScanUpAndDownTheDialRoundTheEnds() {
        // In the page's order, not the dial's.
        val places = listOf("mid" to 98.3f, "low" to 88.1f, "high" to 104.9f)
        assertEquals("high", scanTo(places, "mid", up = true)?.first)
        assertEquals("low", scanTo(places, "mid", up = false)?.first)
        // Past the top, round to the bottom; below the bottom, round to the top.
        assertEquals("low" to 88.1f, scanTo(places, "high", up = true))
        assertEquals("high", scanTo(places, "low", up = false)?.first)
        assertNull(scanTo(listOf("only" to 90f), "only", up = true))
    }
}
