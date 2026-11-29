package pe.boniface.medu.api

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Http
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.SessionBackend

/** Playlists per library (MĒDU Server's playlist -> library map) and where songs are. */
class SessionBackendTest {
    private val server = MockWebServer().apply { start() }

    @After fun stop() = server.shutdown()

    @org.junit.Before fun forget() = JellyfinClient.forgetPlaced()

    private fun backend(libraryId: String?, medu: Boolean) = SessionBackend.of(sessionOn(server, libraryId, medu), Http())

    private val playlists = mapOf(
        "GET /Items" to {
            json("""{"Items":[{"Id":"pa","Name":"A list","Type":"Playlist"},{"Id":"pb","Name":"B list","Type":"Playlist"},{"Id":"pall","Name":"All list","Type":"Playlist"},{"Id":"pnew","Name":"New","Type":"Playlist"}],"TotalRecordCount":4}""")
        },
        "GET /backend/v1/playlists/libraries" to {
            json("""{"libraries":{"pa":"LIB-A","pb":"lib-b","pall":""}}""")
        },
    )

    @Test
    fun aSelectedLibraryShowsItsPlaylistsAndNewOnes() = runBlocking {
        server.answer(playlists)
        val shown = backend("lib-a", medu = true).playlists()
        // Ids compare lower-cased without dashes; one not placed yet shows.
        assertEquals(listOf("pa", "pnew"), shown.map { it.id })
    }

    @Test
    fun allLibrariesShowsEveryPlaylistWithoutAsking() = runBlocking {
        server.answer(playlists)
        assertEquals(4, backend(null, medu = true).playlists().size)
        assertTrue(server.drain().none { it.requestUrl!!.encodedPath.startsWith("/backend") })
    }

    @Test
    fun plainJellyfinAndAServerThatCantSayShowEveryPlaylist() = runBlocking {
        server.answer(playlists)
        assertEquals(4, backend("lib-a", medu = false).playlists().size)
        server.answer(playlists - "GET /backend/v1/playlists/libraries")
        assertEquals(4, backend("lib-a", medu = true).playlists().size)
    }

    @Test
    fun searchAndFavoritesPlaylistsAreScopedToo() = runBlocking {
        server.answer(playlists + ("GET /Artists" to { json("""{"Items":[]}""") }))
        val b = backend("lib-b", medu = true)
        assertEquals(listOf("pb", "pnew"), b.search("list").playlists.map { it.id })
        assertEquals(listOf("pb", "pnew"), b.favorites().playlists.map { it.id })
    }

    @Test
    fun aNewPlaylistIsClaimedForTheSelectedLibrary() = runBlocking {
        server.answer(mapOf(
            "POST /Playlists" to { json("""{"Id":"p9"}""") },
            "POST /backend/v1/playlists/activity" to { json("""{"activity":{}}""") },
        ))
        assertEquals("p9", backend("lib-a", medu = true).createPlaylist("Mine", listOf("t1")))
        backend(null, medu = true).createPlaylist("Everything", listOf("t1"))
        val claims = server.drain().filter { it.requestUrl!!.encodedPath == "/backend/v1/playlists/activity" }
            .map { Net.json.parseToJsonElement(it.body.readUtf8()).jsonObject.toString() }
        assertEquals(listOf("""{"activity":{"p9":{"library_id":"lib-a"}}}""", """{"activity":{"p9":{"library_id":""}}}"""), claims)
    }

    @Test
    fun plainJellyfinMakesPlaylistsWithoutAClaim() = runBlocking {
        server.answer(mapOf("POST /Playlists" to { json("""{"Id":"p9"}""") }))
        backend("lib-a", medu = false).createPlaylist("Mine", listOf("t1"))
        assertTrue(server.drain().none { it.requestUrl!!.encodedPath.startsWith("/backend") })
    }

    @Test
    fun songsArePlacedByTheServerThenByTheirAncestors() = runBlocking {
        server.answer(jellyfinWithTwoLibraries() + ("POST /backend/v1/tracks/libraries" to { json("""{"libraries":{"ta1":"la"}}""") }))
        assertEquals(mapOf("ta1" to "la", "tb1" to "lb"), backend(null, medu = true).placeTracks(listOf("ta1", "tb1")))
        val sent = server.drain()
        assertEquals("""{"ids":["ta1","tb1"]}""", sent.first { it.requestUrl!!.encodedPath == "/backend/v1/tracks/libraries" }.body.readUtf8())
        // Only the song the server didn't know was looked up in Jellyfin.
        assertEquals(listOf("/Items/tb1/Ancestors"), sent.map { it.requestUrl!!.encodedPath }.filter { it.endsWith("/Ancestors") })
    }

    @Test
    fun instantMixWithAMeduServerKeepsTheLibrarysSongsByTheServersTable() = runBlocking {
        server.answer(jellyfinWithTwoLibraries() + ("POST /backend/v1/tracks/libraries" to {
            json("""{"libraries":{"ta1":"LA","tb1":"lb","ta2":"la"}}""")
        }))
        assertEquals(listOf("ta1", "ta2"), backend("la", medu = true).instantMix("s1").map { it.id })
        assertTrue(server.drain().none { it.requestUrl!!.encodedPath.endsWith("/Ancestors") })
    }

    @Test
    fun instantMixOnPlainJellyfinKeepsTheLibrarysSongsByTheirAncestors() = runBlocking {
        server.answer(jellyfinWithTwoLibraries(mix = listOf("tb1", "ta2", "ta1")))
        assertEquals(listOf("tb1"), backend("lb", medu = false).instantMix("s1").map { it.id })
        assertTrue(server.drain().none { it.requestUrl!!.encodedPath.startsWith("/backend") })
    }

    @Test
    fun instantMixUnderAllLibrariesKeepsEverySong() = runBlocking {
        server.answer(jellyfinWithTwoLibraries())
        assertEquals(listOf("ta1", "tb1", "ta2"), backend(null, medu = true).instantMix("s1").map { it.id })
        assertEquals(1, server.drain().size)
    }
}
