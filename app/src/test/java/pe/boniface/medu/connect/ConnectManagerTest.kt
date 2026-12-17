package pe.boniface.medu.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.api.ConnectApi
import pe.boniface.medu.app.Session
import pe.boniface.medu.app.SignInGuard
import pe.boniface.medu.data.ApiException
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.DeviceQueue
import pe.boniface.medu.data.LastState
import pe.boniface.medu.data.Track

/** The real ConnectManager and DeviceRepository over a scriptable ConnectApi and devices socket. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectManagerTest {
    private val song = Track(id = "t1", title = "Kesariya", artist = "Arijit Singh", durationMs = 200_000)

    private fun dev(id: String, playing: Boolean? = null, online: Boolean = true, current: Boolean = false, volume: Int? = 50, shuffle: Boolean? = false) = Device(
        id = id, sessionId = "s-$id", name = id.uppercase(), client = "MEDU", online = online, controllable = true,
        current = current, lastSeen = 0.0,
        playing = playing?.let { DevicePlayback(song, paused = !it, positionMs = 1_000, queueLength = 3) },
        resume = null, volume = volume, muted = false, shuffle = shuffle,
    )

    private val me = dev("me", current = true)
    private fun list(vararg d: Device, active: String?) = DeviceList(d.toList(), active, reported = true)

    private class FakeApi(var socketUrl: String? = "ws://server/backend/v1/devices/socket") : ConnectApi {
        var list = DeviceList(emptyList())
        var listCalls = 0
        /** Holds the next poll until completed. */
        var listGate: CompletableDeferred<Unit>? = null
        val sent = ArrayList<String>()
        /** Holds every command until completed (one per command). */
        var holdCommands = false
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        var failing = emptySet<String>()
        val messages = HashMap<String, DeviceList>()

        override fun devicesSocketUrl(): String? = socketUrl
        override suspend fun devices(): List<Device> = list.devices
        override suspend fun deviceList(): DeviceList {
            listCalls++
            val l = list
            listGate?.let { listGate = null; it.await() }
            return l
        }
        override fun parseDeviceMessage(text: String): DeviceList? = messages[text]
        override suspend fun transfer(to: Device, from: Device?) = record("transfer ${to.id}<-${from?.id}", "transfer")
        override suspend fun command(
            device: Device, action: String, positionMs: Long?, volume: Int?, itemIds: List<String>, startIndex: Int,
            on: Boolean?, repeatMode: Int?,
        ) = record(listOfNotNull(action, device.id, volume?.toString(), on?.toString(), positionMs?.toString()).joinToString(" "), action)

        /** `GET /devices/{id}/queue` calls, as "device/track" of the device state asked about. */
        val queueCalls = ArrayList<String>()
        /** Answers the queue with the device's playing track (null: like a server that can't). */
        var queues = false
        override suspend fun deviceQueue(device: Device): DeviceQueue? {
            val t = (device.playing ?: device.resume)?.track
            queueCalls += "${device.id}/${t?.id}"
            return if (queues && t != null) DeviceQueue(device.id, 0, listOf(t, t.copy(id = "${t.id}-next"))) else null
        }

        private suspend fun record(what: String, action: String = "") {
            sent += what
            if (holdCommands) CompletableDeferred<Unit>().also { gates.addLast(it) }.await()
            if (action in failing) throw ApiException("The server said no to $action", 400)
        }

        fun finish() = gates.removeFirst().complete(Unit)
    }

    private class FakeSockets : DeviceSockets {
        val opened = ArrayList<String>()
        var events: SocketEvents? = null
        var closed = 0
        override fun open(url: String, auth: String, events: SocketEvents): SocketHandle {
            opened += auth
            this.events = events
            return SocketHandle { closed++ }
        }
    }

    private val SOCKET = "ws://server/backend/v1/devices/socket"
    private val signedIn = Session(server = "http://server", userId = "u1", userName = "me", token = "tok", deviceId = "me", deviceName = "Phone", isMedu = true)

    private inner class Rig(val scope: TestScope, medu: Boolean = true, socket: Boolean = true) {
        val session = MutableStateFlow<Session?>(signedIn.withMedu(medu))
        val api = FakeApi(if (socket) SOCKET else null)
        val sockets = FakeSockets()
        val notices = ArrayList<String>()
        val authFailures = ArrayList<Session>()
        var onAuth: (Session) -> Unit = { authFailures += it }
        val m = ConnectManager(
            scope = scope.backgroundScope,
            session = session,
            // The probe decides which Connect API a session gets: the socket only on a MĒDU Server.
            apiFor = { s -> api.also { it.socketUrl = if (s.isMedu && socket) SOCKET else null } },
            sockets = sockets,
            onAuthFailure = { onAuth(it) },
            notify = { notices += it },
            clock = object : ConnectClock {
                override fun elapsedMs() = scope.testScheduler.currentTime
                override fun epochSec() = 1_800_000_000.0 + scope.testScheduler.currentTime / 1000.0
            },
        )

        var n = 0
        /** A socket push of [l]. */
        fun push(l: DeviceList) {
            val key = "m${n++}"
            api.messages[key] = l
            sockets.events!!.onMessage(key)
            scope.runCurrent()
        }

        fun closeSocket(code: Int?, http: Int? = null) {
            sockets.events!!.onClosed(code, http, null)
            scope.runCurrent()
        }
    }

    private fun TestScope.rig(medu: Boolean = true, socket: Boolean = true, foreground: Boolean = true) = Rig(this, medu, socket).also {
        runCurrent()
        if (foreground) it.m.setForeground(true)
        runCurrent()
    }

    // ------------------------------------------------------------ the feed

    @Test
    fun withTheScreenOffAndNothingPlayingItListensWhileMusicMayBeSentHere() = runTest {
        val r = rig(foreground = false)
        assertFalse(r.m.feedRunning)
        r.m.setReachable(true); runCurrent()
        assertTrue(r.m.feedRunning)
        r.m.setReachable(false); runCurrent()
        assertFalse(r.m.feedRunning)
    }

    @Test
    fun theFeedStaysUpOutOfSightWhileMusicPlaysHere() = runTest {
        // Locked or minimised while playing: a station change from another device must still arrive.
        val r = rig(foreground = false)
        assertFalse(r.m.feedRunning)
        r.m.setPlayingHere(true); runCurrent()
        assertTrue(r.m.feedRunning)
        assertEquals(1, r.sockets.opened.size)
        r.m.setPlayingHere(false); runCurrent()
        assertFalse(r.m.feedRunning)
    }

    @Test
    fun socketAuthFailureGoesToTheSignInGuardOnce() = runTest {
        val r = rig()
        val guard = SignInGuard { r.session.value }
        var raised = 0
        r.onAuth = { if (guard.unauthorized(it)) raised++ }
        r.closeSocket(1008)
        assertNotNull(guard.expired.value)
        // Retried only at the slowest pace, and refused again: still one prompt.
        advanceTimeBy(29_000); runCurrent()
        assertEquals(1, r.sockets.opened.size)
        advanceTimeBy(1_500); runCurrent()
        assertEquals(2, r.sockets.opened.size)
        r.closeSocket(1008)
        r.closeSocket(null, 403)
        assertEquals(1, raised)
        // It still follows meanwhile, by polling.
        assertTrue(r.api.listCalls > 1)
    }

    @Test
    fun everyAuthCodeCountsAndNormalClosesDont() = runTest {
        for ((code, http) in listOf(1008 to null, 4401 to null, null to 401, null to 403)) {
            val r = rig()
            r.closeSocket(code, http)
            assertEquals("$code/$http", 1, r.authFailures.size)
            assertEquals("Phone", r.authFailures.single().deviceName)
        }
        val r = rig()
        r.closeSocket(1000)
        r.closeSocket(null, 502)
        assertTrue(r.authFailures.isEmpty())
        // A plain drop reconnects quickly (1 s, then 2 s).
        advanceTimeBy(2_100); runCurrent()
        assertTrue(r.sockets.opened.size >= 2)
    }

    @Test
    fun pollsUntilTheFirstPushThenOnlyListens() = runTest {
        val r = rig()
        assertEquals(1, r.sockets.opened.size)
        assertEquals(1, r.api.listCalls)
        advanceTimeBy(3_100); runCurrent()
        assertEquals(2, r.api.listCalls)
        r.push(list(me, dev("pc", playing = true), active = "pc"))
        assertTrue(r.m.live)
        advanceTimeBy(30_000); runCurrent()
        assertEquals(2, r.api.listCalls)
        assertEquals("pc", r.m.target.value?.id)
        // The socket drops: polling resumes until it is back.
        r.closeSocket(1001)
        assertFalse(r.m.live)
        advanceTimeBy(500); runCurrent()
        assertEquals(3, r.api.listCalls)
    }

    @Test
    fun anOldServerSocketThatNeverSpeaksIsPolledForever() = runTest {
        val r = rig()
        r.api.list = list(me, dev("pc", playing = true), active = null).copy(reported = false)
        advanceTimeBy(9_100); runCurrent()
        assertTrue(r.api.listCalls >= 4)
        assertFalse(r.m.live)
        // Worked out here: pc plays, so it is followed.
        assertEquals("pc", r.m.activeId.value)
        assertEquals("pc", r.m.target.value?.id)
    }

    @Test
    fun aPollStartedBeforeAPushIsDropped() = runTest {
        val r = rig(foreground = false)
        r.m.setForeground(true)
        // The first poll is slow; the socket's first push arrives meanwhile.
        r.api.listGate = CompletableDeferred()
        r.api.list = list(me, dev("pc", playing = true), dev("laptop"), active = "pc")
        runCurrent()
        val slow = r.api.listGate
        r.push(list(me, dev("pc"), dev("laptop", playing = true), active = "laptop"))
        assertEquals("laptop", r.m.target.value?.id)
        slow?.complete(Unit); runCurrent()
        r.api.listGate?.complete(Unit); runCurrent()
        assertEquals("laptop", r.m.target.value?.id)
    }

    @Test
    fun plainJellyfinPollsOnlyWhileWatched() = runTest {
        val r = rig(medu = false, socket = false)
        assertFalse(r.m.feedRunning)
        assertEquals(0, r.api.listCalls)
        r.m.watchClosely(true)
        runCurrent()
        assertTrue(r.m.feedRunning)
        advanceTimeBy(6_100); runCurrent()
        assertEquals(3, r.api.listCalls)
        assertTrue(r.sockets.opened.isEmpty())
        r.m.watchClosely(false)
        runCurrent()
        assertFalse(r.m.feedRunning)
    }

    @Test
    fun aLibrarySwitchKeepsTheFeedAndANewSignInRestartsIt() = runTest {
        val r = rig()
        r.push(list(me, dev("pc", playing = true), active = "pc"))
        r.session.value = r.session.value!!.withLibrary("lib-2")
        runCurrent()
        assertEquals(1, r.sockets.opened.size)
        assertEquals("pc", r.m.target.value?.id)
        // A new device name signs requests differently: reconnect.
        r.session.value = r.session.value!!.withDeviceName("Pixel")
        runCurrent()
        assertEquals(2, r.sockets.opened.size)
        assertTrue(r.sockets.opened.last().contains("Pixel"))
        // Signed out (or offline mode): nothing followed, the feed stops.
        r.session.value = null
        runCurrent()
        assertNull(r.m.target.value)
        assertNull(r.m.devices.value)
        assertFalse(r.m.feedRunning)
    }

    @Test
    fun theMeduProbeAnsweringSwitchesFromPollsToTheSocket() = runTest {
        val r = rig(medu = false)
        r.session.value = r.session.value!!.withMedu(true)
        runCurrent()
        assertEquals(1, r.sockets.opened.size)
        assertTrue(r.m.state.value.auto)
    }

    // ------------------------------------------------------------ commands

    private fun TestScope.following(): Rig = rig().also {
        it.push(list(me, dev("pc", playing = true), active = "pc"))
        assertEquals("pc", it.m.remote.value?.device?.id)
        it.api.holdCommands = true
    }

    @Test
    fun threeFastTapsEndPausedWithoutABounce() = runTest {
        val r = following()
        val shown = ArrayList<Boolean>()
        fun see() { shown += r.m.remote.value!!.playing }
        r.m.togglePlay(); runCurrent(); see()                 // pause (sent)
        r.m.togglePlay(); see()                               // resume (waiting)
        // A push from before the commands: still playing. Nothing bounces.
        r.push(list(me, dev("pc", playing = true), active = "pc")); see()
        r.m.togglePlay(); see()                               // pause (replaces the waiting resume)
        r.api.finish(); runCurrent(); see()
        r.push(list(me, dev("pc", playing = false), active = "pc")); see()
        r.api.finish(); runCurrent(); see()
        r.push(list(me, dev("pc", playing = false), active = "pc")); see()
        assertEquals(listOf(false, true, true, false, false, false, false, false), shown)
        assertEquals(listOf("pause pc", "pause pc"), r.api.sent)
        // Nothing left pending, and the reported state wins from now on.
        r.push(list(me, dev("pc", playing = true), active = "pc"))
        assertTrue(r.m.remote.value!!.playing)
    }

    @Test
    fun aVolumeDragSendsTheFirstAndTheLastAndHoldsTheLast() = runTest {
        val r = following()
        for (v in 10..60 step 10) { r.m.setVolume(v); runCurrent() }
        assertEquals(60, r.m.remote.value!!.volume)
        // The first value's report arrives: the slider stays at the last.
        r.push(list(me, dev("pc", playing = true, volume = 10), active = "pc"))
        assertEquals(60, r.m.remote.value!!.volume)
        r.api.finish(); runCurrent()
        r.api.finish(); runCurrent()
        assertEquals(listOf("volume pc 10", "volume pc 60"), r.api.sent)
        r.push(list(me, dev("pc", playing = true, volume = 60), active = "pc"))
        assertEquals(60, r.m.remote.value!!.volume)
        // After that the device's own changes show at once.
        r.push(list(me, dev("pc", playing = true, volume = 35), active = "pc"))
        assertEquals(35, r.m.remote.value!!.volume)
    }

    @Test
    fun anUnconfirmedCommandStopsBeingShownAfterItsHold() = runTest {
        val r = following()
        r.api.holdCommands = false
        r.m.setVolume(80); runCurrent()
        assertEquals(80, r.m.remote.value!!.volume)
        advanceTimeBy(Pending.HOLD_MS + 10); runCurrent()
        assertEquals(50, r.m.remote.value!!.volume)
    }

    @Test
    fun aFailedCommandSnapsBackWithANotice() = runTest {
        val r = following()
        r.api.holdCommands = false
        r.api.failing = setOf("shuffle")
        r.m.setShuffle(true)
        assertTrue(r.m.remote.value!!.shuffle)
        runCurrent()
        assertFalse(r.m.remote.value!!.shuffle)
        assertEquals(listOf("The server said no to shuffle"), r.notices)
    }

    @Test
    fun aTransferGoesOutInOrderWithTheCommands() = runTest {
        val r = following()
        r.push(list(me, dev("pc", playing = true), dev("laptop"), active = "pc"))
        r.m.setPlaying(false); runCurrent()
        r.m.pick(dev("laptop"))
        val moved = backgroundScope.async { r.m.transfer(dev("laptop"), dev("pc")) }
        runCurrent()
        assertEquals(listOf("pause pc"), r.api.sent)
        r.api.finish(); runCurrent()
        assertEquals(listOf("pause pc", "transfer laptop<-pc"), r.api.sent)
        r.api.finish(); runCurrent()
        assertTrue(moved.await().isSuccess)
        // Shown on the laptop while the server catches up; then confirmed.
        assertEquals("laptop", r.m.target.value?.id)
        r.push(list(me, dev("pc"), dev("laptop", playing = true), active = "laptop"))
        assertEquals("laptop", r.m.target.value?.id)
        assertNull(r.m.state.value.transfer)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun aPickTheServerNeverConfirmsSaysSoAfterTenSeconds() = runTest {
        val r = following()
        r.push(list(me, dev("pc", playing = true), dev("laptop"), active = "pc"))
        r.m.pick(dev("laptop"))
        assertEquals("laptop", r.m.target.value?.id)
        advanceTimeBy(TRANSFER_TIMEOUT_MS - 100); runCurrent()
        assertEquals("laptop", r.m.target.value?.id)
        advanceTimeBy(200); runCurrent()
        assertEquals("pc", r.m.target.value?.id)
        assertEquals(listOf("LAPTOP didn't take over — still playing on PC"), r.notices)
    }

    @Test
    fun theFollowedDeviceGoingOfflineDropsToLocalOnce() = runTest {
        val r = following()
        r.m.setPlaying(false)
        r.push(list(me, dev("pc", online = false), active = null))
        r.push(list(me, dev("pc", online = false), active = null))
        assertNull(r.m.target.value)
        assertNull(r.m.remote.value)
        assertEquals(listOf("PC disconnected"), r.notices)
        // What was still waiting for it is dropped, not sent to a device that is gone.
        r.api.finish(); runCurrent()
        assertEquals(listOf("pause pc"), r.api.sent)
    }

    @Test
    fun playingHereStopsFollowingAndPausingHereFollowsAgain() = runTest {
        val r = following()
        r.m.localPlaying(true)
        assertNull(r.m.target.value)
        r.m.localPlaying(false)
        assertEquals("pc", r.m.target.value?.id)
        assertTrue(r.notices.isEmpty())
    }

    @Test
    fun commandsNeedAFollowedDevice() = runTest {
        val r = rig()
        r.m.togglePlay(); r.m.setVolume(10); r.m.next()
        runCurrent()
        assertTrue(r.api.sent.isEmpty())
        assertNull(r.m.stepVolume(5))
    }

    @Test
    fun volumeKeysStepFromTheShownLevel() = runTest {
        val r = following()
        assertEquals(55, r.m.stepVolume(5))
        assertEquals(60, r.m.stepVolume(5))
        r.push(list(me, dev("pc", playing = true, volume = null), active = "pc"))
        while (r.api.gates.isNotEmpty()) { r.api.finish(); runCurrent() }
        advanceTimeBy(Pending.HOLD_MS + 10); runCurrent()
        assertNull(r.m.stepVolume(5))
        assertEquals("PC doesn't report its volume", r.notices.last())
    }
    // ------------------------------------------------------------ the followed device's queue, and nothing sent unasked

    private fun pc(track: String = "t1", queueLength: Int? = 3, position: Long = 1_000, volume: Int? = 50, playing: Boolean = true, shuffle: Boolean = false) = Device(
        id = "pc", sessionId = "s-pc", name = "PC", client = "MEDU", online = true, controllable = true, current = false, lastSeen = 0.0,
        playing = DevicePlayback(song.copy(id = track), paused = !playing, positionMs = position, queueLength = queueLength),
        resume = null, volume = volume, muted = false, shuffle = shuffle,
    )

    private fun TestScope.followingPc(): Rig = rig().also {
        it.api.queues = true
        it.push(list(me, pc(), active = "pc"))
        assertEquals("pc", it.m.remote.value?.device?.id)
    }

    @Test
    fun aBurstOfPushesWithTheSameTrackFetchesTheQueueAtMostOnce() = runTest {
        val r = followingPc()
        // 20 pushes (the position moving on, the volume changing on the device): the same queue.
        repeat(20) { i ->
            r.push(list(me, pc(position = 1_000L + i * 200, volume = 50 + i % 3), active = "pc"))
            advanceTimeBy(200); runCurrent()
        }
        advanceTimeBy(5_000); runCurrent()
        assertTrue(r.api.queueCalls.toString(), r.api.queueCalls.size <= 1)
        assertEquals(listOf("pc/t1"), r.api.queueCalls)
        assertEquals("t1", r.m.remote.value?.liveQueue?.tracks?.first()?.id)
        // A track change: exactly one more, and then quiet again.
        r.push(list(me, pc(track = "t2"), active = "pc"))
        repeat(20) { i ->
            r.push(list(me, pc(track = "t2", position = 1_000L + i * 200), active = "pc"))
            advanceTimeBy(200); runCurrent()
        }
        advanceTimeBy(5_000); runCurrent()
        assertEquals(listOf("pc/t1", "pc/t2"), r.api.queueCalls)
        assertEquals("t2", r.m.remote.value?.liveQueue?.tracks?.first()?.id)
    }

    @Test
    fun skippingThroughTracksFetchesAtMostEveryTwoSecondsAndEndsOnTheLatest() = runTest {
        val r = followingPc()
        // A track every 300 ms for 6 s, as when the user taps next again and again.
        for (i in 2..21) {
            r.push(list(me, pc(track = "t$i"), active = "pc"))
            advanceTimeBy(300); runCurrent()
        }
        advanceTimeBy(5_000); runCurrent()
        // 6 s of skipping: one at the start and at most one per 2 s after it, the last for the last track.
        assertTrue(r.api.queueCalls.toString(), r.api.queueCalls.size <= 5)
        assertEquals("pc/t21", r.api.queueCalls.last())
        assertEquals("t21", r.m.remote.value?.liveQueue?.tracks?.first()?.id)
    }

    @Test
    fun aNewQueueLengthFetchesAgainButABlankOrLengthlessPushDoesnt() = runTest {
        val r = followingPc()
        advanceTimeBy(3_000); runCurrent()
        // Between tracks the device reports nothing, or no length: the same queue.
        r.push(list(me, pc().copy(playing = null), active = "pc"))
        r.push(list(me, pc(queueLength = null), active = "pc"))
        r.push(list(me, pc(), active = "pc"))
        advanceTimeBy(3_000); runCurrent()
        assertEquals(1, r.api.queueCalls.size)
        // Something was queued on the device: its devices push says so.
        r.push(list(me, pc(queueLength = 4), active = "pc"))
        advanceTimeBy(3_000); runCurrent()
        assertEquals(2, r.api.queueCalls.size)
    }

    @Test
    fun openingTheQueueFetchesOnlyAnOldCopy() = runTest {
        val r = followingPc()
        advanceTimeBy(5_000); runCurrent()
        r.m.queueOpened(); runCurrent()
        assertEquals(1, r.api.queueCalls.size)
        advanceTimeBy(6_000); runCurrent()
        r.m.queueOpened(); runCurrent()
        assertEquals(2, r.api.queueCalls.size)
        // Opened again right away (and in a burst): no more.
        repeat(5) { r.m.queueOpened(); runCurrent() }
        advanceTimeBy(3_000); runCurrent()
        assertEquals(2, r.api.queueCalls.size)
    }

    @Test
    fun anotherDeviceFetchesItsQueueAtOnce() = runTest {
        val r = followingPc()
        val laptop = pc().copy(id = "laptop", name = "LAPTOP", sessionId = "s-laptop")
        r.push(list(me, pc(playing = false), laptop, active = "laptop"))
        assertEquals("laptop", r.m.target.value?.id)
        assertEquals(listOf("pc/t1", "laptop/t1"), r.api.queueCalls)
    }

    @Test
    fun sixtySecondsOfPushesSendNoCommands() = runTest {
        val r = followingPc()
        // The device changes its own volume, shuffle, play state and track: shown, never sent back.
        for (s in 0 until 60) {
            val d = pc(track = "t${s / 10}", position = s * 1_000L, volume = 40 + s % 7, playing = s % 13 != 0, shuffle = s % 17 == 0)
            r.push(list(me, d, active = "pc"))
            advanceTimeBy(1_000); runCurrent()
        }
        assertEquals(emptyList<String>(), r.api.sent)
        // One queue per track (t1 when followed, then t0..t5), however many pushes.
        assertEquals(r.api.queueCalls.toString(), 7, r.api.queueCalls.size)
        assertEquals(0, r.api.listCalls - 1)
    }

    @Test
    fun aUserCommandIsSentOnceThoughPushesKeepDisagreeing() = runTest {
        val r = followingPc()
        r.m.setVolume(80); r.m.seekTo(30_000); r.m.next(); runCurrent()
        // The device keeps reporting other values (and never confirms): nothing is sent again.
        for (s in 0 until 60) {
            r.push(list(me, pc(position = s * 1_000L, volume = 20), active = "pc"))
            advanceTimeBy(1_000); runCurrent()
        }
        assertEquals(listOf("volume pc 80", "seek pc 30000", "next pc"), r.api.sent)
    }

    // ------------------------------------------------------------ "Last played on X": play continues it here

    /** The desktop that played last went away ("PC turned off"): offline, its song remembered as the account's last state. */
    private val gone = Device(
        id = "desk", sessionId = null, name = "DESK", client = "MEDU", online = false, controllable = false, current = false,
        lastSeen = 0.0, playing = null, resume = DevicePlayback(song, paused = true, positionMs = 25_000, queueLength = 3),
        volume = null, muted = false,
    )
    private val lastOnDesk = LastState("desk", "DESK", song, positionMs = 25_000, paused = true, queueLength = 3)
    private fun lastPlayedOnDesk(vararg d: Device) = DeviceList(d.toList(), null, reported = true, lastState = lastOnDesk, lastStateReported = true)

    /**
     * The 2026-11-20 bug: the move failed (the phone's internet had just come back) and the fallback's
     * Play came straight back into resumeHere through the media session's stand-in, which failed and fell
     * back again, ~30 times a second, until the app was force-stopped. One press is one attempt now.
     */
    @Test
    fun aFallbackWhosePlayComesBackDoesNotLoop() = runTest {
        val r = rig()
        r.push(lastPlayedOnDesk(me, gone))
        assertEquals("DESK", r.m.idle.value?.state?.deviceName)
        r.api.failing = setOf("transfer")
        val played = ArrayList<LastState>()
        lateinit var press: () -> Unit
        // The fallback plays here, and (as through the stand-in) that Play is a resume again, now and a little later.
        press = { r.m.resumeHere(remoteAllowed = true) { last -> played += last; press(); backgroundScope.launch { press() } } }
        press()
        runCurrent()
        advanceTimeBy(500); runCurrent()
        assertEquals(1, played.size)
        assertEquals(listOf("transfer me<-null"), r.api.sent)
        // A real second press later is a new attempt.
        advanceTimeBy(ConnectManager.RESUME_GUARD_MS); runCurrent()
        r.m.resumeHere(remoteAllowed = true) { played += it }
        runCurrent()
        assertEquals(2, played.size)
        assertEquals(2, r.api.sent.size)
    }

    @Test
    fun withoutThisPhoneInTheListPlayIsOneFallbackNotALoop() = runTest {
        val r = rig()
        // The phone's own session isn't controllable yet (its socket is still reconnecting): it isn't listed.
        r.push(lastPlayedOnDesk(gone))
        var played = 0
        lateinit var press: () -> Unit
        press = { r.m.resumeHere(remoteAllowed = true) { played++; press() } }
        press()
        runCurrent()
        assertEquals(1, played)
        assertEquals(emptyList<String>(), r.api.sent)
        // Remote control off here: the same.
        advanceTimeBy(ConnectManager.RESUME_GUARD_MS); runCurrent()
        r.push(lastPlayedOnDesk(me, gone))
        r.m.resumeHere(remoteAllowed = false) { played++; r.m.resumeHere(remoteAllowed = false) { played++ } }
        runCurrent()
        assertEquals(2, played)
        assertEquals(emptyList<String>(), r.api.sent)
    }

    @Test
    fun anUnreachablePhonePlaysHereWithoutAMove() = runTest {
        val r = rig()
        r.push(lastPlayedOnDesk(me, gone))
        var played = 0
        r.m.resumeHere(remoteAllowed = true, reachable = { kotlinx.coroutines.delay(6_000); false }) { played++ }
        runCurrent()
        // Waiting for the socket: shown as continuing here.
        assertEquals(true, r.m.idle.value?.resuming)
        advanceTimeBy(6_100); runCurrent()
        assertEquals(1, played)
        assertEquals(emptyList<String>(), r.api.sent)
        assertEquals(false, r.m.idle.value?.resuming)
    }

    @Test
    fun aReachablePhoneMovesTheStateOnce() = runTest {
        val r = rig()
        r.push(lastPlayedOnDesk(me, gone))
        var played = 0
        r.m.resumeHere(remoteAllowed = true) { played++ }
        // Pressed again while the move is on its way: nothing more is sent.
        r.m.resumeHere(remoteAllowed = true) { played++ }
        runCurrent()
        assertEquals(listOf("transfer me<-null"), r.api.sent)
        assertEquals(0, played)
    }

    @Test
    fun theFallbackContinuesTheRecordedQueue() = runTest {
        val r = rig()
        r.push(lastPlayedOnDesk(me, gone))
        r.api.queues = true
        val q = r.m.lastQueue(lastOnDesk)
        assertEquals(listOf("t1", "t1-next"), q?.tracks?.map { it.id })
        // A queue that no longer has the song at its current place isn't used.
        assertNull(r.m.lastQueue(lastOnDesk.copy(track = song.copy(id = "other"))))
    }
}
