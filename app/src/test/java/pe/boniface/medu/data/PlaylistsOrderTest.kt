package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistsOrderTest {
    // In the server's A–Z order.
    private val lists = listOf(
        Media("a", MediaKind.Playlist, "A", createdAt = 3),
        Media("b", MediaKind.Playlist, "B", createdAt = 1, lastPlayedAt = 20),
        Media("c", MediaKind.Playlist, "C", createdAt = 2),
        Media("d", MediaKind.Playlist, "D"),
    )
    private val activity = mapOf("c" to PlaylistActivity(lastPlayed = 30))
    private fun ids(sort: String, desc: Boolean) = orderPlaylists(lists, activity, sort, desc).map { it.id }

    @Test fun aToZKeepsOrReversesTheServerOrder() {
        assertEquals(listOf("a", "b", "c", "d"), ids("name", false))
        assertEquals(listOf("d", "c", "b", "a"), ids("name", true))
    }

    @Test fun recentlyPlayedMergesLocalActivityAndPutsNeverPlayedLast() {
        assertEquals(listOf("c", "b", "a", "d"), ids("played", true))
        assertEquals(listOf("b", "c", "a", "d"), ids("played", false))
    }

    @Test fun recentlyAddedSortsByCreationDate() {
        assertEquals(listOf("a", "c", "b", "d"), ids("added", true))
        assertEquals(listOf("b", "c", "a", "d"), ids("added", false))
    }

    @Test fun albumsSortByTheirLastPlayedTrackAndDateAdded() {
        val albums = listOf(
            Media("a", MediaKind.Album, "A", createdAt = 3),
            Media("b", MediaKind.Album, "B", createdAt = 1),
            Media("c", MediaKind.Album, "C"),
        )
        val played = mapOf("b" to 5L, "c" to 9L)
        fun ids(sort: String, desc: Boolean) = orderAlbums(albums, played, sort, desc).map { it.id }
        assertEquals(listOf("c", "b", "a"), ids("played", true))
        assertEquals(listOf("b", "c", "a"), ids("played", false))
        assertEquals(listOf("a", "b", "c"), ids("added", true))
        assertEquals(listOf("c", "b", "a"), ids("name", true))
    }
}
