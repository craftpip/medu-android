package pe.boniface.medu.api

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import pe.boniface.medu.data.ArtistPage
import pe.boniface.medu.data.Collection
import pe.boniface.medu.data.Favorites
import pe.boniface.medu.data.HomeSections
import pe.boniface.medu.data.JfItem
import pe.boniface.medu.data.JfItems
import pe.boniface.medu.data.Library
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.Page
import pe.boniface.medu.data.PlayState
import pe.boniface.medu.data.SearchResults
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.coverUrls
import pe.boniface.medu.data.reportBody
import pe.boniface.medu.data.serverTime

/** The Jellyfin API: the library, edits, streaming addresses and playback reports. */
interface JellyfinApi {
    suspend fun libraries(): List<Library>
    suspend fun home(): HomeSections
    suspend fun albums(): List<Media>
    /**
     * When each album was last played (album id -> epoch ms). Jellyfin keeps play dates only on
     * tracks, so this is the newest play among each album's tracks.
     */
    suspend fun albumLastPlayed(): Map<String, Long>
    suspend fun artists(): List<Media>
    suspend fun playlists(): List<Media>
    /** All tracks, a page at a time, in [sort] order: "added", "plays", "released" or "name" (A–Z). */
    suspend fun tracks(start: Int, limit: Int, sort: String = "name", descending: Boolean = false): Page<Track>
    suspend fun album(id: String): Collection
    suspend fun playlist(id: String): Collection
    suspend fun artist(id: String): ArtistPage
    suspend fun search(query: String): SearchResults
    suspend fun favorites(): Favorites
    suspend fun history(): List<Track>
    /** Covers for a playlist's mosaic: its first four different track covers. */
    suspend fun playlistCoverUrls(playlistId: String): List<String>
    /**
     * Tracks that sound like the given track, album, artist or playlist. Jellyfin mixes from every
     * library; [MusicBackend][pe.boniface.medu.data.MusicBackend] keeps the selected one's.
     */
    suspend fun instantMix(id: String): List<Track>
    /**
     * Which library each of [ids] is in (item id -> library id), from each item's ancestors
     * (its CollectionFolder). Jellyfin ignores ParentId when Ids are given, so that can't be used.
     * Ids it can't place are left out.
     */
    suspend fun libraryOf(ids: List<String>): Map<String, String>

    suspend fun setFavorite(id: String, favorite: Boolean)
    suspend fun createPlaylist(name: String, trackIds: List<String>): String
    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>)
    suspend fun removeFromPlaylist(playlistId: String, entryIds: List<String>)
    /** Delete an item (and its file) from the server. */
    suspend fun deleteItem(id: String)

    /** URL the player streams [trackId] from. `maxBitrate` null keeps the original file. */
    fun streamUrl(trackId: String, maxBitrate: Int?): String
    /** URL of the untouched original file, for offline downloads. */
    fun downloadUrl(trackId: String): String
    /** Authorization header for requests to this server, or null for other URLs. */
    fun authFor(url: String): String?

    /** Tracks by id, in the order asked for (for play commands from other devices). */
    suspend fun tracksById(ids: List<String>): List<Track>

    /** Jellyfin's `/socket` address for this account, where remote-control commands arrive. */
    fun socketUrl(): String

    /** Tell the server this phone plays audio, and whether other devices may control it. */
    suspend fun postCapabilities(controllable: Boolean)

    suspend fun reportStart(trackId: String, state: PlayState? = null)
    suspend fun reportProgress(trackId: String, positionMs: Long, paused: Boolean, state: PlayState? = null)
    suspend fun reportStopped(trackId: String, positionMs: Long)
}

/**
 * An artist's songs in discography order: newest album first (by the album's year, else the
 * song's; unknown years last), then album name, disc and track number.
 */
