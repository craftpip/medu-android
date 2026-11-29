package pe.boniface.medu.data

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.connect.activeOf
import pe.boniface.medu.connect.deriveActive
import pe.boniface.medu.connect.notePlayingSince
import pe.boniface.medu.player.nextRepeat

/** One player per account (medu-server plans/one-player.md): the active device, following it, volume. */
class OnePlayerTest {
    private val now = 1_800_000_000.0
    private val song = Track(id = "t1", title = "Kesariya", artist = "Arijit Singh", album = "", durationMs = 200_000)

    private fun dev(
        id: String,
        playing: Boolean? = null,
        lastSeen: Double = now,
        online: Boolean = true,
        controllable: Boolean = true,
        current: Boolean = false,
        volume: Int? = 50,
    ) = Device(
        id = id, sessionId = if (online) "s-$id" else null, name = id.uppercase(), client = "MEDU",
        online = online, controllable = controllable, current = current, lastSeen = lastSeen,
        playing = playing?.let { DevicePlayback(song, paused = !it, positionMs = 1_000, queueLength = 3) },
        resume = null, volume = volume, muted = false,
    )

    // ------------------------------------------------------------ deriving the active device

    @Test
    fun playingDeviceIsActive() {
        val list = listOf(dev("me", current = true), dev("pc", playing = false), dev("laptop", playing = true, lastSeen = now - 100))
        assertEquals("laptop", deriveActive(list, now))
    }

    @Test
    fun latestStartWinsAmongPlaying() {
        val list = listOf(dev("a", playing = true), dev("b", playing = true))
        assertEquals("b", deriveActive(list, now, mapOf("a" to now - 60, "b" to now - 5)))
        assertEquals("a", deriveActive(list, now, mapOf("a" to now - 1, "b" to now - 5)))
    }

    @Test
    fun pausedWithinThirtyMinutesStaysActive() {
        val list = listOf(dev("old", playing = false, lastSeen = now - 40 * 60), dev("pc", playing = false, lastSeen = now - 10 * 60))
        assertEquals("pc", deriveActive(list, now))
        assertNull(deriveActive(listOf(dev("old", playing = false, lastSeen = now - 31 * 60)), now))
    }

    @Test
    fun offlineAndIdleDevicesAreNeverActive() {
        assertNull(deriveActive(listOf(dev("pc", playing = true, online = false), dev("idle")), now))
        assertNull(deriveActive(emptyList(), now))
    }

    @Test
    fun playingSinceKeepsFirstSightingAndForgetsStopped() {
        val first = notePlayingSince(emptyMap(), listOf(dev("a", playing = true), dev("b", playing = false)), now)
        assertEquals(mapOf("a" to now), first)
        val later = notePlayingSince(first, listOf(dev("a", playing = true), dev("b", playing = true)), now + 10)
        assertEquals(mapOf("a" to now, "b" to now + 10), later)
        assertEquals(emptyMap<String, Double>(), notePlayingSince(later, listOf(dev("a", playing = false)), now + 20))
    }

    @Test
    fun serverActiveWinsWhenReported() {
        val devices = listOf(dev("a", playing = true), dev("b", playing = false))
        assertEquals("b", activeOf(DeviceList(devices, "b", reported = true), now, emptyMap()))
        assertNull(activeOf(DeviceList(devices, null, reported = true), now, emptyMap()))
        assertEquals("a", activeOf(DeviceList(devices, null, reported = false), now, emptyMap()))
    }

    // ------------------------------------------------------------ feed ordering

    @Test
    fun aPollOlderThanThePushIsDropped() {
        val o = pe.boniface.medu.connect.FeedOrder()
        val early = o.pollStarted()
        assertEquals(1L, o.acceptPush())
        // That poll asked before the push arrived: its list may be older.
        assertNull(o.acceptPoll(early))
        // A poll started after the push is fine, and numbered after it.
        val late = o.pollStarted()
        assertEquals(2L, o.acceptPoll(late))
        assertEquals(2L, o.seq)
        assertEquals(3L, o.acceptPush())
    }

    @Test
    fun pollsWithoutPushesAreAllAccepted() {
        val o = pe.boniface.medu.connect.FeedOrder()
        val a = o.pollStarted()
        val b = o.pollStarted()
        assertEquals(1L, o.acceptPoll(b))
        assertEquals(2L, o.acceptPoll(a))
    }

    @Test
    fun socketAuthRejections() {
        assertTrue(pe.boniface.medu.connect.authRejected(1008, null))
        assertTrue(pe.boniface.medu.connect.authRejected(4401, null))
        assertTrue(pe.boniface.medu.connect.authRejected(null, 401))
        assertTrue(pe.boniface.medu.connect.authRejected(null, 403))
        assertFalse(pe.boniface.medu.connect.authRejected(1000, null))
        assertFalse(pe.boniface.medu.connect.authRejected(1001, null))
        assertFalse(pe.boniface.medu.connect.authRejected(null, 502))
        assertFalse(pe.boniface.medu.connect.authRejected(null, null))
    }

