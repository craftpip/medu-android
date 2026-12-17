package pe.boniface.medu.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Moving playback while a device is on a MĒDU FM station: the station moves, never its song. */
class FmMoveTest {
    private val song = Track(id = "s1", title = "Honey", artist = "A", durationMs = 19_800_000)
    private val station = TunedStation("fm1", "Honey FM", "98.3")

    private fun device(id: String, current: Boolean = false, playing: DevicePlayback? = null, resume: DevicePlayback? = null, tune: TuneRequest? = null) =
        Device(id, "s-$id", id, "MEDU", online = true, controllable = true, current = current, lastSeen = null, playing = playing, resume = resume, volume = null, muted = false, tune = tune)

    private fun onAir(fm: TunedStation? = station, paused: Boolean = false) = DevicePlayback(song, paused, 3_600_000, 3, fm = fm)

    private val phone = device("phone", current = true)
    private val desk = device("desk", playing = onAir())
    private val laptop = device("laptop")

    @Test fun selectingAStationKeepsPlaybackOnTheDesktop() = runBlocking {
        val effects = ArrayList<String>()
        val result = tuneFmAtDestination("fm2", desk,
            tuneHere = { effects += "phone $it" },
            tuneThere = { d, id -> effects += "${d.id} $id"; Result.success(Unit) },
        )
        assertTrue(result.isSuccess)
        assertEquals(listOf("desk fm2"), effects)
    }

    @Test fun failedRemoteTuningNeverFallsBackToThePhone() = runBlocking {
        val effects = ArrayList<String>()
        val result = tuneFmAtDestination("fm2", desk,
            tuneHere = { effects += "phone $it" },
            tuneThere = { d, id -> effects += "${d.id} $id"; Result.failure(IllegalStateException("offline")) },
        )
        assertTrue(result.isFailure)
        assertEquals(listOf("desk fm2"), effects)
    }

    @Test fun selectingAStationLocallyStillTunesThisPhone() = runBlocking {
        for (destination in listOf(null, phone)) {
            val effects = ArrayList<String>()
            tuneFmAtDestination("fm2", destination,
                tuneHere = { effects += "phone $it" },
                tuneThere = { _, _ -> error("Must not send a remote command") },
            )
            assertEquals(listOf("phone fm2"), effects)
        }
    }

    @Test
    fun aStationOnAnotherDeviceComesHereAsATuneInWithThatDevicePaused() {
        assertEquals(FmMove.TuneHere("fm1", desk), planFmMove(desk, phone, null))
        // What it last played when it plays nothing ("Continue here"): tune in, nothing to pause.
        val idle = device("desk", resume = onAir())
        assertEquals(FmMove.TuneHere("fm1", null), planFmMove(idle, phone, null))
    }

    @Test
    fun thisPhonesStationGoesToAnotherDeviceAsATuneRequest() {
        val me = phone.copy(playing = onAir())
        assertEquals(FmMove.TuneThere("fm1", laptop, leaveHere = true, pause = null), planFmMove(me, laptop, station))
        // Another device's station to a third: it is asked to tune in, and the first paused.
        assertEquals(FmMove.TuneThere("fm1", laptop, leaveHere = false, pause = desk), planFmMove(desk, laptop, null))
    }

    @Test
    fun anOrdinarySongMovesAsBefore() {
        val playing = device("desk", playing = onAir(fm = null))
        assertNull(planFmMove(playing, phone, null))
        assertNull(planFmMove(playing, laptop, null))
        // This phone, not tuned in (whatever an old snapshot says it played): an ordinary move.
        assertNull(planFmMove(phone.copy(playing = onAir()), laptop, null))
        assertNull(planFmMove(null, laptop, null))
        // Nowhere to move it.
        assertNull(planFmMove(desk, desk, null))
    }

    /** Records every effect, in order. */
    private class Effects(val tuneWorks: Boolean = true, var liveHere: String? = "fm1") {
        val log = ArrayList<String>()
        val moves = FmMoves(
            tuneThere = { d, id -> log += "tune ${d.id} $id"; if (tuneWorks) Result.success(Unit) else Result.failure(ApiException("Server error (502)", 502)) },
            pause = { d -> log += "pause ${d.id}" },
            tuneHere = { id -> log += "tune here $id"; liveHere = id },
            leaveHere = { log += "leave here"; liveHere = null },
            follow = { d -> log += "follow ${d?.id ?: "this phone"}" },
            liveHere = { liveHere },
            message = { log += "say $it" },
        )
    }

    @Test
    fun movingThePhonesStationAsksTheOtherDeviceBeforeLettingGo() = runBlocking {
        val e = Effects()
        e.moves.run(FmMove.TuneThere("fm1", laptop, leaveHere = true, pause = null))
        assertEquals(listOf("tune laptop fm1", "leave here", "follow laptop", "say Playing on laptop"), e.log)
        // No song was sent anywhere: nothing but a tune command.
        assertTrue(e.log.none { it.startsWith("play") })
    }

