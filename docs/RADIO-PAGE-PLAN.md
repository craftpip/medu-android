# Radio page: a list of stations you can refresh

Status: planned. Desktop added this on 2026-11-19 (`~/space/medu`: `App::load_radio`
and `radio_sections` in `src/app.rs`, `RadioPage` in `ui/views.slint`). This is
the **only desktop change from that day still missing on Android**. I checked
the others, and they're already in this app:

- **Track menu order** (Start Radio, Similar, Like, Dislike first): in `Sheets.kt`.
- **No restart when radio starts on the playing song**: `replaceUpcoming` and `keepsCurrent`.
- **Long-press on the now-playing cover, title and mini player**: in `Player.kt`.
- **Playlist mosaic**: `PlaylistMosaic.kt` and `mosaic()` in `SquareArt.kt`.
- **MĒDU Server features**: For you, Similar header, vibe search, radio refill and Dislike.

Don't redo any of those.

All paths are under `app/src/main/java/pe/boniface/medu/`.

## What it does (same as desktop)

A page listing songs to start a radio from, in up to three sections:

| Section | Source | Max |
|---|---|---|
| "Picked for you" (MĒDU Server) / "Suggested" (plain Jellyfin) | `b.forYou(12).tracks` on a MĒDU Server; if that fails or is empty, `b.home().suggestions` | 12 |
| "From your favourites" | `b.favorites().tracks`, **shuffled** | 8 |
| "From what you played recently" | `b.history()`, take the first 40, then **shuffle** | 8 |

- **Repeats:** each song appears at most once. Earlier sections win: a song already shown in "Picked for you" is skipped in the later sections.
- **Empty sections** are hidden.
- **Dislikes:** remove disliked tracks (`a.app.disliked`), as `HomeScreen` and `SimilarScreen` do.
- **Loading:** the three loads run in parallel (`async`/`awaitAll`). A failed section is just empty. Only a failed history load fails the whole page, as on desktop. Both are fine.
- **Tapping a song** starts a radio from it with `a.playStation(t.id, t.title, seed = t)`. That plays the song from 0:00 followed by radio tracks, or keeps it playing if it's the current song. It does **not** play the list.
- **Long-pressing a song** opens the normal track menu (`a.trackMenu = TrackMenu(t)`).
- **Refresh** (a top-bar icon, as on `FavoritesScreen`/`HistoryScreen`) loads a new shuffle and new For you picks. The `retry` from `load()` does that, if it refetches. Check that `load()`'s cache (`Memo`, `ui/Common.kt:108`) doesn't hand back the old result. If it does, drop the key with `Memo.drop("radio")` before retrying, or key the load on a refresh counter.
- **Hint under the title:** `Dim(...)`, saying "Tap a song to start an endless radio from it." on a MĒDU Server and "Tap a song to start a mix from it." otherwise.
- **Empty page:** `Message(Icons.Rounded.Radio, "No stations yet: play or favourite some songs")`.

## Implementation

1. **Pure helper** in `data/` (for example `data/RadioPage.kt`), so it can be unit-tested:
   ```kotlin
   data class RadioSection(val title: String, val tracks: List<Track>)

   fun radioSections(medu: Boolean, picks: List<Track>, favorites: List<Track>, recent: List<Track>): List<RadioSection> {
       val seen = HashSet<String>()
       fun take(list: List<Track>, n: Int) = list.filter { seen.add(it.id) }.take(n)
       return listOf(
           RadioSection(if (medu) "Picked for you" else "Suggested", take(picks, 12)),
           RadioSection("From your favourites", take(favorites, 8)),
           RadioSection("From what you played recently", take(recent, 8)),
       ).filter { it.tracks.isNotEmpty() }
   }
   ```
   The order matters: `filter` runs before `take`, so a repeat doesn't use up a slot.
   Shuffle the favourites and history **before** calling it, in the screen's load.

2. **Route.** Add `data object Radio : Route` (`ui/MainActivity.kt:100`), and `Route.Radio -> RadioScreen()` in `Page()` (`:375`).

3. **Entry point.** Add a `LibraryLink(Icons.Rounded.Radio, "Radio") { a.nav.go(Route.Radio) }` to `LibraryScreen` (`ui/Screens.kt:208`), right after "Tracks", the same place as in the desktop sidebar. Keep the bottom bar at its three tabs.
   - Optional: a "Radio" link from the Home tab too. Ask the user first.

4. **`RadioScreen()`** in `ui/Screens.kt`, modelled on `HistoryScreen` (`:732`):
   - `TopBar("Radio", a.nav::back) { refresh icon }`, then the hint line.
   - `Loaded(state, retry)`, then a `LazyColumn`. For each section, a `SectionTitle(section.title)` followed by `TrackRow`s. Use keys like `"${section.title}-${t.id}"`, which are unique because songs aren't repeated across sections.
   - The `TrackRow`'s current-song highlight works as everywhere else (`p.track?.id == t.id`).
   - The load key includes `medu`, so the titles change when the server check finishes: `load("radio:$medu") { … }`.
   - Offline: `history()` and the others fail, so show the `Loaded` error with retry, the same as other online-only screens. Hiding the link when offline is optional.

## Tests

- `app/src/test/java/pe/boniface/medu/data/RadioPageTest.kt`. Port the desktop test, `radio_page_tests::sections_skip_repeats_and_empty_groups`:
  `radioSections(true, [a, b], [b, c], [a])` gives
  `[("Picked for you", [a, b]), ("From your favourites", [c])]`.
  The recent section is hidden because "a" was already shown.
- `medu = false` gives the title "Suggested".
- Limits: 20 picks give 12, 20 favourites give 8, and repeats don't use up a slot.
- `./gradlew :app:testDebugUnitTest`, then `./gradlew :app:assembleDebug`.

## Manual check (MĒDU Server `http://your-server:8097`)

1. Library → Radio shows "Picked for you" and "From what you played recently", plus "From your favourites" if the account has favourite tracks. No song appears twice.
2. Tap Refresh: the recent and favourites sections change order or songs.
3. Tap a song that isn't playing: it starts from 0:00, Next Up fills with radio tracks, and the header says "Next Up · Radio".
4. Tap the song that's already playing: it keeps playing, and the toast says "Radio started".
5. Long-press a row: the usual track menu opens.
6. On plain Jellyfin: the first section is "Suggested", and tapping starts an Instant Mix.
