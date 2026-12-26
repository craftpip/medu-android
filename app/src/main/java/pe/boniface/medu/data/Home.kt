package pe.boniface.medu.data

import kotlinx.serialization.Serializable
import java.time.OffsetDateTime

/** Home sections in their default order, with their titles. Same ids as the desktop app. */
val HOME_SECTIONS: List<Pair<String, String>> = listOf(
    "suggestions" to "Suggestions",
    "recent-radios" to "Recent Mixes",
    "fm-recent" to "Recently Heard Radios",
    "fm-stations" to "Radios",
    "played-playlists" to "Recently Played Playlists",
    "updated-playlists" to "Recently Updated / Added Playlists",
    "new-releases" to "New Releases",
    "recently-added" to "Recently Added",
    "random" to "Try This Out",
    "new-artists" to "New Artists",
)

/** Station [id] was tuned in to: it is the latest heard (Home's Recently Heard Radios), at most 12 kept. */
fun fmHeard(recent: List<String>, id: String): List<String> =
    if (recent.firstOrNull() == id) recent else (listOf(id) + recent.filter { it != id }).take(12)

fun homeSectionTitle(id: String): String = HOME_SECTIONS.firstOrNull { it.first == id }?.second ?: id

@Serializable
data class HomeSection(val id: String, val shown: Boolean = true)

fun defaultHome(): List<HomeSection> = HOME_SECTIONS.map { HomeSection(it.first) }

/**
 * Keeps the saved order and visibility and drops unknown and repeated sections. A section added
 * since the settings were saved goes where it is by default: after the one before it.
 */
fun normalizeHome(saved: List<HomeSection>): List<HomeSection> {
    val known = HOME_SECTIONS.map { it.first }.toSet()
    val seen = HashSet<String>()
    val out = saved.filter { it.id in known && seen.add(it.id) }.toMutableList()
    val defaults = defaultHome()
    defaults.forEachIndexed { i, section ->
        if (seen.add(section.id)) {
            val after = defaults.subList(0, i).asReversed().firstNotNullOfOrNull { b -> out.indexOfFirst { it.id == b.id }.takeIf { it >= 0 } }
            out.add(after?.plus(1) ?: 0, section)
        }
    }
    return out
}

/** What this phone knows about a playlist beyond the server's dates. */
@Serializable
data class PlaylistActivity(val lastPlayed: Long = 0, val lastUpdated: Long = 0, val etag: String = "")

/**
 * Merges a MĒDU Server's playlist activity (all of the user's devices) into this phone's,
 * keeping the newest time of each kind. Returns the merged map and the local entries the server
 * is missing or has older times for, to upload: on first connect that is all of this phone's
 * history. The local etag is kept: it is this phone's last look at the playlist, used only to
 * notice changes. Same rule as the desktop app (src/medu.rs) and the server.
 */
fun mergePlaylistActivity(
    local: Map<String, PlaylistActivity>,
    remote: Map<String, PlaylistActivity>,
): Pair<Map<String, PlaylistActivity>, Map<String, PlaylistActivity>> {
    val upload = local.filter { (id, l) ->
        (l.lastPlayed > 0 || l.lastUpdated > 0) &&
            remote[id].let { r -> r == null || l.lastPlayed > r.lastPlayed || l.lastUpdated > r.lastUpdated }
    }
    val merged = local.toMutableMap()
    for ((id, r) in remote) {
        val l = merged[id] ?: PlaylistActivity()
        merged[id] = PlaylistActivity(
            lastPlayed = maxOf(l.lastPlayed, r.lastPlayed),
            lastUpdated = maxOf(l.lastUpdated, r.lastUpdated),
            etag = l.etag.ifEmpty { r.etag },
        )
    }
    return merged to upload
}

/** Epoch milliseconds of a Jellyfin date, or 0 when missing or unreadable. */
fun serverTime(date: String?): Long =
    date?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli().coerceAtLeast(0) }.getOrNull() } ?: 0

/**
 * The Recently Played and Recently Updated / Added playlist shelves: the server's dates merged
 * with what was played or changed on this phone, newest first, at most 24 each.
 */
fun playlistShelves(playlists: List<Media>, activity: Map<String, PlaylistActivity>): Pair<List<Media>, List<Media>> {
    val played = ArrayList<Pair<Long, Media>>()
    val updated = ArrayList<Pair<Long, Media>>()
    for (p in playlists) {
        val local = activity[p.id]
        val lastPlayed = maxOf(local?.lastPlayed ?: 0, p.lastPlayedAt)
        val lastUpdated = maxOf(local?.lastUpdated ?: 0, p.createdAt, p.mediaAddedAt)
        if (lastPlayed > 0) played += lastPlayed to p
        if (lastUpdated > 0) updated += lastUpdated to p
    }
    val order = compareByDescending<Pair<Long, Media>> { it.first }.thenBy { it.second.id }
    return played.sortedWith(order).take(24).map { it.second } to updated.sortedWith(order).take(24).map { it.second }
}

/**
 * Order a library page. [items] arrive in the server's A–Z (SortName) order, which is the A–Z
 * sort and every tie-break; [date] gives an item's played or added time (0 = none), and items
 * without one go last in either direction.
 */
fun orderLibrary(items: List<Media>, sort: String, descending: Boolean, date: (Media) -> Long): List<Media> {
    if (sort != "played" && sort != "added") return if (descending) items.reversed() else items
    val ranked = items.withIndex().map { Triple(it.index, date(it.value), it.value) }
    return ranked.sortedWith(
        compareBy<Triple<Int, Long, Media>> { it.second == 0L }
            .thenBy { if (descending) -it.second else it.second }
            .thenBy { it.first },
    ).map { it.third }
}

/** The Playlists page: played merges the server's date with this and the user's other devices. */
fun orderPlaylists(playlists: List<Media>, activity: Map<String, PlaylistActivity>, sort: String, descending: Boolean): List<Media> =
    orderLibrary(playlists, sort, descending) { p ->
        when (sort) {
            "played" -> maxOf(activity[p.id]?.lastPlayed ?: 0, p.lastPlayedAt)
            "added" -> p.createdAt
            else -> 0
        }
    }

/** The Albums page: an album was last played when any of its tracks was ([played]: id -> ms). */
fun orderAlbums(albums: List<Media>, played: Map<String, Long>, sort: String, descending: Boolean): List<Media> =
    orderLibrary(albums, sort, descending) { m ->
        when (sort) {
            "played" -> played[m.id] ?: 0
            "added" -> m.createdAt
            else -> 0
        }
    }

/** Jellyfin's playlist sequence is ascending; descending reverses that sequence. */
fun orderPlaylist(tracks: List<Track>, descending: Boolean): List<Track> = if (descending) tracks.reversed() else tracks