internal fun artistTrackOrder(items: List<JfItem>, albumYears: Map<String, Int> = emptyMap()): List<JfItem> =
    items.sortedWith(
        compareByDescending<JfItem> { (it.albumId?.let(albumYears::get) ?: it.year) ?: Int.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.album.orEmpty() }
            .thenBy { it.albumId.orEmpty() }
            .thenBy { it.disc ?: 1 }
            .thenBy { it.index ?: Int.MAX_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )

/** An artist's albums, newest first (unknown years last), then by name; each album once. */
internal fun artistAlbumOrder(albums: List<JfItem>): List<JfItem> =
    albums.distinctBy { it.id }.sortedWith(
        compareByDescending<JfItem> { it.year ?: Int.MIN_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )

class JellyfinClient(private val req: Requests, private val map: Mappers = Mappers(req.base)) : JellyfinApi {
    private val session get() = req.session
    private val userId get() = session.userId
    private val libraryId get() = session.libraryId

    private fun scoped(query: Map<String, Any?>): Map<String, Any?> =
        if (libraryId != null && !query.containsKey("ParentId")) query + ("ParentId" to libraryId) else query

    private suspend fun items(query: Map<String, Any?>, scope: Boolean = true): JfItems {
        val q = mapOf("userId" to userId, "Recursive" to true, "Fields" to FIELDS, "EnableTotalRecordCount" to true) + query
        return Net.json.decodeFromString(req.get("Items", if (scope) scoped(q) else q))
    }

    private suspend fun artistsQuery(path: String, query: Map<String, Any?>): JfItems =
        Net.json.decodeFromString(req.get(path, scoped(mapOf("userId" to userId, "Fields" to FIELDS) + query)))

    /** Fetch every page of a long listing. */
    private suspend fun all(query: Map<String, Any?>, scope: Boolean = true): List<JfItem> {
        val out = ArrayList<JfItem>()
        while (true) {
            val r = items(query + mapOf("StartIndex" to out.size, "Limit" to PAGE), scope)
            out += r.items
            if (r.items.size < PAGE || out.size >= r.total) return out
        }
    }

    private fun audio(r: List<JfItem>) = map.audio(r)

    // ------------------------------------------------------------------ browsing

    override suspend fun libraries(): List<Library> {
        val v = Net.json.parseToJsonElement(req.get("UserViews", mapOf("userId" to userId))).jsonObject
        return (v["Items"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            if (o["CollectionType"]?.jsonPrimitive?.content != "music") return@mapNotNull null
            Library(o["Id"]?.jsonPrimitive?.content ?: return@mapNotNull null, o["Name"]?.jsonPrimitive?.content.orEmpty())
        }
    }

    override suspend fun home(): HomeSections = coroutineScope {
        val albums = mapOf("IncludeItemTypes" to "MusicAlbum")
        val recent = async { items(albums + mapOf("SortBy" to "DateCreated,SortName", "SortOrder" to "Descending", "Limit" to 24)).items.map(map::media) }
        val releases = async { items(albums + mapOf("SortBy" to "PremiereDate,ProductionYear,SortName", "SortOrder" to "Descending", "Limit" to 24)).items.map(map::media) }
        val random = async { items(albums + mapOf("SortBy" to "Random", "Limit" to 24)).items.map(map::media) }
        val artists = async {
            runCatching { artistsQuery("Artists/AlbumArtists", mapOf("SortBy" to "DateCreated", "SortOrder" to "Descending", "Limit" to 24)).items.map(map::media) }.getOrDefault(emptyList())
        }
        val suggestions = async { suggestions(12) }
        HomeSections(suggestions.await(), releases.await(), recent.await(), random.await(), artists.await())
    }

    private suspend fun suggestions(limit: Int): List<Track> {
        // Jellyfin's suggestions cannot be limited to one library.
        val own = if (libraryId == null) runCatching {
            audio(Net.json.decodeFromString<JfItems>(req.get("Items/Suggestions", mapOf("userId" to userId, "mediaType" to "Audio", "type" to "Audio", "limit" to limit))).items)
        }.getOrDefault(emptyList()) else emptyList()
        if (own.size >= limit) return own
        val extra = audio(items(mapOf("IncludeItemTypes" to "Audio", "SortBy" to "Random", "Limit" to limit)).items)
        return (own + extra.filter { t -> own.none { it.id == t.id } }).take(limit)
    }

    // DateCreated feeds the Albums page's Recently added sort.
    override suspend fun albums() =
        all(mapOf("IncludeItemTypes" to "MusicAlbum", "SortBy" to "SortName", "Fields" to "ChildCount,DateCreated")).map(map::media)

    override suspend fun albumLastPlayed(): Map<String, Long> {
        val played = all(mapOf("IncludeItemTypes" to "Audio", "Filters" to "IsPlayed", "SortBy" to "DatePlayed", "SortOrder" to "Descending", "EnableImages" to false))
        val out = HashMap<String, Long>()
        for (t in played) {
            val album = t.albumId ?: continue
            val at = serverTime(t.userData?.lastPlayedDate)
            if (at > 0 && album !in out) out[album] = at
        }
        return out
    }

    override suspend fun artists(): List<Media> {
        val out = ArrayList<Media>()
        while (true) {
            val r = artistsQuery("Artists/AlbumArtists", mapOf("SortBy" to "SortName", "StartIndex" to out.size, "Limit" to PAGE))
            out += r.items.map(map::media)
            if (r.items.size < PAGE || out.size >= r.total) return out
        }
    }

    // Playlists live outside the music libraries, so Jellyfin can't scope them by ParentId; with a
    // MĒDU Server, SessionBackend keeps the selected library's (see playlistsIn).
    // Dates and Etag feed the Recently Played / Updated playlist shelves on Home.
    override suspend fun playlists() = all(
        mapOf("IncludeItemTypes" to "Playlist", "SortBy" to "SortName", "Fields" to "ChildCount,DateCreated,DateLastMediaAdded,Etag"),
        scope = false,
    ).map(map::media)

    override suspend fun tracks(start: Int, limit: Int, sort: String, descending: Boolean): Page<Track> {
        // Ties (same day, same play count, same release) fall back to A–Z, so pages never overlap.
        val by = when (sort) {
            "added" -> "DateCreated,SortName"
            "plays" -> "PlayCount,SortName"
            "released" -> "PremiereDate,ProductionYear,SortName"
            else -> "SortName"
        }
        val r = items(mapOf(
            "IncludeItemTypes" to "Audio", "SortBy" to by, "SortOrder" to if (descending) "Descending" else "Ascending",
            "StartIndex" to start, "Limit" to limit,
        ))
        return Page(audio(r.items), r.total)
    }

    private suspend fun item(id: String): JfItem = Net.json.decodeFromString(req.get("Items/$id", mapOf("userId" to userId)))

    override suspend fun album(id: String): Collection = coroutineScope {
        val info = async { item(id) }
        val tracks = async {
            audio(items(mapOf("ParentId" to id, "IncludeItemTypes" to "Audio", "SortBy" to "ParentIndexNumber,IndexNumber,SortName")).items)
        }
        val i = info.await()
        Collection(map.media(i), tracks.await(), i.genres, i.overview.orEmpty())
    }

    override suspend fun playlist(id: String): Collection = coroutineScope {
        val info = async { item(id) }
        val tracks = async {
            audio(Net.json.decodeFromString<JfItems>(req.get("Playlists/$id/Items", mapOf("userId" to userId, "Fields" to FIELDS))).items)
        }
        val i = info.await()
        Collection(map.media(i), tracks.await(), i.genres, i.overview.orEmpty())
    }

    override suspend fun artist(id: String): ArtistPage = coroutineScope {
        val info = async { item(id) }
        // Every song the artist is on (their own albums and appearances elsewhere), all pages; with a
        // library selected, only that library's.
        val songs = async { all(mapOf("IncludeItemTypes" to "Audio", "ArtistIds" to id, "SortBy" to "SortName")) }
        val own = async { all(mapOf("IncludeItemTypes" to "MusicAlbum", "AlbumArtistIds" to id, "SortBy" to "SortName")) }
        val tracks = songs.await()
        // Plus the albums their songs are on, so every album in the song list is in the row too.
        val known = own.await()
        val missing = tracks.mapNotNull { it.albumId }.distinct() - known.map { it.id }.toSet()
        val others = missing.chunked(100).flatMap { chunk ->
            runCatching { items(mapOf("Ids" to chunk.joinToString(","), "IncludeItemTypes" to "MusicAlbum")).items }.getOrDefault(emptyList())
        }
        val albums = artistAlbumOrder(known + others)
        val years = albums.mapNotNull { a -> a.year?.let { a.id to it } }.toMap()
        val i = info.await()
        ArtistPage(map.media(i).copy(kind = MediaKind.Artist), audio(artistTrackOrder(tracks, years)), albums.map(map::media), i.overview.orEmpty())
    }

    override suspend fun search(query: String): SearchResults = coroutineScope {
        val tracks = async { audio(items(mapOf("searchTerm" to query, "IncludeItemTypes" to "Audio", "Limit" to 50)).items) }
        val albums = async { items(mapOf("searchTerm" to query, "IncludeItemTypes" to "MusicAlbum", "Limit" to 24)).items.map(map::media) }
        val playlists = async { items(mapOf("searchTerm" to query, "IncludeItemTypes" to "Playlist", "Limit" to 24), scope = false).items.map(map::media) }
        val artists = async { runCatching { artistsQuery("Artists", mapOf("searchTerm" to query, "Limit" to 24)).items.map(map::media) }.getOrDefault(emptyList()) }
        SearchResults(tracks.await(), albums.await(), artists.await(), playlists.await())
    }

    override suspend fun favorites(): Favorites = coroutineScope {
        fun q(type: String) = mapOf("IncludeItemTypes" to type, "Filters" to "IsFavorite", "SortBy" to "SortName")
        val tracks = async { audio(all(q("Audio"))) }
        val albums = async { all(q("MusicAlbum")).map(map::media) }
        val playlists = async { all(q("Playlist"), scope = false).map(map::media) }
        val artists = async { runCatching { artistsQuery("Artists", mapOf("isFavorite" to true, "SortBy" to "SortName")).items.map(map::media) }.getOrDefault(emptyList()) }
        Favorites(tracks.await(), albums.await(), artists.await(), playlists.await())
    }

    override suspend fun history(): List<Track> = audio(
        items(mapOf("IncludeItemTypes" to "Audio", "SortBy" to "DatePlayed", "SortOrder" to "Descending", "Filters" to "IsPlayed", "Limit" to 200)).items
    )

    override suspend fun playlistCoverUrls(playlistId: String): List<String> {
        val r = Net.json.decodeFromString<JfItems>(req.get("Playlists/$playlistId/Items", mapOf("userId" to userId, "Limit" to 60)))
        return coverUrls(r.items) { id, tag -> map.image(id, tag) }
    }

    override suspend fun instantMix(id: String): List<Track> = audio(
        Net.json.decodeFromString<JfItems>(req.get("Items/$id/InstantMix", mapOf("userId" to userId, "Limit" to 100, "Fields" to FIELDS))).items
    )

    override suspend fun libraryOf(ids: List<String>): Map<String, String> = coroutineScope {
        val gate = Semaphore(ANCESTOR_REQUESTS)
        val asked = ids.distinct().map { id ->
            async {
                val key = "${req.base}|$userId|$id"
                placed[key]?.let { return@async id to it }
                val lib = runCatching {
                    gate.withPermit {
                        Net.json.decodeFromString<List<JfItem>>(req.get("Items/$id/Ancestors", mapOf("userId" to userId)))
                    }.firstOrNull { it.type == "CollectionFolder" }?.id
                }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@async null
                if (placed.size < PLACED_KEPT) placed[key] = lib
                id to lib
            }
        }
        asked.mapNotNull { it.await() }.toMap()
    }

    // ------------------------------------------------------------------ changes

    override suspend fun setFavorite(id: String, favorite: Boolean) {
        req.send(if (favorite) "POST" else "DELETE", "UserFavoriteItems/$id", mapOf("userId" to userId))
    }

    override suspend fun createPlaylist(name: String, trackIds: List<String>): String {
        val body = JsonObject(
            mapOf(
                "Name" to JsonPrimitive(name),
                "Ids" to JsonArray(trackIds.map(::JsonPrimitive)),
                "UserId" to JsonPrimitive(userId),
                "MediaType" to JsonPrimitive("Audio"),
            )
        )
        val r = req.send("POST", "Playlists", body = body)
        return runCatching { Net.json.parseToJsonElement(r).jsonObject["Id"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
    }

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) {
        req.send("POST", "Playlists/$playlistId/Items", mapOf("ids" to trackIds.joinToString(","), "userId" to userId))
    }

    override suspend fun removeFromPlaylist(playlistId: String, entryIds: List<String>) {
        req.send("DELETE", "Playlists/$playlistId/Items", mapOf("entryIds" to entryIds.joinToString(",")))
    }

    override suspend fun deleteItem(id: String) {
        req.send("DELETE", "Items/$id")
    }

    // ------------------------------------------------------------------ playback

    override fun streamUrl(trackId: String, maxBitrate: Int?): String = req.url(
        "Audio/$trackId/universal",
        mapOf(
            "userId" to userId,
            "deviceId" to session.deviceId,
            // Everything ExoPlayer decodes natively plays untouched; the rest becomes mp3.
            "container" to "flac,mp3,wav,m4a|aac,m4a|alac,mp4|aac,aac,ogg|vorbis,oga|vorbis,ogg|opus,opus,webm|opus",
            "transcodingContainer" to "mp3",
            "transcodingProtocol" to "http",
            "audioCodec" to "mp3",
            "maxStreamingBitrate" to (maxBitrate ?: 140_000_000),
            "audioBitRate" to (maxBitrate ?: 320_000),
        )
    ).toString()

    override fun downloadUrl(trackId: String): String = req.url("Audio/$trackId/stream", mapOf("static" to true)).toString()

    override fun authFor(url: String): String? =
        if (runCatching { java.net.URI(url).host }.getOrNull() == req.host) req.auth else null

    private suspend fun report(path: String, trackId: String, positionMs: Long, paused: Boolean, state: PlayState? = null) {
        req.send("POST", path, body = reportBody(trackId, positionMs, paused, state))
    }

    override suspend fun reportStart(trackId: String, state: PlayState?) = report("Sessions/Playing", trackId, 0, false, state)
    override suspend fun reportProgress(trackId: String, positionMs: Long, paused: Boolean, state: PlayState?) =
        report("Sessions/Playing/Progress", trackId, positionMs, paused, state)
    override suspend fun reportStopped(trackId: String, positionMs: Long) =
        report("Sessions/Playing/Stopped", trackId, positionMs, false)

    override suspend fun tracksById(ids: List<String>): List<Track> {
        if (ids.isEmpty()) return emptyList()
        val byId = ids.chunked(100).flatMap { chunk ->
            items(mapOf("Ids" to chunk.joinToString(","), "IncludeItemTypes" to "Audio"), scope = false).items
        }.associateBy { it.id }
        return ids.mapNotNull { byId[it] }.map(map::track)
    }

    // Signed in by the Authorization header, as the desktop app does.
    override fun socketUrl(): String = webSocket(req.url("socket"))

    override suspend fun postCapabilities(controllable: Boolean) {
        val commands = if (controllable) listOf(
            "SetVolume", "Mute", "Unmute", "ToggleMute", "VolumeUp", "VolumeDown", "SetRepeatMode", "SetShuffleQueue", "DisplayMessage",
        ) else emptyList()
        val body = JsonObject(
            mapOf(
                "PlayableMediaTypes" to JsonArray(listOf(JsonPrimitive("Audio"))),
                "SupportsMediaControl" to JsonPrimitive(controllable),
                "SupportedCommands" to JsonArray(commands.map(::JsonPrimitive)),
            )
        )
        req.send("POST", "Sessions/Capabilities/Full", body = body)
    }

    companion object {
        /** Ancestor lookups at once. */
        const val ANCESTOR_REQUESTS = 6
        private const val PLACED_KEPT = 20_000
        /** server|user|item -> library id: an item's library doesn't change, so it's asked once per run. */
        private val placed = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** Tests only: start without remembered libraries. */
        internal fun forgetPlaced() = placed.clear()

        // Keep listings light; the detail request returns every field anyway.
        const val FIELDS = "ChildCount"
        const val PAGE = 1000
    }
}
