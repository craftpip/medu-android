package pe.boniface.medu.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.Track

/**
 * The follow/active/transfer reducer against plans/one-player.md "Clients" and the desktop's
 * follow_target: sequences of pushes, polls, picks, local playback and time.
 */
class ConnectReducerTest {
    private val song = Track(id = "t1", title = "Kesariya", artist = "Arijit Singh", durationMs = 200_000)

    private fun dev(
        id: String, playing: Boolean? = null, online: Boolean = true, controllable: Boolean = true,
        current: Boolean = false, lastSeen: Double = NOW_SEC,
    ) = Device(
        id = id, sessionId = if (online) "s-$id" else null, name = id.uppercase(), client = "MEDU",
        online = online, controllable = controllable, current = current, lastSeen = lastSeen,
        playing = playing?.let { DevicePlayback(song, paused = !it, positionMs = 1_000, queueLength = 3) },
        resume = null, volume = 50, muted = false,
    )

    private val me = dev("me", current = true)

    /** Feeds events through the reducer and keeps what came out. */
    private inner class Run(auto: Boolean = true) {
        var s = ConnectState(auto = auto)
        var last = Step(s)
        val notices = ArrayList<ConnectNotice>()
        val ends = ArrayList<TransferEnd>()
        var seq = 0L
        var now = 0L

        fun on(e: ConnectEvent): Run {
            last = reduce(s, e)
            s = last.state
            notices += last.notices
            last.ended?.let { ends += it }
            return this
        }

        /** A fresh list (socket or poll), numbered after the last. */
        fun push(vararg d: Device, active: String?, at: Long = now, reported: Boolean = true, sec: Double = NOW_SEC): Run {
            now = at
            return on(ConnectEvent.DevicesReceived(DeviceList(d.toList(), active, reported), ++seq, at, sec))
        }

        /** A list with an explicit (maybe stale) sequence number. */
        fun list(seqNo: Long, vararg d: Device, active: String?, at: Long = now): Run {
            now = at
            seq = maxOf(seq, seqNo)
            return on(ConnectEvent.DevicesReceived(DeviceList(d.toList(), active, true), seqNo, at, NOW_SEC))
        }

        fun pick(id: String, at: Long = now) = also { now = at }.on(ConnectEvent.PickDevice(id, at))
        fun playHere(at: Long = now) = also { now = at }.on(ConnectEvent.PlayHere(at))
        fun local(on: Boolean, at: Long = now) = also { now = at }.on(ConnectEvent.LocalPlayingChanged(on, at))
        fun tick(at: Long) = also { now = at }.on(ConnectEvent.Tick(at))
        fun failed(at: Long = now) = on(ConnectEvent.TransferFailed(at))

        val following: String? get() = s.followingId
    }

    // ------------------------------------------------------------ the basic rule