    @Test
    fun aFailedMoveKeepsTheStationOnThePhoneNeverItsSong() = runBlocking {
        // The phone's log of 2026-12-07: the move failed (502), and the station's song then
        // played here as an ordinary song. Now the station plays on here, live.
        val e = Effects(tuneWorks = false)
        e.moves.run(FmMove.TuneThere("fm1", laptop, leaveHere = true, pause = null))
        assertEquals(listOf("tune laptop fm1", "say Couldn't move the radio to laptop"), e.log)
        assertEquals("fm1", e.liveHere)
        // Had the phone already let go of it, it is tuned in again, live.
        val gone = Effects(tuneWorks = false, liveHere = null)
        gone.moves.run(FmMove.TuneThere("fm1", laptop, leaveHere = true, pause = null))
        assertEquals(listOf("tune laptop fm1", "say Couldn't move the radio to laptop", "tune here fm1"), gone.log)
        // Another device's station that couldn't move: left as it is, still followed.
        val there = Effects(tuneWorks = false, liveHere = null)
        there.moves.run(FmMove.TuneThere("fm1", laptop, leaveHere = false, pause = desk))
        assertEquals(listOf("tune laptop fm1", "say Couldn't move the radio to laptop"), there.log)
    }

    @Test
    fun playHereOnAStationTunesInAndPausesTheOtherDevice() = runBlocking {
        val e = Effects(liveHere = null)
        e.moves.run(FmMove.TuneHere("fm1", desk))
        assertEquals(listOf("follow this phone", "pause desk", "tune here fm1"), e.log)
    }

    @Test
    fun aTuneRequestIsActedOnOnceAndStaleOrOtherDevicesOnesAreNot() {
        val r = TuneRequests()
        fun list(me: Device, vararg others: Device) = DeviceList(listOf(me) + others)
        val ask = TuneRequest("fm2", "req-1", at = 1_000.0)
        assertEquals("fm2", r.take(list(phone.copy(tune = ask)), nowSec = 1_002.0))
        // The same request in every snapshot for the next minute: once only.
        assertNull(r.take(list(phone.copy(tune = ask)), nowSec = 1_005.0))
        assertNull(r.take(list(phone.copy(tune = ask)), nowSec = 1_030.0))
        // A new request, even for the same station, is acted on.
        assertEquals("fm2", r.take(list(phone.copy(tune = ask.copy(request = "req-2", at = 1_040.0))), nowSec = 1_041.0))
        // Older than a minute: passed over (and not taken up later either).
        val old = TuneRequest("fm3", "req-3", at = 900.0)
        assertNull(r.take(list(phone.copy(tune = old)), nowSec = 1_000.0))
        assertNull(r.take(list(phone.copy(tune = old)), nowSec = 950.0))
        // Another device's request is not this phone's.
        assertNull(r.take(list(phone, laptop.copy(tune = TuneRequest("fm1", "req-4", 1_000.0))), nowSec = 1_000.0))
        assertNull(r.take(null, 1_000.0))
    }

    @Test
    fun aRequestThatVanishesWhileFreshWasCalledOff() {
        fun list(tune: TuneRequest?) = DeviceList(listOf(phone.copy(tune = tune)))
        val ask = TuneRequest("fm2", "req-1", at = 1_000.0)
        val r = TuneRequests()
        assertEquals(false, r.calledOff(list(null), 1_000.0))
        r.take(list(ask), 1_000.1)
        assertEquals(false, r.calledOff(list(ask), 1_000.2))
        assertEquals(false, r.calledOff(null, 1_000.2))
        assertEquals(true, r.calledOff(list(null), 1_000.4))
        assertEquals(false, r.calledOff(list(null), 1_000.5))
        // Another station instead is a new request, not a calling off.
        r.take(list(ask.copy(request = "req-2")), 1_001.0)
        assertEquals(false, r.calledOff(list(ask.copy(request = "req-3")), 1_001.5))
        // Forgotten by age: the station stays.
        r.take(list(ask.copy(request = "req-4")), 1_001.0)
        assertEquals(false, r.calledOff(list(null), 1_060.5))
    }

    @Test
    fun aPauseThatCameBeforeItsStationIsFoundInTheNextList() {
        fun list(tune: TuneRequest?) = DeviceList(listOf(phone.copy(tune = tune)))
        val ask = TuneRequest("fm2", "req-1", at = 1_000.0)
        val r = TuneRequests()
        assertNull(r.pausedSince(list(ask), 1_000.0))
        r.take(list(ask), 1_000.1)
        assertNull(r.pausedSince(list(ask), 1_000.2))
        assertEquals(true, r.pausedSince(list(ask.copy(paused = true)), 1_000.3))
        assertNull(r.pausedSince(list(ask.copy(paused = true)), 1_000.4))
        assertEquals(false, r.pausedSince(list(ask), 1_000.6))
        // Long after, the commands themselves say it.
        assertNull(r.pausedSince(list(ask.copy(paused = true)), 1_020.0))
    }

    @Test
    fun theTransferAnswerSaysWhenAStationMoved() {
        assertEquals(Moved("fm1"), movedOf("""{"from":"desk","to":"phone","item_id":"s1","station_id":"fm1","position_seconds":0.0}"""))
        assertEquals(Moved(), movedOf("""{"from":"desk","to":"phone","item_id":"s1","position_seconds":12.0}"""))
        assertEquals(Moved(), movedOf(""))
        assertEquals(Moved(), movedOf("""{"station_id":null}"""))
    }
}