    @Test
    fun deviceListImageTagIsInTheCoverUrl() {
        val body = """{"devices":[{"device_id":"pc","online":true,"now_playing":{"track":{"id":"t","name":"x","image_id":"t","image_tag":"abc"}}}]}"""
        val list = parseDeviceList(body) { id, tag -> "img/$id?tag=$tag" }
        assertEquals("img/t?tag=abc", list.devices.single().playing?.track?.imageUrl)
        val untagged = parseDeviceList(body.replace(",\"image_tag\":\"abc\"", "")) { id, tag -> "img/$id?tag=$tag" }
        assertEquals("img/t?tag=null", untagged.devices.single().playing?.track?.imageUrl)
    }

    // ------------------------------------------------------------ the devices socket and list

    private val body = """
        {"devices":[
          {"device_id":"pc","session_id":"s1","name":"Desktop","client":"MĒDU","online":true,"controllable":true,
           "current":false,"active":true,"last_seen":1800000000,"volume":80.0,"muted":false,"shuffle":true,"repeat":"all",
           "now_playing":{"track":{"id":"t1","name":"Kesariya","artists":["Arijit Singh"],"duration_seconds":200},
                          "paused":false,"position_seconds":12.5,"queue_length":7}},
          {"device_id":"me","name":"Pixel","client":"MEDU Android","online":true,"controllable":true,"current":true,"active":false}
        ],"active_device_id":"pc","exclusive_playback":true}
    """.trimIndent()

    @Test
    fun parsesActiveDeviceVolumeShuffleAndRepeat() {
        val list = parseDeviceList(body) { id, _ -> "img/$id" }
        assertEquals("pc", list.activeId)
        assertTrue(list.reported)
        val pc = list.devices.first()
        assertTrue(pc.active)
        assertEquals(80, pc.volume)
        assertEquals(true, pc.shuffle)
        assertEquals(2, pc.repeatMode)
        assertEquals(12_500L, pc.playing!!.positionMs)
        assertEquals("me", list.me?.id)
        assertNull(list.devices[1].shuffle)
    }

    @Test
    fun parsesSocketMessagesAndIgnoresPings() {
        val msg = """{"type":"devices",""" + body.trim().removePrefix("{")
        val list = parseDevicesMessage(msg) { id, _ -> id }
        assertEquals("pc", list?.activeId)
        assertEquals(2, list?.devices?.size)
        assertNull(parseDevicesMessage("""{"type":"ping"}""") { id, _ -> id })
        assertNull(parseDevicesMessage("""{"type":"pong"}""") { id, _ -> id })
        assertNull(parseDevicesMessage("garbage") { id, _ -> id })
    }

    @Test
    fun oldServerWithoutActiveIsNotReported() {
        val list = parseDeviceList("""{"devices":[{"device_id":"pc","online":true,"volume":40}]}""") { id, _ -> id }
        assertFalse(list.reported)
        assertNull(list.activeId)
        assertEquals(40, list.devices.single().volume)
    }

    @Test
    fun nullActiveIsReported() {
        val list = parseDeviceList("""{"devices":[],"active_device_id":null}""") { id, _ -> id }
        assertTrue(list.reported)
        assertNull(list.activeId)
    }

    @Test
    fun volumeIsClampedAndRounded() {
        val list = parseDeviceList("""{"devices":[{"device_id":"a","volume":79.6},{"device_id":"b","volume":140}]}""") { id, _ -> id }
        assertEquals(listOf(80, 100), list.devices.map { it.volume })
    }

    // ------------------------------------------------------------ commands and volume

    @Test
    fun shuffleAndRepeatCommands() {
        val pc = dev("pc")
        val shuffle = commandBody(pc, PartyAction.SHUFFLE, null, null, emptyList(), 0, on = true)
        assertTrue(shuffle["on"]!!.jsonPrimitive.boolean)
        val repeat = commandBody(pc, PartyAction.REPEAT, null, null, emptyList(), 0, repeatMode = 1)
        assertEquals("one", repeat["mode"]!!.jsonPrimitive.content)
        assertEquals(listOf("off", "one", "all"), (0..2).map(::repeatWord))
        assertEquals(listOf(0, 1, 2, null), listOf("off", "one", "all", "weird").map(::repeatFromWord))
        assertEquals(listOf(1, 2, 0), (0..2).map(::nextRepeat))
    }

    @Test
    fun volumeKeysStepTheRemoteDevice() {
        assertEquals(55, stepVolume(50, 5))
        assertEquals(100, stepVolume(98, 5))
        assertEquals(0, stepVolume(3, -5))
        // Unknown volume: don't guess (starting from 0 would make it near silent).
        assertNull(stepVolume(null, 5))
    }

    @Test
    fun volumeMapsBothWaysBetweenStepsAndPercent() {
        for (max in listOf(15, 25, 100)) {
            for (step in 0..max) assertEquals(step, volumeStep(volumePercent(step, max), max))
        }
        assertEquals(12, volumeStep(80, 15))
        assertEquals(80, volumePercent(12, 15))
    }
}
