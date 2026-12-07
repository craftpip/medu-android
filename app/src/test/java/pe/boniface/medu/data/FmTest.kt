package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class FmTest {
    private fun song(id: String, start: Long, seconds: Double) = OnAir(Track(id = id, title = id), start, seconds)
    private fun cut(id: String, start: Long, seconds: Double, length: Double) =
        OnAir(Track(id = id, title = id, durationMs = (length * 1000).toLong()), start, seconds)
    private fun station(id: String, name: String, frequency: String = "") = FmStation(id, name, frequency)

    @Test
    fun tuningInStartsPartWayThroughTheSongOnAir() {
        val onAir = listOf(song("a", 10_000, 200.0), song("b", 210_000, 180.0))
        assertEquals(0 to 60.0, tunePlan(onAir, 70_000))
        // Its last seconds: the next song instead, from its start, so it is heard whole.
        assertEquals(1 to 0.0, tunePlan(onAir, 205_000))
        assertEquals(1 to 0.0, tunePlan(onAir, 209_500))
        // The last song known plays out what it has left.
        assertEquals(1 to 175.0, tunePlan(onAir, 385_000))
        assertNull(tunePlan(onAir, 400_000))
        // A song still to come (one this listener can't play came first) starts from its beginning.
        assertEquals(0 to 0.0, tunePlan(onAir, 5_000))
    }

    @Test
    fun tuningInToAStudioChangePlaysTheNewItemFromItsStart() {
        // The song on air was cut short to end 4 s from the change (the server's notice), and an
        // ad put after it: the tune request arrives a second later.
        val onAir = listOf(cut("song", 0, 64.0, 240.0), song("ad", 64_000, 20.0), song("next", 84_000, 200.0))
        assertEquals(1 to 0.0, tunePlan(onAir, 61_000))
        // Arriving late, once the ad has begun: still from its start.
        assertEquals(1 to 0.0, tunePlan(onAir, 66_500))
        // Well into it: where the clock says.
        assertEquals(1 to 10.0, tunePlan(onAir, 74_000))
    }

    @Test
    fun aShortItemJustBegunIsNotPassedOver() {
        // A 6 s jingle one second in: from its start, though it has less than LEAD left.
        val onAir = listOf(song("jingle", 0, 6.0), song("song", 6_000, 200.0))
        assertEquals(0 to 0.0, tunePlan(onAir, 1_000))
        // Nearly over: the song instead.
        assertEquals(1 to 0.0, tunePlan(onAir, 5_000))
    }

    @Test
    fun aSpokenItemThatComesOnLateIsHeardFromItsStart() {
        // An ad 3.5 s late (the old 3 s tolerance cut its first words).
        assertEquals(3.5, lagAtStart(3.5, 20.0))
        assertEquals(LATE_OK, lagAtStart(LATE_OK, 45.0))
        // Far too late: it keeps to the clock.
        assertNull(lagAtStart(LATE_OK + 1.0, 20.0))
        // A song makes up a lag of more than DRIFT by starting that far in.
        assertEquals(2.0, lagAtStart(2.0, 200.0))
        assertNull(lagAtStart(3.5, 200.0))
        // Early (the previous song was shorter than listed): never back to replay the opening.
        assertEquals(-5.0, lagAtStart(-5.0, 200.0))
        assertNull(lagAtStart(-LATE_OK - 1.0, 20.0))
    }

    @Test
    fun aSongIsCutShortOnlyWhenItsTimeOnAirIsWellShortOfIt() {
        assertTrue(cutShort(64.0, 240.0))
        // A song's listed length and its file differ by a moment: not cut.
        assertFalse(cutShort(239.0, 240.0))
        // Length unknown: never cut.
        assertFalse(cutShort(20.0, 0.0))
    }

    @Test
    fun aPlanReadAgainSaysWhetherWhatPlaysHereIsStillOnAir() {
        val onAir = listOf(song("a", 10_000, 200.0), song("b", 210_000, 180.0))
        // Still on air: where it is in the plan.
        assertEquals(0, planIndex(onAir, 70_000, "a", 10_000))
        assertEquals(1, planIndex(onAir, 220_000, "b", 210_000))
        // Just over (heard a little late, it is let finish), then no longer on air.
        assertEquals(0, planIndex(onAir, 215_000, "a", 10_000))
        assertNull(planIndex(onAir, 220_000, "a", 10_000))
        // The studio took it off, or moved it: not what this phone holds.
        assertNull(planIndex(onAir, 70_000, "x", 10_000))
        assertNull(planIndex(onAir, 70_000, "a", 12_000))
        // Cut short in the studio and over.
        val skipped = listOf(cut("a", 10_000, 64.0, 200.0), song("ad", 74_000, 20.0))
        assertEquals(0, planIndex(skipped, 70_000, "a", 10_000))
        assertNull(planIndex(skipped, 83_000, "a", 10_000))
    }

    @Test
    fun hoursIntoALongSong() {
        val mix = listOf(song("mix", 0, 6 * 3600.0))
        assertEquals(0 to 4.5 * 3600, tunePlan(mix, (4.5 * 3600 * 1000).toLong()))
    }

    @Test
    fun theServerClockIsReadHalfWayThroughTheRoundTrip() {
        // Asked at 1000, answered at 1400 (this phone's clock); the server said 5200.
        assertEquals(4000L, clockOffset(5_200, 1_000, 1_400))
        assertEquals(-300L, clockOffset(900, 1_000, 1_400))
    }

    @Test
    fun theDialShowsTheFrequencyWhenThereIsOne() {
        assertEquals("Midnight", fmLabel(station("1", "Midnight")))
        assertEquals("98.3 Midnight", fmLabel(station("1", "Midnight", "98.3")))
    }

    @Test
    fun stationsGoUpTheDialThenByName() {
        val list = listOf(
            station("a", "Zed"), station("b", "Morning", "101.5"), station("c", "alpha"), station("d", "Night", "88.1"),
            station("e", "Odd", "Rock"), station("f", "Late", "98.3"), station("g", "Inf", "Infinity"),
        )
        assertEquals(listOf("d", "f", "b", "c", "g", "e", "a"), byDial(list).map { it.id })
    }

    @Test
    fun aStationThatLoopsOneSongListsItOnce() {
        val loop = List(5) { Track(id = "s", title = "Song") }
        assertEquals(emptyList<Track>(), upcomingOnce(loop, "s"))
        val mixed = listOf("a", "b", "a", "c", "b").map { Track(id = it, title = it) }
        assertEquals(listOf("b", "c"), upcomingOnce(mixed, "a").map { it.id })
    }

    @Test
    fun theServersAnswerIsRead() {
        val json = """
            {"id": "st1", "name": "Midnight", "frequency": "98.3", "description": "Late", "source": "vibe", "songs": 3, "seconds": 600,
             "now": {"item": {"Id": "i1", "Name": "One", "Type": "Audio", "RunTimeTicks": 2000000000}, "start": 1000, "seconds": 200.0},
             "next": [{"item": {"Id": "i2", "Name": "Two", "Type": "Audio"}, "start": 201000, "seconds": 180.5}],
             "server_time": 5000}
        """
        val s = Net.json.decodeFromString<FmWire>(json).toStation { Track(id = it.id, title = it.name) }
        assertEquals("st1", s.id)
        assertEquals("98.3", s.frequency)
        assertEquals(listOf("i1", "i2"), s.onAir.map { it.track.id })
        assertEquals(201_000L, s.onAir[1].start)
        assertEquals(180.5, s.onAir[1].seconds, 0.0)
        assertEquals(5_000L, s.serverTime)
    }
}
