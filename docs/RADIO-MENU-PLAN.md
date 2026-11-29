# Radio & listening controls: bring Android in line with desktop

Status: planned. The desktop player (`~/space/medu`, Rust/Slint) got these
changes on 2026-11-19; this plan ports them to Android.

**Most of the MĒDU Server work is already in this app** (uncommitted): probe, For you, Similar ("Sounds like …" / "Same genre
as …"), vibe search, radio sessions with refill at ≤ 3 left, like/neutral
feedback on the heart, "Not for me", the "MĒDU Server" account label, and
"Next Up · Radio" in the queue header. **Do not rebuild any of that.** Only the
four changes below are missing.

All paths are under `app/src/main/java/pe/boniface/medu/`.

## 1. Group the listening controls at the top of the track menu

Desktop order (right-click menu) is now:

```
Start Radio
Similar Tracks
Like / Unlike         (Favorite / Unfavorite on plain Jellyfin)
Dislike               (MĒDU Server only)
──────────
<Album>
<Artist>
──────────
Add to Playlist…
──────────
Play Next / Add to Queue / Play Now / Download / Remove… / Delete…
```

In `TrackSheet` (`ui/Sheets.kt:124-192`), right after `SheetHeader(...)`:

- Move `SheetItem(Icons.Rounded.Radio, "Play Station")` (`:169`) to the top and
  rename it **"Start Radio"**.
- Move "Similar Tracks" (`:165`) right after it.
- Move the favourite item (`:161`) after that. When `a.app.medu` is true, label it
  **"Like" / "Unlike"**, otherwise keep "Favorite" / "Unfavorite". The behaviour
  is unchanged: `setFavorite` already sends like/neutral feedback.
- Move "Not for me" (`:170`) after that and rename it **"Dislike"**, still shown
  only when `medu` is true. Keep the `ThumbDown` icon, and use
  `ThumbUp`/`ThumbUpOffAlt` for Like on a MĒDU Server if it reads better than
  the heart.
- Add a `HorizontalDivider`, then album and artist, then a divider, then
  "Add to Playlist…", then a divider, then the rest in their current order.
- Read `a.app.medu.collectAsStateWithLifecycle()` once at the top of the
  composable rather than per item.

In the media sheet (`Sheets.kt:327`), rename "Play Station" to **"Start Radio"**.
In the artist page pill (`ui/Screens.kt:503`), rename "Station" to **"Radio"**.
Rename the KDoc on `Actions.playStation` (`ui/MainActivity.kt:240`) to match.
Renaming the function itself is optional.

## 2. Starting radio on the playing song must not restart it

Today `Actions.playStation` (`ui/MainActivity.kt:243-260`) always calls
`player.play(listOfNotNull(seed) + picks)`, which restarts the seed from 0:00
even when it is the song already playing.

On desktop, if the seed is the current track (and it is loaded), it keeps
playing and only the queue after it is replaced. Otherwise the old behaviour
stays.

- Add `PlayerConnection.replaceUpcoming(tracks: List<Track>)`. In
  `withController`: `removeMediaItems(currentMediaItemIndex + 1, mediaItemCount)`
  then `addMediaItems(items(available(tracks)))`. Call `stopRadio()` first,
  because the caller restarts radio after. Turn shuffle off (`shuffleModeEnabled
  = false`) as `play()` effectively does for stations, and `publish()`.
- In `playStation`: if `seed != null && player.state.value.current?.id ==
  seed.id`, call `player.replaceUpcoming(picks.tracks.filter { it.id != seed.id })`,
  then `player.startRadio(session, picks.exhausted)` and `toast("Radio started")`.
  Otherwise keep `player.play(...)`. Check the actual field name for the current
  track in `PlayerUi` (`player/PlayerConnection.kt:317-330`).
- Apply the same rule to the Instant Mix fallback: if the seed is playing,
  replace the upcoming items with the mix minus the seed.
- **Acceptance:** while a song plays at 0:40, open its menu and tap Start Radio.
  The position keeps counting from 0:40, Next Up shows the radio tracks, and the
  header says "Next Up · Radio".

## 3. Open the track menu from the now-playing artwork and title

On desktop, right-clicking the now-playing cover or title opens the same track
menu as a track row. On Android, the equivalent is **long-press**. Taps keep
their current actions.

- Full player (`ui/Player.kt` `NowPlaying` `:312`): long-press on the
  `Artwork(state, onClose)` cover (`:369`) and on the title/album texts
  (`:330-352`) sets `a.trackMenu = TrackMenu(t)`. This is the same call the "…"
  button already makes at `:355`. Use `Modifier.combinedClickable(onClick = <existing>,
  onLongClick = { a.trackMenu = TrackMenu(t) })` where there is a click today.
  Use `pointerInput { detectTapGestures(onLongPress = …) }` on the cover. Make
  sure it doesn't fight the vertical drag-to-close gesture (`:325`) or any
  horizontal swipe on the artwork.
- Mini player (`ui/Player.kt` `MiniPlayer` `:253`): long-press opens the same
  menu for the current track. A tap still opens the full player.
- Add haptic feedback (`LocalHapticFeedback.current.performHapticFeedback(
  HapticFeedbackType.LongPress)`) like the track rows, if they have it.

## 4. Nothing else

These items from the desktop session don't apply, or Android already has them:
- **Queue header label:** Android already has "Next Up · Radio".
- **Similar header:** already there (`Screens.kt:554`).
- **Vibe section:** already there (`Screens.kt:641`).
- **"Radio page" / Radio button in the queue header:** discussed, not decided,
  so don't build it.

## Tests

- **Unit tests** (`app/src/test/.../ui` or `player`): a pure helper deciding
  "keep current vs restart". Given the current id and the seed, it returns which
  path to take; test both cases. If `replaceUpcoming` logic is extracted to a pure
  list function (current index + queue + picks → new queue), test it, including
  that picks equal to the current id are dropped.
- Existing tests must still pass: `./gradlew :app:testDebugUnitTest`.
- Build: `./gradlew :app:assembleDebug`.
- **Manual check, on a MĒDU Server** (`http://your-server:8097`):
  1. Long-press a track row: the menu starts Start Radio, Similar Tracks, Like,
     Dislike.
  2. On plain Jellyfin: Favorite instead of Like, and no Dislike.
  3. Play a song, then long-press the now-playing cover: the same menu opens.
     Start Radio there doesn't restart the song.
  4. The mini player long-press opens the menu. A tap still opens the full player.
  5. Start Radio from a different song (not playing): that song starts from 0:00
     followed by radio tracks, as before.
