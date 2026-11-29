package pe.boniface.medu.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinClientTest {
    private val server = MockWebServer().apply { start() }

    @After fun stop() = server.shutdown()

    @org.junit.Before fun forget() = JellyfinClient.forgetPlaced()

    @Test
    fun albumsAreScopedToTheLibraryAndSigned() = runBlocking {
        server.answer(mapOf("GET /Items" to {
            json("""{"Items":[{"Id":"al1","Name":"Discovery","Type":"MusicAlbum","AlbumArtist":"Daft Punk","ImageTags":{"Primary":"tg"}}],"TotalRecordCount":1}""")
        }))
        val albums = JellyfinClient(requests(server, libraryId = "lib-a")).albums()
        assertEquals(listOf("Discovery"), albums.map { it.title })
        assertEquals("Daft Punk", albums[0].subtitle)
        assertTrue(albums[0].imageUrl!!.contains("/Items/al1/Images/Primary"))
        val r = server.takeRequest()
        assertEquals("lib-a", r.requestUrl!!.queryParameter("ParentId"))
        assertEquals("u1", r.requestUrl!!.queryParameter("userId"))
        val auth = r.getHeader("Authorization")!!
        assertTrue(auth, "Token=\"tok\"" in auth && "Device=\"Test Phone\"" in auth)
    }

    // Playlists live outside the music libraries: Jellyfin can't scope them by ParentId (it would
    // find none). SessionBackend scopes them by the MĒDU Server's map (SessionBackendTest).
    @Test
    fun playlistsAreNotAskedByParentId() = runBlocking {
        server.answer(mapOf("GET /Items" to { json("""{"Items":[],"TotalRecordCount":0}""") }))
        JellyfinClient(requests(server, libraryId = "lib-a")).playlists()
        assertNull(server.takeRequest().requestUrl!!.queryParameter("ParentId"))
    }

    @Test
    fun instantMixIsJellyfinsOwn() = runBlocking {
        server.answer(mapOf("GET /Items/s1/InstantMix" to { json("""{"Items":[{"Id":"m1","Type":"Audio"},{"Id":"m2","Type":"Audio"}]}""") }))
        assertEquals(listOf("m1", "m2"), JellyfinClient(requests(server, libraryId = "lib-a")).instantMix("s1").map { it.id })
        assertEquals(1, server.drain().size)
    }

    @Test
    fun libraryOfReadsEachItemsCollectionFolder() = runBlocking {
        server.answer(jellyfinWithTwoLibraries())
        val api = JellyfinClient(requests(server, libraryId = "la"))
        assertEquals(mapOf("ta1" to "la", "tb1" to "lb"), api.libraryOf(listOf("ta1", "tb1", "gone")))
        val asked = server.drain().map { it.requestUrl!! }
        assertTrue(asked.all { it.encodedPath.endsWith("/Ancestors") && it.queryParameter("userId") == "u1" })
        // Asked once per item: placed ones come from memory the next time.
        assertEquals(mapOf("ta1" to "la"), api.libraryOf(listOf("ta1")))
        assertTrue(server.drain().isEmpty())
    }

    @Test
    fun tracksByIdKeepTheAskedOrder() = runBlocking {
        server.answer(mapOf("GET /Items" to {
            json("""{"Items":[{"Id":"b","Name":"B","Type":"Audio"},{"Id":"a","Name":"A","Type":"Audio","Artists":["X"],"RunTimeTicks":1200000000}]}""")
        }))
        val t = JellyfinClient(requests(server)).tracksById(listOf("a", "missing", "b"))
        assertEquals(listOf("a", "b"), t.map { it.id })
        assertEquals("X", t[0].artist)
        assertEquals(120_000, t[0].durationMs)
        assertEquals("a,missing,b", server.takeRequest().requestUrl!!.queryParameter("Ids"))
    }

    @Test
    fun favoritesAndReportsSendTheRightRequests() = runBlocking {
        server.answer(mapOf(
            "POST /UserFavoriteItems/t1" to { json("{}") },
            "DELETE /UserFavoriteItems/t1" to { json("{}") },
            "POST /Sessions/Playing/Progress" to { json("", 204) },
        ))
        val api = JellyfinClient(requests(server))
        api.setFavorite("t1", true)
        api.setFavorite("t1", false)
        api.reportProgress("t1", 61_000, paused = true)
        val rs = server.drain()
        assertEquals(listOf("POST", "DELETE", "POST"), rs.map { it.method })
        val body = rs[2].body.readUtf8()
        assertTrue(body, "\"ItemId\":\"t1\"" in body && "\"IsPaused\":true" in body)
    }

    @Test
    fun addressesBelongToTheSession() {
        val api = JellyfinClient(requests(server))
        val stream = api.streamUrl("t1", 192_000)
        assertTrue(stream, stream.contains("/Audio/t1/universal") && "deviceId=dev" in stream && "maxStreamingBitrate=192000" in stream)
        assertTrue(api.socketUrl().startsWith("ws://"))
        assertTrue(api.socketUrl().endsWith("/socket"))
        assertTrue(api.authFor(stream)!!.contains("Token=\"tok\""))
        assertNull(api.authFor("https://elsewhere.example/x.jpg"))
    }
}
