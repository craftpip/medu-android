package pe.boniface.medu.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import pe.boniface.medu.data.ApiException
import pe.boniface.medu.data.ClockSample
import pe.boniface.medu.data.FmListWire
import pe.boniface.medu.data.FmStation
import pe.boniface.medu.data.FmWire
import pe.boniface.medu.data.MeduFeatures
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.Picks
import pe.boniface.medu.data.PlaylistActivity
import pe.boniface.medu.data.Rating
import pe.boniface.medu.data.RadiosBody
import pe.boniface.medu.data.SavedStation
import pe.boniface.medu.data.TasteBody
import pe.boniface.medu.data.toStation
import pe.boniface.medu.data.mergeStations
import pe.boniface.medu.data.toWire
import pe.boniface.medu.data.TastePill
import pe.boniface.medu.data.parsePicks
import java.util.concurrent.TimeUnit

/** What a MĒDU Server adds under `/backend/v1`: recommendations, radio, feedback and Echo. */
interface MeduApi : MeduFeatures {
    /** A MĒDU Server WebSocket address under /backend/v1 (MĒDU Echo). */
    fun backendSocketUrl(path: String): String
    /** The server offers MĒDU Echo (live audio from your computers). */
    suspend fun liveAudio(): Boolean
    /** This user's playlist activity from all their devices, by playlist id. */
    suspend fun playlistActivity(): Map<String, PlaylistActivity>
    /** Send playlist activity (newest wins on the server); returns the merged activity. */
    suspend fun recordPlaylistActivity(entries: Map<String, PlaylistActivity>): Map<String, PlaylistActivity>
    /**
     * The library each of the user's playlists belongs to (playlist id -> library id, "" for
     * All Libraries). Old playlists are placed by the server by their songs.
     */
    suspend fun playlistLibraries(): Map<String, String?>
    /** Say a playlist just made through Jellyfin belongs to [libraryId] ("" = All Libraries). The first claim wins. */
    suspend fun claimPlaylist(playlistId: String, libraryId: String)
    /** Which library each of [ids] is in (item id -> library id), up to 1000 per request. */
    suspend fun trackLibraries(ids: List<String>): Map<String, String>
    /** The server has MĒDU FM stations (its `fm` capability). */
    suspend fun fm(): Boolean
    /** Every FM station this listener can hear, with what's on air now and next. */
    suspend fun fmStations(): List<FmStation>
    /** One station on air, with the next few songs and their start times. */
    suspend fun fmStation(id: String): FmStation
    /** One reading of the server's clock (`GET /backend/v1/time`); fails on a server without it. */
    suspend fun fmClock(): ClockSample
}

@Serializable
internal data class TimeWire(val time: Long = 0)

/** `{"libraries": {id: library_id}}`, from `playlists/libraries` and `tracks/libraries`. */
@Serializable
internal data class LibrariesBody(val libraries: Map<String, String?> = emptyMap())

/** `{"activity": {id: {last_played, last_updated, etag}}}`, times in epoch milliseconds. */
@Serializable
internal data class ActivityWire(
    @SerialName("last_played") val lastPlayed: Long = 0,
    @SerialName("last_updated") val lastUpdated: Long = 0,
    val etag: String = "",
    /** Where the playlist was made; only sent to claim a new one, so left out (null) otherwise. */
    @SerialName("library_id") val libraryId: String? = null,
)

@Serializable
internal data class ActivityBody(val activity: Map<String, ActivityWire> = emptyMap())

private fun ActivityBody.toActivity() = activity.mapValues { (_, w) -> PlaylistActivity(w.lastPlayed, w.lastUpdated, w.etag) }

class MeduClient(private val req: Requests, private val map: Mappers = Mappers(req.base)) : MeduApi {
    private val libraryId get() = req.session.libraryId

    private fun libraryQuery(limit: Int): Map<String, Any?> = mapOf("library_id" to libraryId, "limit" to limit)

