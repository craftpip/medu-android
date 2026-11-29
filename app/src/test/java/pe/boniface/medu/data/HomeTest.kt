package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTest {
    private fun playlist(id: String, created: String? = null, added: String? = null, played: String? = null) = Media(
        id = id, kind = MediaKind.Playlist, title = id,
        createdAt = serverTime(created), mediaAddedAt = serverTime(added), lastPlayedAt = serverTime(played),
    )

    @Test
    fun playlistShelvesMergeServerDatesAndLocalActivity() {
        val items = listOf(
            playlist("a", created = "2026-01-01T00:00:00Z"),
            playlist("b", created = "2026-01-02T00:00:00Z", added = "2026-01-03T00:00:00Z", played = "2026-01-04T00:00:00Z"),
            playlist("c", created = "2026-01-02T00:00:00Z"),
            playlist("unknown"),
        )
        val activity = mapOf(
            "c" to PlaylistActivity(lastPlayed = serverTime("2026-01-05T00:00:00Z"), lastUpdated = serverTime("2026-01-06T00:00:00Z")),
            "deleted" to PlaylistActivity(lastPlayed = Long.MAX_VALUE),
        )
        val (played, updated) = playlistShelves(items, activity)
        assertEquals(listOf("c", "b"), played.map { it.id })
        assertEquals(listOf("c", "b", "a"), updated.map { it.id })
    }

    @Test
    fun playlistActivityMergeKeepsNewestAndUploadsWhatTheServerLacks() {
        val local = mapOf(
            "newer-here" to PlaylistActivity(500, 0, "a"),
            "older-here" to PlaylistActivity(100, 50, "b"),
            "only-here" to PlaylistActivity(0, 70, "c"),
            "etag-only" to PlaylistActivity(0, 0, "d"),
            "same" to PlaylistActivity(10, 10, "e"),
        )
        val remote = mapOf(
            "newer-here" to PlaylistActivity(400, 30, "x"),
            "older-here" to PlaylistActivity(300, 60, "y"),
            "only-there" to PlaylistActivity(900, 0, "z"),
            "same" to PlaylistActivity(10, 10, "e"),
        )
        val (merged, upload) = mergePlaylistActivity(local, remote)
        assertEquals(setOf("newer-here", "only-here"), upload.keys)
        assertEquals(PlaylistActivity(500, 0, "a"), upload["newer-here"])
        assertEquals(PlaylistActivity(500, 30, "a"), merged["newer-here"])
        assertEquals("an older device never wins", PlaylistActivity(300, 60, "b"), merged["older-here"])
        assertEquals(PlaylistActivity(900, 0, "z"), merged["only-there"])
        assertEquals(PlaylistActivity(0, 0, "d"), merged["etag-only"])
        // Once the server has the merged values there is nothing left to send.
        assertTrue(mergePlaylistActivity(merged, merged).second.isEmpty())
    }

    @Test
    fun firstConnectUploadsThisPhonesHistoryAndTheShelfShowsOtherDevices() {
        val local = mapOf("p1" to PlaylistActivity(lastPlayed = 5))
        val (_, upload) = mergePlaylistActivity(local, emptyMap())
        assertEquals(local, upload)
        val (merged, _) = mergePlaylistActivity(local, mapOf("p2" to PlaylistActivity(lastPlayed = 9)))
        val (played, _) = playlistShelves(listOf(playlist("p1"), playlist("p2")), merged)
        assertEquals(listOf("p2", "p1"), played.map { it.id })
    }

    @Test
    fun serverTimesHandleTimezonesFractionsAndMissingValues() {
        assertEquals(serverTime("2026-01-01T00:00:00Z"), serverTime("2026-01-01T01:00:00+01:00"))
        assertEquals(serverTime("2026-01-01T00:00:00Z"), serverTime("2026-01-01T00:00:00.0000000Z"))
        assertEquals(0L, serverTime("invalid"))
        assertEquals(0L, serverTime(null))
    }

    @Test
    fun homeKeepsSavedOrderAndVisibilityWhenSectionsAreAdded() {
        val saved = listOf(HomeSection("random", false), HomeSection("suggestions"), HomeSection("unknown"), HomeSection("random"))
        val home = normalizeHome(saved)
        assertEquals(HOME_SECTIONS.size, home.size)
        fun at(id: String) = home.indexOfFirst { it.id == id }
        assertEquals(0, at("random"))
        assertFalse(home[0].shown)
        assertTrue(at("random") < at("suggestions"))
        // New sections go after the one they follow by default.
        assertEquals(at("suggestions") + 1, at("recent-radios"))
        assertTrue(home.filter { it.id != "random" }.all { it.shown })
    }

    @Test
    fun oldSettingsGetEveryHomeSectionAndDescendingPlaylists() {
        val s = Net.json.decodeFromString<Settings>("""{"theme":2}""")
        val home = normalizeHome(s.home)
        assertEquals(HOME_SECTIONS.map { it.first }, home.map { it.id })
        assertTrue(home.all { it.shown })
        assertTrue(s.descending("new-playlist"))
        val saved = Net.json.decodeFromString<Settings>(
            Net.json.encodeToString(Settings.serializer(), s.copy(playlistDescending = mapOf("first" to false)))
        )
        assertFalse(saved.descending("first"))
    }

    @Test
    fun playlistOrderPreservesOrReversesTheOriginalSequence() {
        val original = listOf(Track("z", "Zulu"), Track("a", "alpha"), Track("m", "Mango"))
        assertEquals(original, orderPlaylist(original, descending = false))
        assertEquals(original.reversed(), orderPlaylist(original, descending = true))
        assertEquals(original, orderPlaylist(orderPlaylist(original, true), true))
    }
}
