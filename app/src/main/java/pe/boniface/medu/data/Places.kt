package pe.boniface.medu.data

import kotlinx.serialization.Serializable

/*
 * Places in long tracks: a song over twenty minutes (a mix, a live set, a podcast) picks up
 * where it was left the next time it plays. Same as the desktop app (src/places.rs).
 */

/** Tracks longer than this (ms) remember their place. */
const val LONG_TRACK_MS = 20 * 60_000L
/** Within this of the start or the end there is no place to keep: it plays from the start. */
private const val EDGE_MS = 30_000L
/** Places kept, most recent last. */
internal const val PLACES_KEPT = 300

@Serializable
data class Place(val id: String, val positionMs: Long)

/**
 * A track of [durationMs] was left at [positionMs]: keep the place, or forget it when the track
 * is short, has only just begun or is all but over.
 */
fun notePlace(places: List<Place>, id: String, positionMs: Long, durationMs: Long): List<Place> {
    if (durationMs <= LONG_TRACK_MS) return places
    val rest = places.filter { it.id != id }
    if (positionMs < EDGE_MS || positionMs >= durationMs - EDGE_MS) return rest
    return (rest + Place(id, positionMs)).takeLast(PLACES_KEPT)
}

/** Where to pick a track of [durationMs] up, if it is long and has a place. */
fun findPlace(places: List<Place>, id: String, durationMs: Long): Long? {
    if (durationMs <= LONG_TRACK_MS) return null
    return places.firstOrNull { it.id == id }?.positionMs?.takeIf { it < durationMs - EDGE_MS }
}
