package pe.boniface.medu.data

import kotlinx.serialization.Serializable

/** A playable song, independent of which server it came from. */
@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String = "",
    val artistId: String? = null,
    val album: String = "",
    val albumId: String? = null,
    val durationMs: Long = 0,
    val imageUrl: String? = null,
    val favorite: Boolean = false,
    val number: Int? = null,
    val disc: Int? = null,
    /** Position of this entry inside a playlist, needed to remove it again. */
    val playlistEntryId: String? = null,
    /** Loudness gain from the server's analysis, in dB. */
    val gainDb: Float? = null,
)

enum class MediaKind { Album, Artist, Playlist }

/** An album, artist or playlist shown as a card. */
@Serializable
data class Media(
    val id: String,
    val kind: MediaKind,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String? = null,
    val year: Int? = null,
    val count: Int? = null,
    val favorite: Boolean = false,
    val artistId: String? = null,
    /** Server dates in epoch ms (0 when unknown); used for the playlist shelves on Home. */
    val lastPlayedAt: Long = 0,
    val createdAt: Long = 0,
    val mediaAddedAt: Long = 0,
    /** Changes whenever the server's copy changes. */
    val etag: String? = null,
)

/** An album or playlist with its tracks. */
data class Collection(
    val media: Media,
    val tracks: List<Track>,
    val genres: List<String> = emptyList(),
    val overview: String = "",
) {
    val durationMs: Long get() = tracks.sumOf { it.durationMs }
}

/** An artist with every song they are on ([tracks], in discography order) and their albums. */
data class ArtistPage(val artist: Media, val tracks: List<Track>, val albums: List<Media>, val overview: String = "")

data class HomeSections(
    val suggestions: List<Track> = emptyList(),
    val newReleases: List<Media> = emptyList(),
    val recentlyAdded: List<Media> = emptyList(),
    val tryThis: List<Media> = emptyList(),
    val newArtists: List<Media> = emptyList(),
)

data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<Media> = emptyList(),
    val artists: List<Media> = emptyList(),
    val playlists: List<Media> = emptyList(),
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()
}

data class Favorites(val tracks: List<Track>, val albums: List<Media>, val artists: List<Media>, val playlists: List<Media>)

data class Page<T>(val items: List<T>, val total: Int)

data class Library(val id: String, val name: String)

/** Which kind of server an account signs in to. */
@Serializable
enum class ServerKind {
    /** A Jellyfin server, used directly. */
    Jellyfin,
    /** A MĒDU server (planned): accounts and libraries managed by MĒDU, backed by Jellyfin. */
    Medu,
}

/** A signed-in account, persisted between launches. */
@Serializable
data class Account(
    val kind: ServerKind = ServerKind.Jellyfin,
    val server: String,
    val serverName: String = "",
    val userId: String,
    val userName: String,
    val token: String,
    val deviceId: String,
)
