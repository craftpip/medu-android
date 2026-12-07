package pe.boniface.medu.data

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.connect.JfPlayState
import pe.boniface.medu.connect.JfQueueEntry
import pe.boniface.medu.connect.JfSession
import pe.boniface.medu.connect.sessionDevices
import pe.boniface.medu.connect.remoteView
import pe.boniface.medu.connect.sessionQueue
import pe.boniface.medu.player.RemoteCommand
import pe.boniface.medu.player.parseRemote
import pe.boniface.medu.player.reconnectDelay
import pe.boniface.medu.ui.liveLabel
import pe.boniface.medu.ui.stationUi

class PartyTest {
    // ------------------------------------------------------------ socket messages

    @Test
    fun parsesPlayCommands() {
        val c = parseRemote("""{"MessageType":"Play","Data":{"ItemIds":["a","b","c"],"StartIndex":1,"StartPositionTicks":376158601,"PlayCommand":"PlayNow"}}""")
        assertEquals(RemoteCommand.Play(listOf("a", "b", "c"), 1, 37_615, "PlayNow"), c)
        val next = parseRemote("""{"MessageType":"Play","Data":{"ItemIds":["x"],"PlayCommand":"PlayNext"}}""")
        assertEquals(RemoteCommand.Play(listOf("x"), 0, 0, "PlayNext"), next)
    }

