package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** As the desktop app's places (src/places.rs). */
class PlacesTest {
    private val hour = 3_600_000L

    @Test
    fun longTracksKeepTheirPlaceAndShortOnesDoNot() {
        var places = notePlace(emptyList(), "song", 100_000, 240_000)
        assertTrue(places.isEmpty())
        places = notePlace(places, "mix", 1_500_000, hour)
        assertEquals(1_500_000L, findPlace(places, "mix", hour))
        assertNull(findPlace(places, "other", hour))
        // Exactly twenty minutes is not "more than twenty minutes".
        places = notePlace(places, "edge", 600_000, LONG_TRACK_MS)
        assertNull(findPlace(places, "edge", LONG_TRACK_MS))
    }

    @Test
    fun theNewestPlaceWinsAndAFinishedOrRestartedTrackStartsOver() {
        var places = notePlace(emptyList(), "mix", 1_500_000, hour)
        places = notePlace(places, "mix", 2_000_000, hour)
        assertEquals(1, places.size)
        assertEquals(2_000_000L, findPlace(places, "mix", hour))
        places = notePlace(places, "mix", hour - 10_000, hour)
        assertNull(findPlace(places, "mix", hour))
        places = notePlace(places, "mix", 2_000_000, hour)
        places = notePlace(places, "mix", 5_000, hour)
        assertNull(findPlace(places, "mix", hour))
    }

    @Test
    fun onlyTheMostRecentPlacesAreKept() {
        var places = emptyList<Place>()
        for (i in 0 until PLACES_KEPT + 5) places = notePlace(places, "t$i", 100_000, hour)
        assertEquals(PLACES_KEPT, places.size)
        assertNull(findPlace(places, "t0", hour))
        assertNotNull(findPlace(places, "t5", hour))
    }
}
