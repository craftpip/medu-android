package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FmTest {
    private fun song(id: String, start: Long, seconds: Double) = OnAir(Track(id = id, title = id), start, seconds)
    private fun station(id: String, name: String, frequency: String = "") = FmStation(id, name, frequency)

    @Test
    fun tuningInStartsPartWayThroughTheSongOnAir() {
        val onAir = listOf(song("a", 10_000, 200.0), song("b", 210_000, 180.0))
        assertEquals(0 to 60.0, tunePlan(onAir, 70_000))
        // Its last second: the next song instead, from its start.
        assertEquals(1 to 0.0, tunePlan(onAir, 209_500))
        assertNull(tunePlan(onAir, 400_000))
        // A song still to come (one this listener can't play came first) starts from its beginning.
        assertEquals(0 to 0.0, tunePlan(onAir, 5_000))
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