    @Test
    fun parsesPlaystateAndGeneralCommands() {
        assertEquals(RemoteCommand.Playstate("Seek", 30_000), parseRemote("""{"MessageType":"Playstate","Data":{"Command":"Seek","SeekPositionTicks":300000000}}"""))
        assertEquals(RemoteCommand.Playstate("PlayPause", null), parseRemote("""{"MessageType":"Playstate","Data":{"Command":"PlayPause"}}"""))
        assertEquals(RemoteCommand.SetVolume(82), parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"SetVolume","Arguments":{"Volume":"82"}}}"""))
        assertEquals(RemoteCommand.Volume("ToggleMute"), parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"ToggleMute","Arguments":{}}}"""))
        assertEquals(RemoteCommand.SetRepeat(2), parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"SetRepeatMode","Arguments":{"RepeatMode":"RepeatAll"}}}"""))
        assertEquals(RemoteCommand.SetShuffle(true), parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"SetShuffleQueue","Arguments":{"ShuffleMode":"Shuffle"}}}"""))
        assertEquals(RemoteCommand.Message("Hi: there"), parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"DisplayMessage","Arguments":{"Header":"Hi","Text":"there"}}}"""))
        assertEquals(RemoteCommand.KeepAlive(60), parseRemote("""{"MessageType":"ForceKeepAlive","Data":60}"""))
    }

    @Test
    fun ignoresUnknownMessages() {
        assertNull(parseRemote("""{"MessageType":"UserDataChanged","Data":{}}"""))
        assertNull(parseRemote("""{"MessageType":"GeneralCommand","Data":{"Name":"GoHome"}}"""))
        assertNull(parseRemote("""{"MessageType":"Play","Data":{"ItemIds":[]}}"""))
        assertNull(parseRemote("not json"))
    }

    @Test
    fun reconnectBacksOff() {
        assertEquals(listOf(1L, 2L, 5L, 15L, 30L, 30L), (0..5).map(::reconnectDelay))
    }

    // ------------------------------------------------------------ reports

    @Test
    fun reportCarriesStateAndQueue() {
        val b = reportBody("t2", 12_000, false, PlayState(60, false, 2, true, listOf("t1", "t2", "t3"), 1))
        assertEquals(120_000_000L, b["PositionTicks"]!!.jsonPrimitive.content.toLong())
        assertEquals(60, b["VolumeLevel"]!!.jsonPrimitive.int)
        assertEquals("RepeatAll", b["RepeatMode"]!!.jsonPrimitive.content)
        assertEquals("Shuffle", b["ShuffleMode"]!!.jsonPrimitive.content)
        val q = b["NowPlayingQueue"]!!.jsonArray.map { it.jsonObject["Id"]!!.jsonPrimitive.content }
        assertEquals(listOf("t1", "t2", "t3"), q)
        assertEquals("q1", b["PlaylistItemId"]!!.jsonPrimitive.content)
        assertFalse("ShuffleMode" in reportBody("t", 0, true, null))
    }

    @Test
    fun reportNamesTheStationTunedTo() {
        val queue = listOf("s1", "s2")
        val live = reportBody("s1", 30_000, false, PlayState(50, false, 0, false, queue, 0, TunedStation("st1", "Midnight FM", "98.3")))
        assertEquals("""{"Id":"st1","Name":"Midnight FM","Frequency":"98.3"}""", live["MeduFm"].toString())
        // The rest of the report is as for any song.
        assertEquals("s1", live["ItemId"]!!.jsonPrimitive.content)
        assertEquals("q0", live["PlaylistItemId"]!!.jsonPrimitive.content)
        // A station without a frequency still says so, with an empty one.
        val bare = reportBody("s1", 0, true, PlayState(50, false, 0, false, queue, 0, TunedStation("st2", "Lo-fi", "")))
        assertEquals("""{"Id":"st2","Name":"Lo-fi","Frequency":""}""", bare["MeduFm"].toString())
        // Not tuned in: no MeduFm at all.
        assertFalse("MeduFm" in reportBody("t1", 0, false, PlayState(50, false, 0, false, queue, 0)))
        assertFalse("MeduFm" in reportBody("t1", 0, false, null))
    }

    @Test
    fun reportQueueIsCappedAroundTheCurrentTrack() {
        val queue = (0 until 2000).map { "t$it" }
        val b = reportBody("t1500", 0, false, PlayState(50, false, 0, false, queue, 1500))
        val entries = b["NowPlayingQueue"]!!.jsonArray
        assertEquals(REPORT_QUEUE_LIMIT, entries.size)
        val ids = entries.map { it.jsonObject["PlaylistItemId"]!!.jsonPrimitive.content }
        assertTrue("q1500" in ids)
        assertEquals("q1250", ids.first())
        // Near the end the window still holds 500 entries.
        val end = reportBody("t1999", 0, false, PlayState(50, false, 0, false, queue, 1999))["NowPlayingQueue"]!!.jsonArray
        assertEquals(REPORT_QUEUE_LIMIT, end.size)
        assertEquals("q1999", end.last().jsonObject["PlaylistItemId"]!!.jsonPrimitive.content)
    }

    @Test
    fun volumeMapsBetweenStepsAndPercent() {
        assertEquals(60, volumePercent(9, 15))
        assertEquals(100, volumePercent(15, 15))
        assertEquals(0, volumePercent(0, 15))
        assertEquals(9, volumeStep(60, 15))
        assertEquals(15, volumeStep(120, 15))
        assertEquals(0, volumeStep(-5, 15))
        for (s in 0..15) assertEquals(s, volumeStep(volumePercent(s, 15), 15))
    }

    // ------------------------------------------------------------ controlling other devices

    @Test
    fun positionMovesOnWhilePlaying() {
        assertEquals(15_000, extrapolate(10_000, false, 1_000, 6_000, 200_000))
        assertEquals(10_000, extrapolate(10_000, true, 1_000, 6_000, 200_000))
        assertEquals(12_000, extrapolate(10_000, false, 1_000, 60_000, 12_000))
        assertEquals(10_000, extrapolate(10_000, false, 5_000, 1_000, 0))
    }

    @Test
    fun playWindowKeepsTheStartInside() {
        assertEquals(listOf("a", "b") to 1, playWindow(listOf("a", "b"), 1))
        val ids = (0 until 500).map { "t$it" }
        val (w, i) = playWindow(ids, 300)
        assertEquals(PartyAction.MAX_IDS, w.size)
        assertEquals("t300", w[i])
        val (w2, i2) = playWindow(ids, 499)
        assertEquals("t499", w2[i2])
        assertEquals(PartyAction.MAX_IDS, w2.size)
    }

    @Test
    fun parsesTheServersDeviceList() {
        val json = """{"devices":[
          {"device_id":"me","session_id":"s1","name":"Pixel","client":"MEDU Android","online":true,"controllable":true,"current":true,
           "now_playing":null,"resume":{"track":{"id":"t1","name":"Kesariya","artists":["Arijit Singh"],"image_id":"al1","duration_seconds":240},"position_seconds":12.5,"queue_length":3,"updated":1},
           "volume":40,"muted":false,"last_seen":100},
          {"device_id":"pc","session_id":"s2","name":"Living-room PC","client":"MEDU","online":true,"controllable":true,"current":false,
           "now_playing":{"track":{"id":"t2","name":"Tum Hi Ho","artists":["Arijit Singh","X"],"album":"Aashiqui 2","duration_seconds":262.5},"paused":false,"position_seconds":61,"queue_length":20},
           "volume":70,"muted":true,"last_seen":200},
          {"device_id":"","name":"broken"}
        ],"exclusive_playback":true}"""
        val d = parseDevices(json) { id, _ -> "img/$id" }
        assertEquals(2, d.size)
        assertTrue(d[0].current)
        assertNull(d[0].playing)
        assertEquals("Kesariya", d[0].resume!!.track.title)
        assertEquals(12_500, d[0].resume!!.positionMs)
        assertEquals("img/al1", d[0].resume!!.track.imageUrl)
        assertEquals(DeviceKind.Phone, d[0].kind)
        val pc = d[1]
        assertEquals("Tum Hi Ho", pc.playing!!.track.title)
        assertEquals("Arijit Singh, X", pc.playing!!.track.artist)
        assertEquals(262_500, pc.playing!!.track.durationMs)
        assertEquals("img/t2", pc.playing!!.track.imageUrl)
        assertEquals(61_000, pc.playing!!.positionMs)
        assertEquals(70, pc.volume)
        assertTrue(pc.muted)
        assertEquals(DeviceKind.Computer, pc.kind)
    }

    @Test
    fun parsesTheStationADeviceIsTunedTo() {
        fun device(id: String, nowPlaying: String) = """{"device_id":"$id","name":"$id","client":"MEDU","online":true,"controllable":true,"now_playing":$nowPlaying}"""
        val song = """"track":{"id":"t1","name":"Song","duration_seconds":200},"paused":false,"position_seconds":10"""
        val json = """{"devices":[
          ${device("fm", """{$song,"fm":{"id":"st1","name":"Midnight FM","frequency":"98.3"}}""")},
          ${device("bare", """{$song,"fm":{"id":"st2","name":"Lo-fi"}}""")},
          ${device("null", """{$song,"fm":null}""")},
          ${device("old", "{$song}")}
        ]}"""
        val d = parseDevices(json) { id, _ -> "img/$id" }.associateBy { it.id }
        assertEquals(TunedStation("st1", "Midnight FM", "98.3"), d["fm"]!!.playing!!.fm)
        // The song on air is still the track.
        assertEquals("Song", d["fm"]!!.playing!!.track.title)
        assertEquals(TunedStation("st2", "Lo-fi", ""), d["bare"]!!.playing!!.fm)
        assertNull(d["null"]!!.playing!!.fm)
        // Older servers don't send it.
        assertNull(d["old"]!!.playing!!.fm)
        assertEquals("Song", d["old"]!!.playing!!.track.title)
        // The devices socket carries the same.
        val pushed = parseDevicesMessage("""{"type":"devices",${json.trim().removePrefix("{")}""") { id, _ -> id }!!
        assertEquals("st1", pushed.byId("fm")!!.playing!!.fm!!.id)
        assertNull(pushed.byId("old")!!.playing!!.fm)
    }

    @Test
    fun aDeviceOnAStationShowsLive() {
        val st = TunedStation("st1", "Midnight FM", "98.3")
        val t = Track("t1", "Song", durationMs = 200_000)
        val pc = Device("pc", "s", "PC", "MEDU", true, true, false, null, DevicePlayback(t, false, 10_000, 5, fm = st), null, 50, false)
        val shown = remoteView(pc, 0, null, null, { it }, 0)
        assertEquals(st, shown.fm)
        // A blank push between its songs keeps it live; an ordinary song doesn't.
        assertEquals(st, remoteView(pc.copy(playing = null), 1_000, shown, null, { it }, 1_000).fm)
        assertNull(remoteView(pc.copy(playing = DevicePlayback(t, false, 0, 5)), 1_000, shown, null, { it }, 1_000).fm)
        // As this phone's own live station looks.
        val ui = stationUi(st)
        assertTrue(ui.live)
        assertEquals("st1", ui.liveId)
        assertEquals("98.3 Midnight FM", ui.name)
        assertEquals(98.3f, ui.mhz, 0.001f)
        assertEquals("98.3 · LIVE", liveLabel(ui.mhz))
        assertFalse(ui.meter || ui.loading)
        val bare = stationUi(TunedStation("st2", "Lo-fi", ""))
        assertEquals("Lo-fi", bare.name)
        assertEquals("LIVE", liveLabel(bare.mhz))
    }

    @Test
    fun commandBodiesMatchTheServer() {
        val pc = Device("pc", "s", "PC", "MEDU", true, true, false, null, null, null, null, false)
        val seek = commandBody(pc, PartyAction.SEEK, 30_500, null, emptyList(), 0)
        assertEquals("""{"device_id":"pc","action":"seek","position_seconds":30.5}""", seek.toString())
        val play = commandBody(pc, PartyAction.PLAY, null, null, listOf("a", "b"), 1)
        assertEquals("""{"device_id":"pc","action":"play","item_ids":["a","b"],"start_index":1}""", play.toString())
        assertEquals("""{"device_id":"pc","action":"volume","volume":100}""", commandBody(pc, PartyAction.VOLUME, null, 130, emptyList(), 0).toString())
        // A station moves as a station: a tune command with its id, and no songs.
        assertEquals(
            """{"device_id":"pc","action":"tune","station_id":"fm1"}""",
            commandBody(pc, PartyAction.TUNE, null, null, emptyList(), 0, stationId = "fm1").toString(),
        )
    }

    @Test
    fun parsesTheTuneRequestForADevice() {
        val json = """{"devices":[
          {"device_id":"phone","name":"Phone","online":true,"controllable":true,"current":true,"now_playing":null,
           "tune":{"station_id":"fm1","request":"abc123","at":1765000000.5}},
          {"device_id":"pc","name":"PC","online":true,"controllable":true,"now_playing":null,"tune":null},
          {"device_id":"old","name":"Old","online":true,"controllable":true}
        ]}"""
        val list = parseDeviceList(json) { id, _ -> id }
        assertEquals(TuneRequest("fm1", "abc123", 1765000000.5), list.me!!.tune)
        assertNull(list.byId("pc")!!.tune)
        assertNull(list.byId("old")!!.tune)
        val pushed = parseDevicesMessage("""{"type":"devices",${json.trim().removePrefix("{")}""") { id, _ -> id }!!
        assertEquals("abc123", pushed.me!!.tune!!.request)
    }

    @Test
    fun plainJellyfinSessionsBecomeDevices() {
        val sessions = listOf(
            JfSession("s1", "me", "Pixel", "MEDU Android", "AA-BB", true),
            JfSession("s2", "pc", "PC", "MEDU", "aabb", true, JfItem(id = "t1", name = "Song"), JfPlayState(600_000_000, true, 30, false),
                listOf(JfQueueEntry("t0", "p0"), JfQueueEntry("t1", "p1")), "p1"),
            JfSession("s3", "other-user", "Theirs", "MEDU", "someone-else", true, JfItem(id = "t9")),
            JfSession("s4", "dash", "Dashboard", "Jellyfin Web", "aabb", false),
        )
        val d = sessionDevices(sessions, "aabb", "me") { Track(it.id, it.name) }
        assertEquals(listOf("me", "pc"), d.map { it.id })
        assertTrue(d[0].current)
        assertEquals(60_000, d[1].playing!!.positionMs)
        assertTrue(d[1].playing!!.paused)
        assertEquals(listOf("t0", "t1") to 1, sessionQueue(sessions[1]))
        assertEquals(listOf("t9") to 0, sessionQueue(sessions[2]))
    }

    @Test
    fun deviceKindsFromClientNames() {
        assertEquals(DeviceKind.Phone, deviceKind("MEDU Android"))
        assertEquals(DeviceKind.Computer, deviceKind("MĒDU"))
        assertEquals(DeviceKind.Web, deviceKind("Jellyfin Web"))
        assertEquals(DeviceKind.Other, deviceKind("Kodi"))
    }
}
