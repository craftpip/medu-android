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
    fun theQuickestReadingOfTheServerClockIsTheOneBelieved() {
        val samples = listOf(
            // Waited 300 ms on the way back: it reads 150 ms off.
            ClockSample(serverTime = 10_050, asked = 1_000, answered = 1_400),
            ClockSample(serverTime = 10_020, asked = 2_000, answered = 2_040),
            ClockSample(serverTime = 10_100, asked = 3_000, answered = 3_090),
        )
        assertEquals(10_020L - 2_020, bestOffset(samples))
        // Nothing read, or nothing usable (no time, or the phone's clock stepped back mid-way).
        assertNull(bestOffset(emptyList()))
        assertNull(bestOffset(listOf(ClockSample(0, 1_000, 1_010), ClockSample(5_000, 1_000, 990))))
    }

    @Test
    fun aSongALittleOffTheClockIsPutRight() {
        // 0.5 s behind, or ahead: back on the clock.
        assertEquals(60.5, driftFix(60.0, 60.5, 200.0)!!, 0.0)
        assertEquals(60.0, driftFix(60.5, 60.0, 200.0)!!, 0.0)
        // Near enough.
        assertNull(driftFix(60.0, 60.3, 200.0))
        // Not begun yet by the clock (a song playing early), or about to end: let be.
        assertNull(driftFix(1.0, -2.0, 200.0))
        assertNull(driftFix(198.0, 197.5, 200.0))
        assertNull(driftFix(196.0, 197.5, 200.0))
        assertNull(driftFix(197.5, 196.0, 200.0))
        assertEquals(196.0, driftFix(195.0, 196.0, 200.0)!!, 0.0)
    }

    private fun over(id: String, start: Long, seconds: Double, duck: Float = 0.25f) = Over(id, start, seconds, duck, id)

    @Test
    fun anOverItemIsGotReadyAheadAndPlayedOnce() {
        val list = listOf(over("b", 40_000, 10.0), over("a", 20_000, 10.0))
        // Too far off yet.
        assertNull(nextOver(list, 0, emptySet(), 15_000))
        // Within reach: the first.
        assertEquals("a", nextOver(list, 6_000, emptySet(), 15_000)?.id)
        // Begun: still due (heard from where it has got to).
        assertEquals("a", nextOver(list, 25_000, emptySet(), 15_000)?.id)
        // Played already: the next.
        assertEquals("b", nextOver(list, 25_000, setOf("a"), 15_000)?.id)
        // Over (or as good as): never.
        assertEquals("b", nextOver(list, 29_600, emptySet(), 15_000)?.id)
        assertNull(nextOver(list, 50_000, emptySet(), 15_000))
    }

    @Test
    fun anOverItemStartsFromWhereTheClockHasGotTo() {
        val o = over("a", 20_000, 10.0)
        assertEquals(0.0, overOffset(o, 15_000)!!, 0.0)
        assertEquals(0.0, overOffset(o, 20_000)!!, 0.0)
        assertEquals(3.5, overOffset(o, 23_500)!!, 0.0)
        assertNull(overOffset(o, 29_600))
        assertNull(overOffset(o, 31_000))
        assertEquals(30_000L, overEnd(o))
    }

    @Test
    fun theStationIsTurnedDownUnderAnOverItem() {
        val o = over("a", 20_000, 10.0, duck = 0.2f)
        assertEquals(1f, duckLevel(listOf(o), 19_000), 0f)
        // Down over the half second before it starts...
        assertEquals(1f, duckLevel(listOf(o), 19_500), 0f)
        assertEquals(0.6f, duckLevel(listOf(o), 19_750), 1e-6f)
        assertEquals(0.2f, duckLevel(listOf(o), 20_000), 1e-6f)
        // ...held...
        assertEquals(0.2f, duckLevel(listOf(o), 30_000), 1e-6f)
        // ...and back up over the second after it ends.
        assertEquals(0.6f, duckLevel(listOf(o), 30_500), 1e-6f)
        assertEquals(1f, duckLevel(listOf(o), 31_000), 0f)
        // Duck 1: no change; 0: silent under it. Nothing over it: as it was.
        assertEquals(1f, duckLevel(listOf(over("x", 20_000, 10.0, duck = 1f)), 25_000), 0f)
        assertEquals(0f, duckLevel(listOf(over("x", 20_000, 10.0, duck = 0f)), 25_000), 0f)
        assertEquals(1f, duckLevel(emptyList(), 25_000), 0f)
        // Two at once: the lower.
        assertEquals(0.2f, duckLevel(listOf(over("x", 20_000, 10.0, duck = 0.5f), o), 25_000), 1e-6f)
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
        // Nothing played over it, from a server that doesn't say.
        assertEquals(emptyList<Over>(), s.over)
    }

    @Test
    fun howEachItemComesInIsRead() {
        fun item(id: String, start: Long, extra: String = "") =
            """{"item": {"Id": "$id", "Name": "$id", "Type": "Audio"}, "start": $start, "seconds": 100.0$extra}"""
        val json = """
            {"id": "st1", "name": "Midnight", "now": ${item("a", 0)},
             "next": [${item("b", 100000, ", \"fade\": 4.5")}, ${item("c", 200000, ", \"fade\": 2, \"cut_in\": true")},
                      ${item("d", 300000, ", \"fade\": 6, \"under\": 0.2")}, ${item("e", 400000, ", \"fade\": 0, \"cut_in\": true")},
                      ${item("f", 500000, ", \"fade\": 3, \"under\": 1.5, \"cut_in\": true")}]}
        """
        val s = Net.json.decodeFromString<FmWire>(json).toStation { Track(id = it.id, title = it.name) }
        assertEquals(
            listOf(null, Fade(4.5), Fade(2.0, cutIn = true), Fade(6.0, under = 0.2f), null, Fade(3.0, under = 1f)),
            s.onAir.map { it.fade },
        )
    }

    @Test
    fun whatIsPlayedOverAStationIsRead() {
        val json = """
            {"id": "st1", "name": "Midnight",
             "now": {"item": {"Id": "i1", "Name": "One", "Type": "Audio"}, "start": 1000, "seconds": 200.0},
             "over": [{"id": "0123456789abcdef0123456789abcdef", "start": 9000, "seconds": 12.5, "duck": 0.3, "name": "Station ID"},
                      {"id": "", "start": 9000, "seconds": 5}, {"id": "ffffffffffffffffffffffffffffffff", "start": 9000, "seconds": 5, "duck": 2}],
             "server_time": 5000}
        """
        val s = Net.json.decodeFromString<FmWire>(json).toStation { Track(id = it.id, title = it.name) }
        assertEquals(listOf("0123456789abcdef0123456789abcdef", "ffffffffffffffffffffffffffffffff"), s.over.map { it.id })
        assertEquals(Over("0123456789abcdef0123456789abcdef", 9_000, 12.5, 0.3f, "Station ID"), s.over[0])
        // A duck out of range is kept in it.
        assertEquals(1f, s.over[1].duck, 0f)
    }

    @Test fun aSongOffTheClockIsPlayedATouchFasterOrSlowerUntilItIsBack() {
        assertEquals(1f + TRIM, trimSpeed(60.0, 60.5, 200.0, false), 0f)
        assertEquals(1f - TRIM, trimSpeed(60.5, 60.0, 200.0, false), 0f)
        assertEquals(1f, trimSpeed(60.0, 60.3, 200.0, false), 0f)
        // Once begun it goes on until it is there.
        assertEquals(1f + TRIM, trimSpeed(60.0, 60.3, 200.0, true), 0f)
        assertEquals(1f, trimSpeed(60.0, 60.04, 200.0, true), 0f)
        // Not near the end, nor before the clock says it has begun.
        assertEquals(1f, trimSpeed(198.0, 199.0, 200.0, false), 0f)
        assertEquals(1f, trimSpeed(0.0, -1.0, 200.0, false), 0f)
    }
}
