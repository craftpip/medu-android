package pe.boniface.medu.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.DeviceQueue
import pe.boniface.medu.data.LastState
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.commandBody
import pe.boniface.medu.data.parseDeviceList

/**
 * G1 (the bar never steps back on the server's jitter), G2/G3 (the account's last state while
 * nothing is active) and G7 (queue indexes for queue_jump), docs/USER-REQUESTS.md section C+.
 */
class AccountStateTest {
    private val song = Track(id = "t1", title = "Kiss Kiss", artist = "Chris Brown", durationMs = 250_000)
    private val other = Track(id = "t2", title = "Kesariya", artist = "Arijit Singh", durationMs = 200_000)

    private fun dev(
        id: String, playing: DevicePlayback? = null, resume: DevicePlayback? = null, online: Boolean = true,
        current: Boolean = false, lastSeen: Double = 0.0,
    ) = Device(
        id = id, sessionId = if (online) "s-$id" else null, name = id, client = "MEDU", online = online,
        controllable = true, current = current, lastSeen = lastSeen, playing = playing, resume = resume, volume = 50, muted = false,
    )

    private fun play(t: Track = song, pos: Long, paused: Boolean = false, updated: Double? = null) =
        DevicePlayback(t, paused = paused, positionMs = pos, queueLength = 5, updated = updated)

    private val same: (Track) -> Track = { it }

    // ------------------------------------------------------------ G1: the position clock

    /**
     * The server's estimates seen live for "Test Desk" after the one-position-clock deploy
     * (2026-11-19 22:48): over 75 s they agree with the wall clock to within 76 ms.
     */
    @Test
    fun theServersPositionsNeverMoveTheBarBack() = followPushes(
        listOf(
            5_000_100L to 54_517L, 5_008_660L to 63_084L, 5_017_290L to 71_692L, 5_025_850L to 80_237L, 5_034_420L to 88_775L,
            5_042_940L to 97_352L, 5_051_470L to 105_847L, 5_060_140L to 114_516L, 5_068_620L to 122_991L, 5_077_230L to 131_634L,
        ),
    )

    /** Reports up to [DRIFT_TOLERANCE_MS] behind the bar (a slow network, report rounding) don't move it back. */
    @Test
    fun smallDisagreementsWithinTheToleranceKeepTheBar() {
        val t = DRIFT_TOLERANCE_MS - 500
        followPushes(listOf(0L to 60_000L, 4_000L to 64_000L - t, 8_000L to 68_000L, 12_000L to 72_000L - t, 16_000L to 76_000L))
    }

    /** Feed [pushes] (received at elapsed ms, reported position ms) and sample the bar every 500 ms: it never goes back. */
    private fun followPushes(pushes: List<Pair<Long, Long>>) {
        var view: RemoteState? = null
        var shown = Long.MIN_VALUE
        var at = pushes.first().first
        for ((received, pos) in pushes) {
            while (at < received) {
                val p = view?.position(at) ?: Long.MIN_VALUE
                assertTrue("bar stepped back at $at: $p < $shown", p >= shown)
                shown = p
                at += 500
            }
            val d = dev("pc", playing = play(pos = pos))
            view = remoteView(d, received, view, null, same, received)
            val p = view.position(received)
            assertTrue("push at $received moved the bar back: $p < $shown", p >= shown)
            shown = p
        }
        // It runs on this phone's clock from the first push.
        val (t0, p0) = pushes.first()
        val (t1, _) = pushes.last()
        assertTrue(kotlin.math.abs(view!!.position(t1) - (p0 + t1 - t0)) <= DRIFT_TOLERANCE_MS)
    }

