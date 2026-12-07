package pe.boniface.medu.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.PartyAction

class ConnectApiTest {
    private val server = MockWebServer().apply { start() }

    @After fun stop() = server.shutdown()

    private fun device(id: String, session: String? = "s-$id") =
        Device(id, session, id, "MEDU", online = true, controllable = true, current = false, lastSeen = null, playing = null, resume = null, volume = null, muted = false)

    @Test
    fun meduListsDevicesWithCovers() = runBlocking {
        server.answer(mapOf("GET /backend/v1/devices" to {
            json("""{"devices":[{"device_id":"pc","session_id":"s2","name":"PC","client":"MEDU","online":true,"controllable":true,"current":false,
              "now_playing":{"track":{"id":"t2","name":"Song","image_id":"al1","image_tag":"tg"},"paused":false,"position_seconds":1}}],
              "active_device_id":"pc"}""")
        }))
        val list = MeduConnect(requests(server, medu = true)).deviceList()
        assertEquals("pc", list.activeId)
        val art = list.devices.single().playing!!.track.imageUrl!!
        assertTrue(art, art.contains("/Items/al1/Images/Primary") && art.contains("tag=tg"))
    }

    @Test
    fun meduTransferAndCommandBodies() = runBlocking {
        server.answer(mapOf(
            "POST /backend/v1/devices/transfer" to { json("{}") },
            "POST /backend/v1/devices/command" to { json("{}") },
        ))
        val api = MeduConnect(requests(server, medu = true))
        api.transfer(device("phone"), device("pc"))
        api.command(device("pc"), PartyAction.SEEK, positionMs = 61_500)
        val rs = server.drain()
        assertEquals("""{"to":"phone","from":"pc"}""", rs[0].body.readUtf8())
        assertEquals("""{"device_id":"pc","action":"seek","position_seconds":61.5}""", rs[1].body.readUtf8())
    }

    @Test
    fun meduMovesAStationAsAStation() = runBlocking {
        server.answer(mapOf(
            "POST /backend/v1/devices/transfer" to { json("""{"from":"pc","to":"phone","item_id":"s1","station_id":"fm1","position_seconds":0.0,"queue_length":0}""") },
            "POST /backend/v1/devices/command" to { json("", 204) },
        ))
        val api = MeduConnect(requests(server, medu = true))
        assertEquals(pe.boniface.medu.data.Moved("fm1"), api.moveTo(device("phone"), device("pc")))
        api.tune(device("pc"), "fm1")
        val rs = server.drain()
        assertEquals("""{"device_id":"pc","action":"tune","station_id":"fm1"}""", rs[1].body.readUtf8())
    }

    @Test
    fun meduQueue() = runBlocking {
        server.answer(mapOf("GET /backend/v1/devices/pc/queue" to {
            json("""{"device_id":"pc","index":1,"items":[{"Id":"a","Name":"A","Type":"Audio"},{"Id":"","Name":"gap"},{"Id":"b","Name":"B","Type":"Audio"}]}""")
        }))
        val q = MeduConnect(requests(server, medu = true)).deviceQueue(device("pc"))
        assertEquals(1, q.index)
        assertEquals(listOf("a", "b"), q.tracks.map { it.id })
        assertEquals("100", server.takeRequest().requestUrl!!.queryParameter("limit"))
    }

    @Test
    fun jellyfinUsesSessionCommands() = runBlocking {
        server.answer(mapOf(
            "POST /Sessions/s-pc/Playing/Pause" to { json("", 204) },
            "POST /Sessions/s-pc/Playing" to { json("", 204) },
            "POST /Sessions/s-pc/Command" to { json("", 204) },
        ))
        val api = JellyfinConnect(requests(server))
        assertNull(api.devicesSocketUrl())
        assertNull(api.deviceQueue(device("pc")))
        api.command(device("pc"), PartyAction.PAUSE)
        api.command(device("pc"), PartyAction.PLAY, positionMs = 2_000, itemIds = listOf("a", "b"), startIndex = 1)
        api.command(device("pc"), PartyAction.VOLUME, volume = 30)
        val rs = server.drain()
        assertEquals(3, rs.size)
        val play = rs[1].requestUrl!!
        assertEquals("PlayNow", play.queryParameter("playCommand"))
        assertEquals("a,b", play.queryParameter("itemIds"))
        assertEquals("20000000", play.queryParameter("startPositionTicks"))
        assertTrue(rs[2].body.readUtf8().contains("\"SetVolume\""))
    }
}
