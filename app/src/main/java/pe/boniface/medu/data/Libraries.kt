package pe.boniface.medu.data

/*
 * Per-library scoping. With a library selected only that library's music and things show;
 * everything made then belongs to it. Switching hides, never deletes. "All Libraries" shows
 * everything, plus what was made there.
 *
 * A thing's library is a Jellyfin GUID, "" for "made in All Libraries", or null for "not said"
 * (older data, not placed yet). The selection is a GUID or null (All Libraries).
 */

/** A library id as compared: lower-cased, dashes removed ("" for All Libraries / not said). */
fun libraryKey(id: String?): String = id.orEmpty().lowercase().replace("-", "")

fun sameLibrary(a: String?, b: String?): Boolean = libraryKey(a) == libraryKey(b)

/** What a new thing made under [selection] belongs to: the library, or "" for All Libraries. */
fun madeIn(selection: String?): String = selection.orEmpty()

/**
 * Whether something that belongs to [owner] shows under [selection]. All Libraries shows
 * everything; a library shows only its own. [unknownShows]: whether a thing not placed yet
 * (null) shows under a library.
 */
fun shownIn(owner: String?, selection: String?, unknownShows: Boolean = false): Boolean = when {
    selection == null -> true
    owner == null -> unknownShows
    else -> sameLibrary(owner, selection)
}

/** A selection that no longer exists on the server falls back to All Libraries (null). */
fun validSelection(selection: String?, libraries: List<Library>): String? =
    selection?.takeIf { s -> libraries.any { sameLibrary(it.id, s) } }

/**
 * Playlists shown under [selection], from the server's playlist -> library map
 * (`GET /backend/v1/playlists/libraries`). A playlist missing from the map (just created, not
 * placed yet) shows everywhere; All Libraries shows every playlist.
 */
fun playlistsIn(playlists: List<Media>, places: Map<String, String?>, selection: String?): List<Media> {
    if (selection == null) return playlists
    val byKey = places.entries.associate { (id, lib) -> libraryKey(id) to lib }
    return playlists.filter { p -> shownIn(byKey[libraryKey(p.id)], selection, unknownShows = true) }
}

/**
 * The library picker's rows: All Libraries, then the server's libraries. A saved selection the
 * list doesn't have (offline, not loaded yet) still shows, by its remembered [selectedName].
 */
fun libraryChoices(loaded: List<Library>?, selected: String?, selectedName: String?): List<Pair<String?, String>> {
    val libs = loaded.orEmpty().map { it.id to it.name }
    val saved = selected?.takeIf { id -> libs.none { sameLibrary(it.first, id) } }
        ?.let { listOf(it to (selectedName ?: "Selected library")) }.orEmpty()
    return listOf<Pair<String?, String>>(null to "All Libraries") + libs + saved
}
