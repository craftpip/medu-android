package pe.boniface.medu.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.Track

/** Pending commands over the followed device's reports, and how the device is shown. */
class RemoteViewTest {
    private val song = Track(id = "t1", title = "Kesariya", artist = "Arijit Singh", durationMs = 200_000)

    private fun pc(playing: Boolean? = true, pos: Long = 10_000, volume: Int? = 50, shuffle: Boolean? = false, track: Track = song) = Device(
        id = "pc", sessionId = "s", name = "Desktop", client = "MEDU", online = true, controllable = true, current = false,
        lastSeen = 0.0, playing = playing?.let { DevicePlayback(track, paused = !it, positionMs = pos, queueLength = 3) },
        resume = null, volume = volume, muted = false, shuffle = shuffle,
    )

    private val same: (Track) -> Track = { it }

    @Test
    fun withNothingPendingTheReportIsShownAndMovesOn() {
        val v = remoteView(pc(), listAt = 1_000, before = null, pending = null, known = same, now = 3_000)
        assertTrue(v.playing)
        assertEquals(12_000L, v.position(3_000))
        assertEquals(50, v.volume)
    }

    @Test
    fun aPauseFromHereFreezesThePositionUntilConfirmed() {
        val p = Pending("pc", playing = Wanted(false, 9_000), seek = Wanted(Seek(11_000, 2_000), 9_000))
        // An older push (still playing) arrives after the tap: the pause stays shown, at the same place.
        val kept = p.reconcile(pc(), listAt = 2_500, now = 2_500)
        assertEquals(p, kept)
        val v = remoteView(pc(), 2_500, null, kept, same, now = 4_000)
        assertFalse(v.playing)
        assertEquals(11_000L, v.position(4_000))
        assertEquals(11_000L, v.position(8_000))
        // The device reports the pause near there: nothing pending any more.
        assertTrue(p.reconcile(pc(playing = false, pos = 11_300), listAt = 3_000, now = 3_000).empty)
    }

    @Test
    fun pendingValuesExpire() {
        val p = Pending("pc", playing = Wanted(false, 5_000), volume = Wanted(80, 5_000))
        assertEquals(p, p.reconcile(pc(), 0, now = 4_999))
        assertTrue(p.reconcile(pc(), 0, now = 5_000).empty)
        assertEquals(5_000L, p.nextDeadline)
    }

    @Test
    fun volumeIsHeldUntilTheDeviceReportsIt() {
        val p = Pending("pc", volume = Wanted(80, 9_000))
        val v = remoteView(pc(volume = 50), 0, null, p.reconcile(pc(volume = 50), 0, 1_000), same, 1_000)
        assertEquals(80, v.volume)
        assertFalse(v.muted)
        assertNull(p.reconcile(pc(volume = 80), 0, 1_000).volume)
    }

    @Test
    fun aSeekIsHeldUntilThePositionGetsThere() {
        val p = Pending("pc", seek = Wanted(Seek(100_000, 1_000), 9_000))
        // The device still reports the old place: hold.
        val held = p.reconcile(pc(pos = 10_000), 1_200, 1_200)
        assertEquals(p.seek, held.seek)
        assertEquals(100_500L, remoteView(pc(pos = 10_000), 1_200, null, held, same, 1_500).position(1_500))
        // It got there (it keeps playing, so a little further): done.
        assertNull(p.reconcile(pc(pos = 101_000), 2_000, 2_000).seek)
    }

    @Test
    fun anotherDevicesPendingIsDropped() {
        val p = Pending("laptop", playing = Wanted(false, 9_000))
        assertTrue(p.reconcile(pc(), 0, 0).empty)
        assertTrue(remoteView(pc(), 0, null, p, same, 0).playing)
    }

    @Test
    fun settleExtendsOrDropsOnlyItsFields() {
        val p = Pending("pc", playing = Wanted(false, 15_000), seek = Wanted(Seek(0, 0), 15_000), volume = Wanted(70, 15_000))
        val sent = p.settle(setOf(Pending.Field.Playing, Pending.Field.Seek), 5_000)
        assertEquals(5_000L, sent.playing?.untilMs)
        assertEquals(5_000L, sent.seek?.untilMs)
        assertEquals(15_000L, sent.volume?.untilMs)
        val failed = p.settle(setOf(Pending.Field.Volume), null)
        assertNull(failed.volume)
        assertEquals(p.playing, failed.playing)
    }

    @Test
    fun aBlankPushKeepsTheLastTrackPaused() {
        val before = remoteView(pc(), 0, null, null, same, 0)
        val blank = remoteView(pc(playing = null), 5_000, before, null, same, 5_000)
        assertEquals("t1", blank.track?.id)
        assertFalse(blank.playing)
        assertEquals(15_000L, blank.position(9_000))
    }

    @Test
    fun theTrackIsShownHydratedAndTheQueueKeptForTheSameDevice() {
        val q = pe.boniface.medu.data.DeviceQueue("pc", 0, listOf(song))
        val before = remoteView(pc(), 0, null, null, same, 0).copy(queue = q)
        val v = remoteView(pc(), 1_000, before, null, { it.copy(imageUrl = "own") }, 1_000)
        assertEquals("own", v.track?.imageUrl)
        assertEquals(q, v.liveQueue)
        // Another track now: the fetched queue no longer matches.
        assertNull(remoteView(pc(track = song.copy(id = "t2")), 2_000, before, null, same, 2_000).liveQueue)
    }
}
