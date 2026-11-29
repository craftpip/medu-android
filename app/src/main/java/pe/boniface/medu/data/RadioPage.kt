package pe.boniface.medu.data

/** A group of songs on the Radio page; tapping one starts a radio from it. */
data class RadioSection(val title: String, val tracks: List<Track>)

/**
 * The Radio page's sections, as on the desktop app (`radio_sections` in `src/app.rs`).
 * Each song appears once (earlier sections win) and empty sections are left out.
 * Favourites and history are expected to be shuffled already.
 */
fun radioSections(medu: Boolean, picks: List<Track>, favorites: List<Track>, recent: List<Track>): List<RadioSection> {
    val seen = HashSet<String>()
    // Filter before take, so a repeat doesn't use up a slot.
    fun take(list: List<Track>, n: Int) = list.filter { seen.add(it.id) }.take(n)
    return listOf(
        RadioSection(if (medu) "Picked for you" else "Suggested", take(picks, 12)),
        RadioSection("From your favourites", take(favorites, 8)),
        RadioSection("From what you played recently", take(recent, 8)),
    ).filter { it.tracks.isNotEmpty() }
}