    @Test
    fun followsAnotherActiveDevice() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc")
        assertEquals("pc", r.following)
        assertEquals("pc", r.s.following?.id)
    }

    @Test
    fun doesNotFollowItselfOrUncontrollable() {
        val pc = dev("pc", playing = true, controllable = false)
        assertNull(Run().push(me, pc, active = "pc").following)
        assertNull(Run().push(me, pc, active = "me").following)
        assertNull(Run().push(me, pc, active = null).following)
        assertNull(Run().push(me, active = "gone").following)
        // The server marks this phone "current" rather than by id.
        assertNull(Run().push(dev("me2", current = true), dev("pc", playing = true), active = "me2").following)
    }

    @Test
    fun nothingIsFollowedBeforeTheFirstList() {
        val r = Run().pick("pc")
        assertNull(r.following)
        assertEquals(Mode.Local, r.s.mode)
    }

    @Test
    fun noAutoFollowWhilePlayingHere() {
        val pc = dev("pc", playing = true)
        val r = Run().local(true).push(me, pc, active = "pc")
        assertNull(r.following)
        // This phone paused: the active device is followed again.
        r.local(false)
        assertEquals("pc", r.following)
    }

    @Test
    fun localPlaybackStartingWhileFollowingGoesLocalQuietly() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc")
        r.local(true)
        assertNull(r.following)
        assertTrue(r.notices.isEmpty())
        // The server pauses pc and makes this phone active: still local.
        r.push(me, dev("pc", playing = false), active = "me")
        assertNull(r.following)
    }

    @Test
    fun activeDeviceGoingOfflineDropsBackToLocalWithOneNotice() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc")
        r.push(me, dev("pc", playing = true, online = false), active = "pc")
        assertNull(r.following)
        r.push(me, dev("pc", online = false), active = null)
        r.push(me, dev("pc", online = false), active = null)
        assertEquals(listOf(ConnectNotice.Disconnected("PC")), r.notices)
        assertEquals("PC disconnected", r.notices.single().text)
    }

    @Test
    fun activeDeviceVanishingFromTheListIsADisconnect() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc").push(me, active = null)
        assertNull(r.following)
        assertEquals(listOf<ConnectNotice>(ConnectNotice.Disconnected("PC")), r.notices)
    }

    @Test
    fun aBlankPushKeepsFollowingWithinTheGrace() {
        // The server briefly says nothing is active (between tracks): keep the device, as the desktop does.
        val r = Run().push(me, dev("pc", playing = true), active = "pc", at = 0)
        r.push(me, dev("pc"), active = null, at = 500)
        assertEquals("pc", r.following)
        assertEquals(500L, nextDeadline(r.s)?.minus(FOLLOW_GRACE_MS))
        // The next track starts: still following, the grace is over.
        r.push(me, dev("pc", playing = true), active = "pc", at = 1_500)
        assertEquals("pc", r.following)
        assertNull(r.s.idleSinceMs)
        assertNull(nextDeadline(r.s))
    }

    @Test
    fun aStoppedDeviceIsLetGoAfterTheGraceWithoutANotice() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc", at = 0)
        r.push(me, dev("pc"), active = null, at = 1_000)
        r.tick(1_000 + FOLLOW_GRACE_MS - 1)
        assertEquals("pc", r.following)
        r.tick(1_000 + FOLLOW_GRACE_MS)
        assertNull(r.following)
        // Online but stopped: no "disconnected", and nothing starts playing here (the reducer only changes the mode).
        assertTrue(r.notices.isEmpty())
        assertEquals(Mode.Local, r.s.mode)
    }

    @Test
    fun aPausedDeviceThatIsNoLongerActiveIsStillShown() {
        // Paused for over 30 minutes: not active any more, but it still has its song; keep it.
        val r = Run().push(me, dev("pc", playing = true), active = "pc", at = 0)
        r.push(me, dev("pc", playing = false), active = null, at = 1_000)
        r.tick(60_000)
        assertEquals("pc", r.following)
    }

    @Test
    fun anotherDeviceBecomingActiveIsFollowed() {
        val r = Run().push(me, dev("pc", playing = true), dev("laptop"), active = "pc")
        r.push(me, dev("pc", playing = false), dev("laptop", playing = true), active = "laptop")
        assertEquals("laptop", r.following)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun followingIsStableAcrossManyPushes() {
        // 50 pushes alternating "active pc" and a blank one while pc plays: never an unfollow.
        val r = Run()
        repeat(50) { i ->
            r.push(me, dev("pc", playing = true), active = if (i % 3 == 2) null else "pc", at = i * 1_000L)
            assertEquals("pc", r.following)
        }
        assertTrue(r.notices.isEmpty())
    }

    // ------------------------------------------------------------ feed order

    @Test
    fun aStaleListIsDropped() {
        val r = Run()
        r.list(2, me, dev("pc", playing = true), active = "pc")
        // A poll that started before push #2 came back late as #1: ignored.
        r.list(1, me, dev("pc", online = false), active = null)
        assertEquals("pc", r.following)
        assertEquals(2L, r.s.seq)
        assertTrue(r.notices.isEmpty())
        // A newer one applies.
        r.list(3, me, dev("pc", online = false), active = null)
        assertNull(r.following)
    }

    @Test
    fun interleavedPushesAndPollsFollowTheNewest() {
        val r = Run()
        val pc = dev("pc", playing = true)
        val laptop = dev("laptop", playing = true)
        r.list(1, me, pc, laptop, active = "pc")
        r.list(3, me, pc.copy(playing = null), laptop, active = "laptop")
        r.list(2, me, pc, laptop, active = "pc") // late poll
        r.list(4, me, pc.copy(playing = null), laptop, active = "laptop")
        assertEquals("laptop", r.following)
        assertEquals(4L, r.s.seq)
    }

    // ------------------------------------------------------------ transfers

    @Test
    fun aPickIsHeldUntilTheServerAgrees() {
        val pc = dev("pc", playing = true)
        val laptop = dev("laptop")
        val r = Run().push(me, pc, laptop, active = "pc", at = 0)
        r.pick("laptop", at = 1_000)
        assertEquals("laptop", r.following)
        assertEquals(PendingTransfer("laptop", "pc", 1_000), r.s.transfer)
        // The server still says pc: the pick wins while the move happens.
        r.push(me, pc, laptop, active = "pc", at = 3_000)
        assertEquals("laptop", r.following)
        // Still held just before the timeout: no flip on a timer.
        r.tick(1_000 + TRANSFER_TIMEOUT_MS - 1)
        assertEquals("laptop", r.following)
        // The server agrees: done.
        r.push(me, pc.copy(playing = null), laptop.copy(playing = pc.playing), active = "laptop", at = 4_000)
        assertEquals("laptop", r.following)
        assertNull(r.s.transfer)
        assertEquals(listOf(TransferEnd.Done), r.ends)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun aPickTheServerNeverConfirmsEndsWithAnError() {
        val pc = dev("pc", playing = true)
        val r = Run().push(me, pc, dev("laptop"), active = "pc", at = 0).pick("laptop", at = 1_000)
        assertEquals(1_000 + TRANSFER_TIMEOUT_MS, nextDeadline(r.s))
        r.tick(1_000 + TRANSFER_TIMEOUT_MS)
        assertEquals("pc", r.following)
        assertNull(r.s.transfer)
        assertEquals(listOf(TransferEnd.TimedOut), r.ends)
        assertEquals(listOf<ConnectNotice>(ConnectNotice.TransferTimedOut("LAPTOP", "PC")), r.notices)
        assertEquals("LAPTOP didn't take over — still playing on PC", r.notices.single().text)
    }

    @Test
    fun aFailedTransferEndsAtOnce() {
        val r = Run().push(me, dev("pc", playing = true), dev("laptop"), active = "pc").pick("laptop").failed()
        assertEquals("pc", r.following)
        assertEquals(listOf(TransferEnd.Failed), r.ends)
        assertEquals(listOf<ConnectNotice>(ConnectNotice.TransferFailed("LAPTOP")), r.notices)
        // A late "failed" with nothing pending does nothing.
        r.failed()
        assertEquals(1, r.notices.size)
    }

    @Test
    fun anotherDeviceStartingSupersedesAPick() {
        val pc = dev("pc", playing = true)
        val r = Run().push(me, pc, dev("laptop"), dev("tv"), active = "pc").pick("laptop")
        r.push(me, pc, dev("laptop"), dev("tv", playing = true), active = "tv")
        assertEquals("tv", r.following)
        assertEquals(listOf(TransferEnd.Superseded), r.ends)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun aPickedDeviceThatVanishesIsDropped() {
        val r = Run().push(me, dev("laptop"), active = null).pick("laptop")
        assertEquals("laptop", r.following)
        r.push(me, active = null)
        assertNull(r.following)
        assertNull(r.s.transfer)
        assertEquals(listOf(TransferEnd.Gone), r.ends)
        assertEquals(listOf<ConnectNotice>(ConnectNotice.Disconnected("LAPTOP")), r.notices)
    }

    @Test
    fun anIdlePickWithNothingActiveSettlesAndStays() {
        // Nothing plays anywhere: the user picks the laptop to control it.
        val r = Run().push(me, dev("laptop"), active = null, at = 0).pick("laptop", at = 0)
        r.push(me, dev("laptop"), active = null, at = 5_000)
        r.tick(TRANSFER_TIMEOUT_MS)
        assertEquals("laptop", r.following)
        assertNull(r.s.transfer)
        assertEquals(listOf(TransferEnd.Settled), r.ends)
        assertTrue(r.notices.isEmpty())
        // And the grace for idle devices doesn't apply to a pick.
        r.tick(10 * 60_000)
        assertEquals("laptop", r.following)
        // Something else starts: that one wins.
        r.push(me, dev("laptop"), dev("pc", playing = true), active = "pc", at = 11 * 60_000)
        assertEquals("pc", r.following)
    }

    @Test
    fun pickingTheActiveDeviceIsDoneAtOnce() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc").pick("pc")
        assertEquals("pc", r.following)
        assertNull(r.s.transfer)
        assertEquals(listOf(TransferEnd.Done), r.ends)
    }

    @Test
    fun pickingThisPhoneIsPlayHere() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc").pick("me")
        assertNull(r.following)
        assertEquals(null, r.s.transfer?.to)
        assertEquals("pc", r.s.transfer?.from)
    }

    @Test
    fun playHereStaysLocalWhileTheMoveHappens() {
        val pc = dev("pc", playing = true)
        val r = Run().push(me, pc, active = "pc", at = 0).playHere(at = 0)
        assertNull(r.following)
        // The server still says pc: no flip back to it while moving.
        r.push(me, pc, active = "pc", at = 2_000)
        assertNull(r.following)
        // Playing here now: done, and no auto-follow while playing.
        r.local(true, at = 2_500)
        assertNull(r.following)
        assertEquals(listOf(TransferEnd.Done), r.ends)
        r.push(me, pc.copy(playing = null), active = "me", at = 3_000)
        assertNull(r.following)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun playHereIsDoneWhenTheServerMakesThisPhoneActive() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc").playHere()
        r.push(me, dev("pc", playing = false), active = "me")
        assertEquals(listOf(TransferEnd.Done), r.ends)
        assertNull(r.following)
    }

    @Test
    fun playHereThatNeverHappensEndsWithAnError() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc", at = 0).playHere(at = 0)
        r.tick(TRANSFER_TIMEOUT_MS)
        assertEquals("pc", r.following)
        assertEquals(listOf(TransferEnd.TimedOut), r.ends)
        assertEquals(listOf<ConnectNotice>(ConnectNotice.TransferTimedOut("this phone", "PC")), r.notices)
    }

    @Test
    fun playHereWithNothingAnywhereSettlesQuietly() {
        val r = Run().push(me, dev("pc"), active = null, at = 0).playHere(at = 0).tick(TRANSFER_TIMEOUT_MS)
        assertNull(r.following)
        assertEquals(listOf(TransferEnd.Settled), r.ends)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun stopDropsAPendingMoveQuietly() {
        val r = Run().push(me, dev("pc", playing = true), dev("laptop"), active = "pc").pick("laptop")
        r.on(ConnectEvent.Stop(r.now))
        assertNull(r.s.transfer)
        assertEquals("pc", r.following)
        assertEquals(listOf(TransferEnd.Cancelled), r.ends)
        assertTrue(r.notices.isEmpty())
        assertNull(nextDeadline(r.s))
    }

    @Test
    fun aMoveBetweenTwoOtherDevicesSurvivesTheGapBetweenThem() {
        // pc → laptop: the server first shows nothing active (pc paused, laptop not reported yet).
        val pc = dev("pc", playing = true)
        val r = Run().push(me, pc, dev("laptop"), active = "pc", at = 0).pick("laptop", at = 0)
        r.push(me, pc.copy(playing = null), dev("laptop"), active = null, at = 1_000)
        assertEquals("laptop", r.following)
        r.push(me, pc.copy(playing = null), dev("laptop", playing = true), active = "laptop", at = 2_000)
        assertEquals("laptop", r.following)
        assertEquals(listOf(TransferEnd.Done), r.ends)
        assertTrue(r.notices.isEmpty())
    }

    // ------------------------------------------------------------ old servers (no active_device_id)

    @Test
    fun anOldServerWorksTheActiveDeviceOut() {
        val r = Run()
        r.push(me, dev("pc", playing = true), dev("laptop"), active = null, reported = false, sec = NOW_SEC)
        assertEquals("pc", r.s.activeId)
        assertEquals("pc", r.following)
        // The music moves to the laptop: it started playing last, so it is the active one.
        r.pick("laptop")
        r.push(me, dev("pc", playing = true), dev("laptop", playing = true), active = null, reported = false, sec = NOW_SEC + 5)
        assertEquals("laptop", r.s.activeId)
        assertEquals("laptop", r.following)
        assertEquals(listOf(TransferEnd.Done), r.ends)
    }

    @Test
    fun anOldServerWithNothingPlayingFollowsNothing() {
        val r = Run().push(me, dev("pc"), active = null, reported = false)
        assertNull(r.s.activeId)
        assertNull(r.following)
    }

    // ------------------------------------------------------------ plain Jellyfin, sessions

    @Test
    fun plainJellyfinFollowsOnlyAPick() {
        val pc = dev("pc", playing = true)
        val r = Run(auto = false).push(me, pc, active = null, reported = false)
        // pc plays, but plain Jellyfin never follows on its own.
        assertNull(r.following)
        r.pick("pc")
        assertEquals("pc", r.following)
        assertNull(r.s.transfer)
        // The pick then stays as the followed device, with no timeout.
        r.tick(600_000).push(me, pc.copy(playing = null), active = null, reported = false)
        assertEquals("pc", r.following)
        assertNull(nextDeadline(r.s))
        // Play here: local at once.
        r.playHere()
        assertNull(r.following)
        r.pick("pc").push(me, dev("pc", online = false), active = null, reported = false)
        assertNull(r.following)
    }

    @Test
    fun aResetStartsFromNothing() {
        val r = Run().push(me, dev("pc", playing = true), active = "pc").pick("me")
        r.on(ConnectEvent.Reset(auto = true))
        assertEquals(ConnectState(auto = true), r.s)
        // A new sign-in's first list is accepted whatever its number.
        r.list(1, me, dev("pc", playing = true), active = "pc")
        assertEquals("pc", r.following)
        assertTrue(r.notices.isEmpty())
    }

    companion object {
        const val NOW_SEC = 1_800_000_000.0
    }
}
