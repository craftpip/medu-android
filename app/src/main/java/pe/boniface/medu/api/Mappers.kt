package pe.boniface.medu.api

import okhttp3.HttpUrl
import pe.boniface.medu.data.JfItem
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.mosaicUri
import pe.boniface.medu.data.serverTime

/** Jellyfin DTOs → the app's models, with image addresses on [base]. */
class Mappers(private val base: HttpUrl) {
    fun image(id: String, tag: String?, size: Int = 500): String? = tag?.let {
        Net.url(base, "Items/$id/Images/Primary", mapOf("fillWidth" to size, "fillHeight" to size, "quality" to 90, "tag" to it)).toString()
    }

    /** A cover for an image id from the device list: tagged like [image] when the server sends the tag. */
    fun coverFor(id: String, tag: String?): String =
        Net.url(base, "Items/$id/Images/Primary", buildMap {
            put("fillWidth", 500); put("fillHeight", 500); put("quality", 90)
            if (tag != null) put("tag", tag)
        }).toString()

    fun track(i: JfItem): Track = Track(
        id = i.id,
        title = i.name,
        artist = i.artists.joinToString(", ").ifBlank { i.albumArtist.orEmpty() },
        artistId = (i.artistItems.firstOrNull() ?: i.albumArtists.firstOrNull())?.id,
        album = i.album.orEmpty(),
        albumId = i.albumId,
        durationMs = (i.runTimeTicks ?: 0) / 10_000,
        imageUrl = image(i.id, i.imageTags["Primary"]) ?: i.albumId?.let { image(it, i.albumImageTag) },
        favorite = i.userData?.isFavorite == true,
        number = i.index,
        disc = i.disc,
        playlistEntryId = i.playlistItemId,
        gainDb = i.normalizationGain,
    )

    fun media(i: JfItem): Media {
        val kind = when (i.type) {
            "MusicArtist" -> MediaKind.Artist
            "Playlist" -> MediaKind.Playlist
            else -> MediaKind.Album
        }
        return Media(
            id = i.id,
            kind = kind,
            title = i.name,
            subtitle = when (kind) {
                MediaKind.Album -> i.albumArtist ?: i.artists.firstOrNull().orEmpty()
                MediaKind.Playlist -> (i.childCount ?: i.songCount)?.let { if (it == 1) "1 track" else "$it tracks" }.orEmpty()
                MediaKind.Artist -> ""
            },
            // Playlists get our own mosaic of their tracks' covers (ui/PlaylistMosaic.kt),
            // with Jellyfin's collage as the fallback.
            imageUrl = if (kind == MediaKind.Playlist) mosaicUri(i.id, i.etag, image(i.id, i.imageTags["Primary"])) else image(i.id, i.imageTags["Primary"]),
            year = i.year,
            count = i.childCount ?: i.songCount,
            favorite = i.userData?.isFavorite == true,
            artistId = i.albumArtists.firstOrNull()?.id,
            lastPlayedAt = serverTime(i.userData?.lastPlayedDate),
            createdAt = serverTime(i.dateCreated),
            mediaAddedAt = serverTime(i.dateLastMediaAdded),
            etag = i.etag,
        )
    }

    /** The audio items of a listing, as tracks. */
    fun audio(r: List<JfItem>): List<Track> = r.filter { it.type == "Audio" }.map(::track)
}
