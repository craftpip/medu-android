package pe.boniface.medu.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.JfItem

class ArtistPageTest {
    private val server = MockWebServer().apply { start() }

    @After fun stop() = server.shutdown()

    private fun song(id: String, album: String?, albumId: String?, disc: Int? = null, index: Int? = null, year: Int? = null) =
        JfItem(id = id, name = id, type = "Audio", album = album, albumId = albumId, disc = disc, index = index, year = year)

    @Test
    fun songsGoNewestAlbumFirstThenDiscAndTrack() {
        val items = listOf(
            song("old-2", "Old", "a-old", 1, 2),
            song("new-d2-1", "New", "a-new", 2, 1),
            song("new-d1-2", "New", "a-new", 1, 2),
            song("loose", null, null, year = null),
            song("old-1", "Old", "a-old", 1, 1),
            song("new-d1-1", "New", "a-new", 1, 1),
            // An appearance on someone else's album: only the song knows its year.
            song("guest", "Compilation", "a-comp", 1, 7, year = 2015),
        )
        val order = artistTrackOrder(items, mapOf("a-new" to 2020, "a-old" to 2001)).map { it.id }
        assertEquals(listOf("new-d1-1", "new-d1-2", "new-d2-1", "guest", "old-1", "old-2", "loose"), order)
    }

    @Test
    fun albumsOfTheSameYearStayTogether() {
        val items = listOf(song("b1", "B", "b", 1, 1), song("a2", "A", "a", 1, 2), song("b2", "B", "b", 1, 2), song("a1", "A", "a", 1, 1))
        assertEquals(listOf("a1", "a2", "b1", "b2"), artistTrackOrder(items, mapOf("a" to 2010, "b" to 2010)).map { it.id })
    }

    @Test
    fun albumsGoNewestFirstOnceEach() {
        fun album(id: String, year: Int?) = JfItem(id = id, name = id, type = "MusicAlbum", year = year)
        val order = artistAlbumOrder(listOf(album("b", 2001), album("x", null), album("c", 2020), album("a", 2001), album("c", 2020)))
        assertEquals(listOf("c", "a", "b", "x"), order.map { it.id })
    }

    @Test
    fun artistFetchesEverySongPage() = runBlocking {
        val total = JellyfinClient.PAGE + 234
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when {
                    url.encodedPath == "/Items/ar1" -> json("""{"Id":"ar1","Name":"Artist","Type":"MusicArtist"}""")
                    url.queryParameter("IncludeItemTypes") == "MusicAlbum" && url.queryParameter("Ids") == "al2" ->
                        json("""{"Items":[{"Id":"al2","Name":"Guest Spot","Type":"MusicAlbum","ProductionYear":2005}],"TotalRecordCount":1}""")
                    url.queryParameter("IncludeItemTypes") == "MusicAlbum" ->
                        json("""{"Items":[{"Id":"al1","Name":"One","Type":"MusicAlbum","ProductionYear":1999}],"TotalRecordCount":1}""")
                    url.queryParameter("IncludeItemTypes") == "Audio" -> {
                        val start = url.queryParameter("StartIndex")!!.toInt()
                        val n = minOf(url.queryParameter("Limit")!!.toInt(), total - start)
                        val items = (start until start + n).joinToString(",") {
                            """{"Id":"t$it","Name":"T$it","Type":"Audio","AlbumId":"${if (it == 0) "al2" else "al1"}","Album":"${if (it == 0) "Guest Spot" else "One"}","IndexNumber":$it}"""
                        }
                        json("""{"Items":[$items],"TotalRecordCount":$total}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val page = JellyfinClient(requests(server, libraryId = "lib")).artist("ar1")
        assertEquals(total, page.tracks.size)
        assertEquals((0 until total).map { "t$it" }, page.tracks.map { it.id })
        // The album of a guest appearance joins the row, newest first.
        assertEquals(listOf("Guest Spot", "One"), page.albums.map { it.title })
        val all = server.drain()
        val songRequests = all.filter { it.requestUrl!!.queryParameter("IncludeItemTypes") == "Audio" }
        assertEquals(2, songRequests.size)
        // With a library selected the artist page is only that library's songs and albums.
        assertTrue(all.filter { it.requestUrl!!.encodedPath == "/Items" }.all { it.requestUrl!!.queryParameter("ParentId") == "lib" })
        assertTrue(songRequests.all { it.requestUrl!!.queryParameter("ArtistIds") == "ar1" && it.requestUrl!!.queryParameter("Recursive") == "true" })
    }
}
