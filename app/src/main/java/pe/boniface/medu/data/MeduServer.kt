package pe.boniface.medu.data

import kotlinx.serialization.Serializable

/*
 * MĒDU Server extensions, as in the desktop app (src/medu.rs).
 *
 * MĒDU Server is a Jellyfin-compatible gateway: sign-in, browsing and streaming pass
 * through it unchanged, and it adds recommendation endpoints under `/backend/v1`.
 * Everything here is best-effort; callers fall back to plain Jellyfin behaviour when a
 * call fails or the server is not a MĒDU Server.
 */

/** A list of tracks picked by the server, and why. */
data class Picks(
    val tracks: List<Track> = emptyList(),
    /** Where the picks came from: "audiomuse", "local_acoustic", "jellyfin", … */
    val source: String = "",
    /** "similar_audio", "genre_fallback", "personal_mix", … */
    val reason: String = "",
    /** Radio only: the session has nothing more to offer. */
    val exhausted: Boolean = false,
) {
    /** True when the tracks were matched by how they sound, not by genre tags. */
    val bySound: Boolean get() = reason == "similar_audio" || reason == "text_audio_similarity"
}

@Serializable
internal data class PicksBody(
    val items: List<JfItem> = emptyList(),
    val source: String = "",
    val reason: String = "",
    val exhausted: Boolean = false,
)

internal fun parsePicks(json: String, track: (JfItem) -> Track): Picks {
    val b = Net.json.decodeFromString<PicksBody>(json)
    return Picks(
        tracks = b.items.filter { it.type.isEmpty() || it.type == "Audio" }.map(track),
        source = b.source,
        reason = b.reason,
        exhausted = b.exhausted,
    )
}

enum class Rating(val wire: String) { Like("like"), Dislike("dislike"), Neutral("neutral") }


/** What a MĒDU Server adds on top of the Jellyfin API. */
interface MeduFeatures {
    /**
     * Ask whether this server is a MĒDU Server: null when there was no real answer (no network,
     * a timeout, or the proxy saying the backend is briefly down), so callers keep what they knew.
     */
    suspend fun meduProbe(): Boolean?
    /** Tracks that sound like [id] (a track, album or artist), without the seed itself. */
    suspend fun similar(id: String, limit: Int): Picks
    /** Tracks matching a description such as "calm instrumental piano". */
    suspend fun vibe(query: String, limit: Int): Picks
    /** A vibe search shaped by steering terms (`[{term, direction, weight}]`, as the server gave them). */
    suspend fun vibeSteered(query: String, steering: kotlinx.serialization.json.JsonElement, limit: Int): Picks
    /**
     * Send this phone's radios (removed ones included) and get the merge of every device's.
     * An older server answers 404.
     */
    suspend fun recordRadios(radios: List<SavedStation>): List<SavedStation>
    /** Every word vibe search knows well (genres, instruments, moods…). */
    suspend fun vibeTerms(): List<String>
    /** What this listener is into, as pills that each open a radio. */
    suspend fun taste(): List<TastePill>
    /** Personal picks for the Home page. */
    suspend fun forYou(limit: Int): Picks
    /** Start an endless radio seeded by [seed]; returns the session id. */
    suspend fun radioStart(seed: String): String
    /** The next batch of a radio session. */
    suspend fun radioNext(session: String, limit: Int): Picks
    suspend fun feedback(id: String, rating: Rating)
}