    override fun backendSocketUrl(path: String): String = webSocket(req.backendUrl(path))

    override suspend fun liveAudio(): Boolean = req.session.isMedu && runCatching {
        Net.json.parseToJsonElement(req.backend("GET", "capabilities")).jsonObject["live_audio"] is JsonObject
    }.getOrDefault(false)

    // Unauthenticated and short: it only asks whether a MĒDU Server answers here.
    override suspend fun meduProbe(): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            val client = req.http.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url(req.backendUrl("ready")).build()).execute().use { r ->
                when {
                    // Bad gateway / unavailable / gateway timeout: the backend is down for now, not absent.
                    r.code >= 500 || r.code == 408 || r.code == 429 -> null
                    !r.isSuccessful -> false
                    else -> runCatching {
                        Net.json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["status"]?.jsonPrimitive?.content == "ready"
                    }.getOrDefault(false)
                }
            }
        }.getOrNull() // No answer at all (offline, timeout): unknown, not "plain Jellyfin".
    }

    override suspend fun similar(id: String, limit: Int): Picks = parsePicks(req.backend("GET", "tracks/$id/similar", libraryQuery(limit)), map::track)

    override suspend fun vibe(query: String, limit: Int): Picks = vibeSteered(query, JsonNull, limit)

    override suspend fun vibeSteered(query: String, steering: JsonElement, limit: Int): Picks {
        val fields = mutableMapOf<String, JsonElement>("query" to JsonPrimitive(query), "limit" to JsonPrimitive(limit), "library_id" to JsonPrimitive(libraryId))
        if (steering is JsonArray && steering.isNotEmpty()) fields["steering"] = steering
        return parsePicks(req.backend("POST", "search/vibe", body = JsonObject(fields)), map::track)
    }

    // Every library's radios (no ?library_id): the app keeps the full list and filters it here.
    override suspend fun recordRadios(radios: List<SavedStation>): List<SavedStation> {
        // The server takes up to 100 per request; each answer is the merge of everything it has.
        var merged = emptyList<SavedStation>()
        for (chunk in radios.chunked(100).ifEmpty { listOf(emptyList()) }) {
            val body = Net.json.encodeToJsonElement(RadiosBody.serializer(), RadiosBody(chunk.map { it.toWire() }))
            val answer = Net.json.decodeFromString<RadiosBody>(req.backend("POST", "radios", body = body)).radios
                .map { w -> w.toStation { id -> map.coverFor(id, null) } }
            merged = mergeStations(merged, answer)
        }
        return merged
    }

    override suspend fun vibeTerms(): List<String> =
        (Net.json.parseToJsonElement(req.backend("GET", "search/vibe/options")).jsonObject["concepts"] as? JsonObject)
            ?.get("categories").let { it as? JsonArray }.orEmpty()
            .flatMap { c -> ((c as? JsonObject)?.get("terms") as? JsonArray).orEmpty() }
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    override suspend fun taste(): List<TastePill> =
        Net.json.decodeFromString<TasteBody>(req.backend("GET", "taste", mapOf("library_id" to libraryId))).pills
            .map { if (it.kind == "artist" && it.artistId.isNotEmpty()) it.copy(imageUrl = map.coverFor(it.artistId, null)) else it }

    override suspend fun forYou(limit: Int): Picks = parsePicks(req.backend("GET", "recommendations/home", libraryQuery(limit)), map::track)

    override suspend fun radioStart(seed: String): String {
        val body = JsonObject(mapOf("seed_id" to JsonPrimitive(seed), "library_id" to JsonPrimitive(libraryId)))
        val r = Net.json.parseToJsonElement(req.backend("POST", "radio/sessions", body = body)).jsonObject
        return r["session_id"]?.jsonPrimitive?.content ?: throw ApiException("Server did not start a radio session")
    }

    override suspend fun radioNext(session: String, limit: Int): Picks =
        parsePicks(req.backend("POST", "radio/sessions/$session/next", mapOf("limit" to limit)), map::track)

    override suspend fun playlistActivity(): Map<String, PlaylistActivity> =
        Net.json.decodeFromString<ActivityBody>(req.backend("GET", "playlists/activity")).toActivity()

    override suspend fun recordPlaylistActivity(entries: Map<String, PlaylistActivity>): Map<String, PlaylistActivity> {
        var merged = emptyMap<String, PlaylistActivity>()
        // The server takes up to 500 per request.
        for (chunk in entries.entries.chunked(500)) {
            val body = ActivityBody(chunk.associate { (id, a) -> id to ActivityWire(a.lastPlayed, a.lastUpdated, a.etag) })
            val json = Net.json.encodeToJsonElement(ActivityBody.serializer(), body)
            merged = Net.json.decodeFromString<ActivityBody>(req.backend("POST", "playlists/activity", body = json)).toActivity()
        }
        return merged
    }

    override suspend fun playlistLibraries(): Map<String, String?> =
        Net.json.decodeFromString<LibrariesBody>(req.backend("GET", "playlists/libraries")).libraries

    override suspend fun claimPlaylist(playlistId: String, libraryId: String) {
        val body = JsonObject(mapOf("activity" to JsonObject(mapOf(playlistId to JsonObject(mapOf("library_id" to JsonPrimitive(libraryId)))))))
        req.backend("POST", "playlists/activity", body = body)
    }

    override suspend fun trackLibraries(ids: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (chunk in ids.distinct().chunked(1000)) {
            val body = JsonObject(mapOf("ids" to JsonArray(chunk.map(::JsonPrimitive))))
            Net.json.decodeFromString<LibrariesBody>(req.backend("POST", "tracks/libraries", body = body)).libraries
                .forEach { (id, lib) -> if (!lib.isNullOrEmpty()) out[id] = lib }
        }
        return out
    }

    override suspend fun fm(): Boolean = req.session.isMedu && runCatching {
        Net.json.parseToJsonElement(req.backend("GET", "capabilities")).jsonObject["fm"]?.jsonPrimitive?.content == "true"
    }.getOrDefault(false)

    override suspend fun fmStations(): List<FmStation> =
        Net.json.decodeFromString<FmListWire>(req.backend("GET", "fm")).stations.map { it.toStation(map::track) }

    override suspend fun fmStation(id: String): FmStation =
        Net.json.decodeFromString<FmWire>(req.backend("GET", "fm/$id")).toStation(map::track)

    /**
     * Timed on OkHttp's own thread, as near the wire as it gets: a reading timed after a hop to a
     * busy main thread would look later than it was. Cancelling it cancels the request, so a
     * caller's time limit holds even on a server that doesn't answer.
     */
    override suspend fun fmClock(): ClockSample = suspendCancellableCoroutine { c ->
        // No sign-in needed: a plain request, so a refusal can't count as a rejected sign-in.
        val call = req.http.client.newCall(Request.Builder().url(req.backendUrl("time")).build())
        c.invokeOnCancellation { call.cancel() }
        val asked = System.currentTimeMillis()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = c.resumeWithException(ApiException(Net.friendly(e)))

            override fun onResponse(call: Call, response: Response) {
                val answered = System.currentTimeMillis()
                val result = runCatching {
                    response.use { r ->
                        val body = r.body?.string().orEmpty()
                        if (!r.isSuccessful) throw ApiException(Net.errorText(r.code, body), r.code)
                        ClockSample(Net.json.decodeFromString<TimeWire>(body).time, asked, answered)
                    }
                }
                result.fold({ c.resume(it) }, { c.resumeWithException(it) })
            }
        })
    }

    override suspend fun feedback(id: String, rating: Rating) {
        req.backend("POST", "feedback", body = JsonObject(mapOf("item_id" to JsonPrimitive(id), "rating" to JsonPrimitive(rating.wire))))
    }
}
