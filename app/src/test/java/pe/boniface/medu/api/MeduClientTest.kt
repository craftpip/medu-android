package pe.boniface.medu.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.PlaylistActivity
import pe.boniface.medu.data.Rating

class MeduClientTest {
    private val server = MockWebServer().apply { start() }

    @After fun stop() = server.shutdown()

    @Test
    fun probeAnswersWithoutSigningIn() = runBlocking {
        server.answer(mapOf("GET /backend/v1/ready" to { json("""{"status":"ready"}""") }))
        assertEquals(true, MeduClient(requests(server)).meduProbe())
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun probeIsFalseForPlainJellyfin() = runBlocking {
        server.answer(emptyMap())
        assertEquals(false, MeduClient(requests(server)).meduProbe())
    }

    // Out of signal is not "plain Jellyfin": that answer hid Devices until the app restarted.
    @Test
    fun probeIsUnknownWithoutAnAnswer() = runBlocking {
        val client = MeduClient(requests(server))
        server.shutdown()
        assertNull(client.meduProbe())
    }

    @Test
    fun probeIsUnknownWhileTheBackendIsDown() = runBlocking {
        server.answer(mapOf("GET /backend/v1/ready" to { okhttp3.mockwebserver.MockResponse().setResponseCode(502) }))
        assertNull(MeduClient(requests(server)).meduProbe())
    }

    @Test
    fun similarAsksForTheSessionsLibrary() = runBlocking {
        server.answer(mapOf("GET /backend/v1/tracks/t1/similar" to {
            json("""{"source":"audiomuse","reason":"similar_audio","items":[{"Id":"t2","Name":"Two","Type":"Audio"}]}""")
        }))
        val p = MeduClient(requests(server, libraryId = "lib-a", medu = true)).similar("t1", 25)
        assertEquals(listOf("t2"), p.tracks.map { it.id })
        assertTrue(p.bySound)
        val url = server.takeRequest().requestUrl!!
        assertEquals("lib-a", url.queryParameter("library_id"))
        assertEquals("25", url.queryParameter("limit"))
    }

    @Test
    fun radioStartsAndFeedbackPosts() = runBlocking {
        server.answer(mapOf(
            "POST /backend/v1/radio/sessions" to { json("""{"session_id":"r1"}""") },
            "POST /backend/v1/feedback" to { json("{}") },
        ))
        val api = MeduClient(requests(server, medu = true))
        assertEquals("r1", api.radioStart("seed"))
        api.feedback("t9", Rating.Dislike)
        val rs = server.drain()
        assertTrue(rs[0].body.readUtf8().contains("\"seed_id\":\"seed\""))
        assertEquals("""{"item_id":"t9","rating":"dislike"}""", rs[1].body.readUtf8())
    }

    @Test
    fun liveAudioOnlyOnAMeduServer() = runBlocking {
        server.answer(mapOf("GET /backend/v1/capabilities" to { json("""{"live_audio":{"codecs":["opus"]}}""") }))
        assertFalse(MeduClient(requests(server, medu = false)).liveAudio())
        assertEquals(0, server.requestCount)
        assertTrue(MeduClient(requests(server, medu = true)).liveAudio())
        assertTrue(MeduClient(requests(server)).backendSocketUrl("echo/socket").matches(Regex("ws://.*/backend/v1/echo/socket")))
    }

    @Test
    fun playlistActivityReadsAndPostsTheServersShape() = runBlocking {
        val answer = """{"activity":{"p1":{"last_played":7,"last_updated":3,"etag":"t"}}}"""
        server.answer(mapOf(
            "GET /backend/v1/playlists/activity" to { json(answer) },
            "POST /backend/v1/playlists/activity" to { json(answer) },
        ))
        val api = MeduClient(requests(server, medu = true))
        assertEquals(mapOf("p1" to PlaylistActivity(7, 3, "t")), api.playlistActivity())
        val merged = api.recordPlaylistActivity(mapOf("p1" to PlaylistActivity(lastPlayed = 7)))
        assertEquals(PlaylistActivity(7, 3, "t"), merged["p1"])
        val rs = server.drain()
        assertTrue(rs[0].getHeader("Authorization").orEmpty().contains("Token="))
        assertEquals("""{"activity":{"p1":{"last_played":7,"last_updated":0,"etag":""}}}""", rs[1].body.readUtf8())
    }

    @Test
    fun radiosSyncEveryLibraryAHundredAtATime() = runBlocking {
        server.answer(mapOf("POST /backend/v1/radios" to {
            json("""{"radios":[{"key":"vibe:jazz","library_id":"la","last_played":5},{"key":"vibe:jazz","library_id":"lb","last_played":4}]}""")
        }))
        val mine = (0 until 150).map { pe.boniface.medu.data.SavedStation(key = "vibe:q$it", libraryId = if (it % 2 == 0) "la" else "", lastPlayed = 10L + it) }
        val merged = MeduClient(requests(server, libraryId = "la", medu = true)).recordRadios(mine)
        val sent = server.drain()
        assertEquals(2, sent.size)
        // The full list both ways: never ?library_id, whatever is selected.
        assertTrue(sent.all { it.requestUrl!!.queryParameter("library_id") == null })
        assertEquals(listOf("la", "lb"), merged.map { it.libraryId })
    }
}