    @Test
    fun aRealSeekOnTheDeviceStillMovesTheBar() {
        val first = remoteView(dev("pc", playing = play(pos = 60_000)), 0, null, null, same, 0)
        // 10 s later the device reports 20 s: someone sought back there.
        val back = remoteView(dev("pc", playing = play(pos = 20_000)), 10_000, first, null, same, 10_000)
        assertEquals(20_000L, back.position(10_000))
        // And forward by more than the tolerance.
        val ahead = remoteView(dev("pc", playing = play(pos = 120_000)), 12_000, back, null, same, 12_000)
        assertEquals(120_000L, ahead.position(12_000))
    }

    @Test
    fun aNewTrackOrAPauseTakesTheReport() {
        val first = remoteView(dev("pc", playing = play(pos = 200_000)), 0, null, null, same, 0)
        val next = remoteView(dev("pc", playing = play(other, pos = 1_000)), 3_000, first, null, same, 3_000)
        assertEquals(1_000L, next.position(3_000))
        val paused = remoteView(dev("pc", playing = play(other, pos = 3_500, paused = true)), 6_000, next, null, same, 6_000)
        assertFalse(paused.playing)
        assertEquals(3_500L, paused.position(9_000))
        // Resumed: from the reported position, not from the paused bar's clock.
        val resumed = remoteView(dev("pc", playing = play(other, pos = 3_600)), 9_000, paused, null, same, 9_000)
        assertEquals(4_600L, resumed.position(10_000))
    }

    @Test
    fun aSeekFromHereWinsOverTheClock() {
        val first = remoteView(dev("pc", playing = play(pos = 60_000)), 0, null, null, same, 0)
        val p = Pending("pc", seek = Wanted(Seek(62_000, 1_000), 9_000))
        val v = remoteView(dev("pc", playing = play(pos = 61_000)), 1_000, first, p, same, 1_000)
        assertEquals(62_000L, v.position(1_000))
    }

    // ------------------------------------------------------------ G2/G3: the account's last state

    private val last = LastState("pc", "Desktop", song, positionMs = 95_000, paused = true, queueLength = 12)

    private fun state(
        list: DeviceList, activeId: String? = list.activeId, mode: Mode = Mode.Local, localPlaying: Boolean = false,
        transfer: PendingTransfer? = null,
    ) = ConnectState(auto = true, list = list, activeId = activeId, mode = mode, localPlaying = localPlaying, transfer = transfer)

    private val me = dev("phone", current = true)

    @Test
    fun nothingActiveShowsTheAccountsLastState() {
        val list = DeviceList(listOf(me, dev("pc", resume = play(pos = 95_000, paused = true))), null, true, last, true)
        assertEquals(last, shownLastState(state(list), ownQueue = true))
    }

    @Test
    fun theOfflineActiveDevicesStateStaysShown() {
        val pc = dev("pc", online = false, resume = play(pos = 95_000, paused = true))
        val list = DeviceList(listOf(me, pc), "pc", true, last, true)
        assertEquals(last, shownLastState(state(list), ownQueue = true))
    }

    @Test
    fun notShownWhileFollowingPlayingHereOrOnPlainJellyfin() {
        val pc = dev("pc", playing = play(pos = 95_000))
        val list = DeviceList(listOf(me, pc), "pc", true, last, true)
        assertNull(shownLastState(state(list, mode = Mode.Following("pc")), ownQueue = false))
        // Active and usable: it is followed, not shown as a last state.
        assertNull(shownLastState(state(list), ownQueue = false))
        val idle = DeviceList(listOf(me, dev("pc")), null, true, last, true)
        assertNull(shownLastState(state(idle, localPlaying = true), ownQueue = true))
        assertNull(shownLastState(state(idle).copy(auto = false), ownQueue = false))
        // Moving the music to another device: that one is about to be followed.
        assertNull(shownLastState(state(idle, transfer = PendingTransfer("pc", null, 0)), ownQueue = false))
    }

    @Test
    fun thisPhonesOwnLastStateIsItsLocalQueue() {
        val mine = last.copy(deviceId = "phone", deviceName = "Emulator Phone")
        val list = DeviceList(listOf(me, dev("pc")), null, true, mine, true)
        assertNull(shownLastState(state(list), ownQueue = true))
        // A fresh install has no queue here: the server's state is shown, and play resumes it.
        assertEquals(mine, shownLastState(state(list), ownQueue = false))
    }

