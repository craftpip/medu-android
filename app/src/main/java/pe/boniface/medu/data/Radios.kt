package pe.boniface.medu.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Radios: endless music from a sound, an artist or a search (MĒDU Server).
 * Same rules as the desktop app (src/radios.rs).
 */

/** Something the listener is into, as the server words it (`GET /backend/v1/taste`). */
@Serializable
data class TastePill(
    val label: String = "",
    /** "vibe" (search [query], shaped by [steering]) or "artist" ([artistId]). */
    val kind: String = "",
    val query: String = "",
    @SerialName("artist_id") val artistId: String = "",
    val strength: Double = 0.0,
    /** Vibe steering to send back with the query; older servers sent [terms]. */
    val steering: JsonElement = JsonNull,
    val terms: List<String> = emptyList(),
    /** Filled in here, not by the server: an artist pill's picture. */
    val imageUrl: String? = null,
) {
    /** The words a pill is made of, for its tags. */
    fun words(): List<String> {
        val fromSteering = (steering as? JsonArray).orEmpty().mapNotNull {
            ((it as? JsonObject)?.get("term") as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
        }
        return fromSteering.ifEmpty { terms }
    }
}

@Serializable
internal data class TasteBody(val pills: List<TastePill> = emptyList())

/** A radio this listener played: from a search, a taste or an artist. */
@Serializable
data class SavedStation(
    /** "vibe:<query>" or "artist:<id>". */
    val key: String = "",
    val title: String = "",
    /** "vibe" or "artist". */
    val kind: String = "vibe",
    /** Vibe search words, or the artist id. */
    val query: String = "",
    val tags: List<String> = emptyList(),
    /** MĒDU Server vibe steering, passed back as it came. */
    val steering: JsonElement = JsonNull,
    /** Made from a search: listed under My radios. */
    val mine: Boolean = false,
    val lastPlayed: Long = 0,
    /** Its thumbnail: the cover of the first song it played (an artist radio: the artist). */
    val imageUrl: String? = null,
    /** When it was removed (ms); it shows while [lastPlayed] is newer. Kept so removals sync. */
    val removed: Long = 0,
    /**
     * The library it was made in, "" for All Libraries, null for not said (saved before radios
     * had a library; it takes the server's answer at the next sync).
     */
    val libraryId: String? = null,
) {
    /** Shown (and found) while played after it was last removed. */
    val visible: Boolean get() = lastPlayed > removed

    val subtitle: String get() = when {
        kind == "artist" -> "Artist radio"
        mine -> "Radio from your search"
        else -> "Sound radio"
    }
}

/** Radios kept per library, removed ones included (the server keeps up to 300 per user). */
const val RADIOS_KEPT = 100

/** [list] (newest first) with at most [RADIOS_KEPT] per library; not said (null) counts as one more. */
fun keepStations(list: List<SavedStation>): List<SavedStation> {
    val counts = HashMap<String?, Int>()
    return list.filter { st ->
        val group = st.libraryId?.let(::libraryKey)
        val n = counts.getOrDefault(group, 0)
        counts[group] = n + 1
        n < RADIOS_KEPT
    }
}

private fun capitalised(s: String) = s.replaceFirstChar { it.uppercase() }

fun stationFromPill(pill: TastePill): SavedStation =
    if (pill.kind == "artist") {
        SavedStation(key = "artist:${pill.artistId}", title = pill.label, kind = "artist", query = pill.artistId, tags = listOf("Artist"), imageUrl = pill.imageUrl)
    } else {
        val query = pill.query.ifBlank { pill.label }
        SavedStation(
            key = "vibe:${query.trim().lowercase()}",
            title = capitalised(pill.label),
            kind = "vibe",
            query = query,
            tags = pill.words().ifEmpty { listOf(pill.label) },
            steering = pill.steering,
            imageUrl = pill.imageUrl,
        )
    }

/** The radio a search offers: whatever sounds like the words typed. */
fun stationFromSearch(query: String): SavedStation {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val q = words.joinToString(" ")
    return SavedStation(
        key = "vibe:${q.lowercase()}",
        title = words.joinToString(" ") { capitalised(it) },
        kind = "vibe",
        query = q,
        tags = words.take(3),
        mine = true,
    )
}

/**
 * The same radio: same key, made in the same library. The same sound in two libraries is two
 * radios. "Not said" (null) is only the same as not said; [mergeStations] places those.
 */
fun SavedStation.sameAs(other: SavedStation): Boolean =
    key == other.key && (libraryId == null) == (other.libraryId == null) && sameLibrary(libraryId, other.libraryId)

/** The radios shown under [selection] (a library, or null for All Libraries, which shows them all). */
fun stationsIn(list: List<SavedStation>, selection: String?): List<SavedStation> =
    list.filter { shownIn(it.libraryId, selection) }

/**
 * Note a radio was played: newest first, once each. One made from a search stays yours.
 * A radio without a library is made in [selection] ("" for All Libraries).
 */
fun rememberStation(list: List<SavedStation>, station: SavedStation, now: Long, selection: String? = null): List<SavedStation> {
    // One saved before radios had a library, played again under All Libraries, stays unsaid until
    // the server places it (else the sync would bring it back as a second radio).
    val legacy = station.libraryId == null && selection == null && list.any { it.key == station.key && it.libraryId == null }
    val placed = if (station.libraryId == null && !legacy) station.copy(libraryId = madeIn(selection)) else station
    val old = list.firstOrNull { it.sameAs(placed) }
    val played = placed.copy(
        mine = placed.mine || old?.mine == true, lastPlayed = now, imageUrl = placed.imageUrl ?: old?.imageUrl,
        removed = minOf(maxOf(placed.removed, old?.removed ?: 0), now - 1),
    )
    return keepStations(listOf(played) + list.filter { !it.sameAs(played) })
}

/** Note a radio was removed: it stays as a marker until every device has heard. */
fun removeStation(list: List<SavedStation>, station: SavedStation, now: Long): List<SavedStation> =
    list.map { if (it.sameAs(station)) it.copy(removed = maxOf(now, it.lastPlayed + 1)) else it }

/** Change one radio (by [SavedStation.sameAs]) and leave the rest. */
fun updateStation(list: List<SavedStation>, station: SavedStation, change: (SavedStation) -> SavedStation): List<SavedStation> =
    list.map { if (it.sameAs(station)) change(it) else it }

/**
 * Merge radios from another device (the server's merge), by the server's rules: times only move
 * forward, the newest play's details win, one made from a search stays yours, a missing cover is
 * filled from the other. Newest first (played or removed), at most [RADIOS_KEPT] per library.
 */
fun mergeStations(local: List<SavedStation>, remote: List<SavedStation>): List<SavedStation> {
    val out = local.toMutableList()
    for (r in remote) {
        // Per (library, key). A radio whose library one side hasn't said yet (an older entry here,
        // or one the server hasn't placed) is the same radio, and takes the library that is said.
        var i = out.indexOfFirst { it.sameAs(r) }
        if (i < 0) i = out.indexOfFirst { it.key == r.key && (it.libraryId == null || r.libraryId == null) }
        if (i < 0) { out += r; continue }
        val l = out[i]
        val newer = if (r.lastPlayed > l.lastPlayed) r else l
        out[i] = newer.copy(
            lastPlayed = maxOf(l.lastPlayed, r.lastPlayed),
            removed = maxOf(l.removed, r.removed),
            mine = l.mine || r.mine,
            imageUrl = newer.imageUrl ?: l.imageUrl ?: r.imageUrl,
            libraryId = r.libraryId ?: l.libraryId,
        )
    }
    return keepStations(out.sortedByDescending { maxOf(it.lastPlayed, it.removed) })
}

/** The Jellyfin item id in an image address (`…/Items/{id}/Images/…`), for syncing a cover. */
fun imageIdOf(url: String?): String =
    url?.let { Regex("/Items/([A-Za-z0-9_-]{1,128})/Images/").find(it)?.groupValues?.get(1) }.orEmpty()

/** A radio as `/backend/v1/radios` carries it. */
@Serializable
internal data class RadioWire(
    val key: String,
    val title: String = "",
    val kind: String = "vibe",
    val query: String = "",
    val tags: List<String> = emptyList(),
    val steering: JsonElement = JsonArray(emptyList()),
    val mine: Boolean = false,
    @SerialName("image_id") val imageId: String = "",
    @SerialName("last_played") val lastPlayed: Long = 0,
    val removed: Long = 0,
    /** Where it was made: a library, "" for All Libraries; left out (null) when not known yet. */
    @SerialName("library_id") val libraryId: String? = null,
)

@Serializable
internal data class RadiosBody(val radios: List<RadioWire> = emptyList())

internal fun SavedStation.toWire() = RadioWire(
    key = key, title = title.take(256), kind = if (kind == "artist") "artist" else "vibe", query = query.take(500),
    tags = tags.take(10).map { it.take(64) }, steering = steering as? JsonArray ?: JsonArray(emptyList()),
    mine = mine, imageId = imageIdOf(imageUrl), lastPlayed = lastPlayed, removed = removed, libraryId = libraryId,
)

internal fun RadioWire.toStation(cover: (String) -> String) = SavedStation(
    key = key, title = title, kind = kind, query = query, tags = tags,
    steering = if (steering is JsonArray && steering.isNotEmpty()) steering else JsonNull,
    mine = mine, lastPlayed = lastPlayed, imageUrl = imageId.ifEmpty { null }?.let(cover), removed = removed,
    libraryId = libraryId,
)

/** A block's two colours (ARGB), light corner to dark corner; the same every time for a radio. */
fun stationColors(key: String): Pair<Long, Long> {
    var h = 2166136261L
    for (b in key.toByteArray()) h = ((h xor (b.toLong() and 0xff)) * 16777619L) and 0xffffffffL
    val hue = (h % 360).toFloat()
    return hsv(hue, 0.55f, 0.78f) to hsv((hue + 40f) % 360f, 0.70f, 0.38f)
}

private fun hsv(h: Float, s: Float, v: Float): Long {
    val c = v * s
    val x = c * (1 - kotlin.math.abs((h / 60f) % 2f - 1))
    val (r, g, b) = when ((h / 60f).toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = v - c
    fun to(f: Float) = (((f + m) * 255f).let { Math.round(it) }.coerceIn(0, 255)).toLong()
    return (0xffL shl 24) or (to(r) shl 16) or (to(g) shl 8) or to(b)
}

/** Words of 3+ characters, lowercased: what search words are matched on. */
private fun words(s: String): List<String> = s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.map { it.lowercase() }

/** Two words match when one starts the other ("punk" / "punk rock", "chill" / "chillout"). */
private fun related(a: List<String>, b: List<String>) = a.any { x -> b.any { y -> x.startsWith(y) || y.startsWith(x) } }

private val COLLAB = listOf(",", "&", " feat", " ft.", " x ", " with ")

/**
 * Radios to offer beside a search's own: artists it found, radios you'd like and sounds from
 * the server's vocabulary that share a word with it. At most [max]. Same as the desktop app.
 */
fun stationAlternatives(query: String, artists: List<Media>, vocabulary: List<String>, taste: List<SavedStation>, max: Int = 5): List<SavedStation> {
    val q = words(query)
    val own = stationFromSearch(query).key
    val out = ArrayList<SavedStation>()
    fun push(s: SavedStation) {
        if (s.key != own && out.none { it.key == s.key } && out.size < max) out += s
    }
    // Solo names first ("Daft Punk", not "Daft Punk feat. …"), unless that's all there is.
    fun collab(n: String) = COLLAB.any { n.lowercase().contains(it) }
    val found = artists.filter { related(q, words(it.title)) }.sortedWith(compareBy({ collab(it.title) }, { it.title.length }))
    val solo = found.count { !collab(it.title) }
    for (a in found.take(solo.coerceIn(1, 2))) {
        push(stationFromPill(TastePill(label = a.title, kind = "artist", artistId = a.id, imageUrl = a.imageUrl)).copy(mine = true))
    }
    for (t in taste.filter { related(q, words(it.title + " " + it.tags.joinToString(" "))) }) push(t)
    for (term in vocabulary.filter { related(q, words(it)) }) push(stationFromSearch(term).copy(tags = listOf(term.lowercase())))
    return out
}
