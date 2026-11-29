package pe.boniface.medu.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Jellyfin wire types and the pure helpers that read them. The requests themselves live in
 * `api/` (JellyfinApi, MeduApi, ConnectApi); these stay here because data/Party.kt and
 * data/MeduServer.kt parse them too.
 */

@Serializable
data class JfNameId(@SerialName("Id") val id: String = "", @SerialName("Name") val name: String = "")

@Serializable
data class JfUserData(
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
)

@Serializable
data class JfItem(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("AlbumArtist") val albumArtist: String? = null,
    @SerialName("Artists") val artists: List<String> = emptyList(),
    @SerialName("ArtistItems") val artistItems: List<JfNameId> = emptyList(),
    @SerialName("AlbumArtists") val albumArtists: List<JfNameId> = emptyList(),
    @SerialName("Album") val album: String? = null,
    @SerialName("AlbumId") val albumId: String? = null,
    @SerialName("AlbumPrimaryImageTag") val albumImageTag: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProductionYear") val year: Int? = null,
    @SerialName("IndexNumber") val index: Int? = null,
    @SerialName("ParentIndexNumber") val disc: Int? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("SongCount") val songCount: Int? = null,
    @SerialName("UserData") val userData: JfUserData? = null,
    @SerialName("PlaylistItemId") val playlistItemId: String? = null,
    @SerialName("NormalizationGain") val normalizationGain: Float? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("DateLastMediaAdded") val dateLastMediaAdded: String? = null,
    @SerialName("Etag") val etag: String? = null,
)

/** `GET /backend/v1/devices/{id}/queue`. */
@Serializable
internal data class DeviceQueueBody(
    @SerialName("device_id") val deviceId: String? = null,
    /** Null when the current track isn't among [items] (hidden from this user). */
    val index: Int? = 0,
    val items: List<JfItem> = emptyList(),
    /** The queue index of `items[0]`, and of each item (newer servers). */
    val start: Int? = null,
    val indexes: List<Int>? = null,
)

/** A [DeviceQueueBody] as a [DeviceQueue], keeping each entry's place in the device's whole queue. */
internal fun deviceQueueOf(body: DeviceQueueBody, device: Device, track: (JfItem) -> Track): DeviceQueue {
    val keep = body.items.withIndex().filter { it.value.id.isNotEmpty() }
    val indexes = body.indexes?.takeIf { it.size == body.items.size }?.let { all -> keep.map { all[it.index] } }
    // Entries without an id are dropped: the current one moves up by as many before it.
    val index = body.index?.let { i -> keep.count { it.index < i } } ?: -1
    return DeviceQueue(body.deviceId ?: device.id, index, keep.map { track(it.value) }, body.start?.takeIf { keep.size == body.items.size }, indexes)
}

@Serializable
data class JfItems(
    @SerialName("Items") val items: List<JfItem> = emptyList(),
    @SerialName("TotalRecordCount") val total: Int = 0,
)

/** The first four different covers of a playlist's tracks, by the same rule as a track's own cover. */
internal fun coverUrls(items: List<JfItem>, image: (String, String?) -> String?): List<String> {
    // Not one per album: on this library many unrelated tracks share one album id.
    val out = ArrayList<String>()
    for (i in items) {
        if (i.type.isNotEmpty() && i.type != "Audio") continue
        val url = image(i.id, i.imageTags["Primary"]) ?: i.albumId?.let { image(it, i.albumImageTag) } ?: continue
        if (url in out) continue
        out += url
        if (out.size == 4) break
    }
    return out
}

/** The custom image address Coil turns into a playlist mosaic; the etag makes edits get a new cover. */
fun mosaicUri(playlistId: String, etag: String?, fallback: String?): String {
    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
    return "medu-mosaic://playlist/$playlistId?etag=${enc(etag.orEmpty())}&fallback=${enc(fallback.orEmpty())}"
}