    @Test
    fun keptWhilePlayHereIsOnItsWay() {
        val list = DeviceList(listOf(me, dev("pc")), null, true, last, true)
        assertEquals(last, shownLastState(state(list, transfer = PendingTransfer(null, null, 0)), ownQueue = true))
        // Then the music plays here: this phone's own player.
        assertNull(shownLastState(state(list, transfer = PendingTransfer(null, null, 0), localPlaying = true), ownQueue = true))
    }

    @Test
    fun noLastStateMeansTheLocalQueue() {
        val list = DeviceList(listOf(me, dev("pc", resume = play(pos = 1_000, paused = true))), null, true, null, true)
        // The server says there is none: the devices' resume isn't second-guessed.
        assertNull(shownLastState(state(list), ownQueue = false))
    }

    @Test
    fun olderServersFallBackToTheMostRecentDevice() {
        val a = dev("a", resume = play(other, pos = 5_000, paused = true, updated = 100.0))
        val b = dev("b", online = false, resume = play(pos = 7_000, paused = true, updated = 200.0))
        val l = accountLastState(DeviceList(listOf(me, a, b)))
        assertNotNull(l)
        assertEquals("b", l!!.deviceId)
        assertEquals(song, l.track)
        assertEquals(7_000L, l.positionMs)
        assertTrue(l.paused)
        assertNull(accountLastState(DeviceList(listOf(me, dev("c")))))
    }

    @Test
    fun parsesTheServersLastState() {
        val body = """{"devices":[{"device_id":"pc","name":"Desktop","online":false}],"active_device_id":null,
            "last_state":{"device_id":"pc","device_name":"Desktop","track":{"id":"t1","name":"Kiss Kiss","artists":["Chris Brown","T-Pain"],
            "album":"Exclusive","album_id":"al","image_id":"img1","duration_seconds":250.5},"position_seconds":95.25,"paused":true,
            "queue_length":12,"shuffle":true,"repeat":"all","updated":1763570000.5}}"""
        val list = parseDeviceList(body) { id, _ -> "img/$id" }
        assertTrue(list.lastStateReported)
        val l = list.lastState!!
        assertEquals("pc", l.deviceId)
        assertEquals("Desktop", l.deviceName)
        assertEquals("Kiss Kiss", l.track.title)
        assertEquals("Chris Brown, T-Pain", l.track.artist)
        assertEquals(250_500L, l.track.durationMs)
        assertEquals("img/img1", l.track.imageUrl)
        assertEquals(95_250L, l.positionMs)
        assertTrue(l.paused)
        assertTrue(l.shuffle)
        assertEquals(2, l.repeatMode)
        // Null, and absent (older servers).
        val none = parseDeviceList("""{"devices":[],"last_state":null}""") { id, _ -> id }
        assertTrue(none.lastStateReported)
        assertNull(none.lastState)
        assertFalse(parseDeviceList("""{"devices":[]}""") { id, _ -> id }.lastStateReported)
    }

    // ------------------------------------------------------------ G7: queue_jump

    @Test
    fun queueEntriesKnowTheirPlaceInTheDevicesQueue() {
        val tracks = listOf(song, other, song.copy(id = "t3"))
        assertEquals(42, DeviceQueue("pc", 1, tracks, start = 40, indexes = listOf(40, 42, 43)).absoluteIndex(1))
        assertEquals(41, DeviceQueue("pc", 1, tracks, start = 40).absoluteIndex(1))
        assertNull(DeviceQueue("pc", 1, tracks).absoluteIndex(1))
        val body = commandBody(dev("pc"), "queue_jump", null, null, emptyList(), 0, index = 42)
        assertEquals("""{"device_id":"pc","action":"queue_jump","index":42}""", body.toString())
    }
}
