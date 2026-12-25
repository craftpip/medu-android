# MĒDU Android: UI spec (what is always there, what is conditional, and where it goes)

Snapshot of the code on 2026-11-19. Paths are relative to
`app/src/main/java/pe/boniface/medu/ui/`. Player.kt and Devices.kt were being edited while this
was written, so their line numbers may have drifted by a few lines. Search for the quoted code.

## Playback source update — 2026-12-11

The player header now shows the queue's source type and name (Album, Playlist, Artist,
Radio, FM, Search, or Library). This replaces the device name and the per-song album in
the header. Album, playlist and artist names open the corresponding collection. The mini player has only two lines: title and artist/FM station locally, or title
and an accent-colored device icon plus "Playing on [device]" while following another device.
It keeps its existing fixed body height; queue source information stays in the full player header. These rules supersede the device-line/header descriptions below.

The source is set when a new queue starts, survives skipping, shuffle, radio top-ups and
queue restoration, and is cleared when a queue is replaced without known source data.
FM uses the tuned station's name, including remote and resumed stations. Ordinary remote
sessions currently provide no collection origin; their header says NOW PLAYING rather
than borrowing this phone's source or guessing from the song's album.

## Destination control update — 2026-12-11

The full player title and artist align to the left content gutter, with the heart on
the right. Below the transport buttons, the destination is one horizontal icon-and-text link using two
thirds of the row. Queue uses the final third. The link shows the followed device when
remote, or this phone's selected audio output when local; its pressed highlight is rounded and inset from the row edges. Queue also shows its icon
and label on one line within a rounded touch target.
It opens a combined destination sheet: local audio outputs followed by other devices.
Choosing a phone output while following another device moves playback here and selects
that output. On plain Jellyfin the same link opens the local outputs alone. The picker opened from
Now Playing inherits its artwork colors, including the sheet background and row surfaces.
Offline devices with saved playback have no extra Continue here button; tapping the row
continues that playback here. Other device rows also use a single tap, with no Play here chip.

The volume slider lives directly beneath the selected destination's name in the picker.
It controls that remote device when following, or this phone's media volume when local.
The slider is absent from the full player, but its original 36 dp slot stays empty so
the artwork and controls retain their positions.

## Queue transition update — 2026-12-11

Opening and closing Queue uses a fade within a fixed artwork area. The controls keep the
same padding and bounds throughout; switching views must not shrink the artwork area or
move the outgoing cover before it fades out.

Recent searches have an individual remove (×) action. Removal is saved immediately for
the selected library and does not start a search or affect other libraries' history.

Long titles, artists and source names fade at the marquee edges; short text has no fade.

Picking an FM station changes the station on the current playback destination. A remote
request that fails stays remote and reports the failure; it never tunes the phone as a fallback.
Selected audio outputs use accent color without a trailing checkmark.

FM On Air rows omit track durations. The mini player has a 2 dp gap between its two lines
without increasing the card height.

## 0. Rules

1. **Always-present elements never move or resize** because a conditional element appears,
   disappears or changes text. That covers art, titles, transport, progress, and the row and
   card edges.
2. A conditional element uses one of three layout modes. Each element below says which.
   - **Slot**: a reserved fixed-size slot. The element fills it or it stays empty or invisible
     (`graphicsLayer { alpha = 0f }`, not removed).
   - **Overlay**: drawn over other content in a `Box`, taking no layout space.
   - **Re-layout**: the layout is allowed to change, but only for a state that
     changes rarely or that the user caused (a screen load, a tap, a page swap). It is
     never allowed for a background update that arrives while the user is looking.
3. A block of text sits vertically centred on the centre line of the art or icon it sits
   beside. This holds in every state.
4. Server type (`a.app.medu`) is fixed per session (set with the session,
   `app/AppContainer.kt:131`). Gating an element on `medu` is a static re-layout and is fine.
   Gating on loaded data or player state is dynamic and needs a slot or an overlay.
5. Numbers that tick (countdowns, elapsed time) use tabular figures, or sit in a slot whose
   width does not depend on the digits.

Key state (from `player/PlayerConnection.kt:32`): `PlayerUi.track` (null means nothing playing),
`isPlaying`, `buffering`, `durationMs` (0 means unknown), `error`, `quality` (null until the
stream is known), `radio`, `sleepAt` (0 means off), `remote` (non-null means **following**
another device; the other fields then describe that device), `resume` (non-null means the
**account's last state** is shown: nothing plays anywhere and play continues it here).
`remote.liveQueue` is non-null once the other device's queue has been fetched and still matches.

Type line heights (`design/Type.kt`): headlineSmall 28, bodyLarge 22, bodyMedium 19,
bodySmall 17, labelLarge 18, labelMedium 16, labelSmall 14.

---

## 1. Shell (MainActivity.kt)

| Element | Always / condition | Layout today |
|---|---|---|
| Page area (`Box weight(1f)`), tab content with slide/fade | always (`:447`) | – |
| Echo banners (shell copy) | `EchoHub.live` or `asking` not empty (`:459`, `EchoBanner.kt:51`) | **Re-layout**: inserted in the column, so it shrinks the page area. ⚠ see V10 |
| Mini player | `player.track != null` (`:460`) | **Re-layout**: slides in and shrinks the page. Allowed (rare, user-caused) |
| Navigation bar (Home/Library/Search) | always (`:463`) | – |
| Now Playing | `actions.nowPlaying && player.track != null` (`:481`) | Overlay (full screen) |
| Snackbar | toast pending; `padding(bottom = 140.dp)` fixed (`:488`) | Overlay. ⚠ V11 |
| Track / Media / Devices sheets | `trackMenu` / `mediaMenu` / `devices` non-null (`:489-491`) | Overlay (modal sheet) |
| Sign-in expired dialog | `signInExpired != null` (`:492`) | Overlay (dialog) |
| Login vs Shell | `backend == null` (`:419`) | Page swap |
| Home in offline mode | `settings.offline` → `DownloadsScreen(root = true)` (`:513`) | Page swap |

⚠ **V12 (exit animations show nothing).** `MiniPlayer`/`NowPlaying` return early when
`state.track == null` (Player.kt:265, :373). When the track clears, the exit animation
(`:460`, `:481`) animates an empty box, so the mini player collapses at once and the page jumps.
Rule: animate out the last non-null state. Remember the last `PlayerUi` with a track and pass
that into the `AnimatedVisibility` content.

Screenshot states: nothing playing (no mini) · playing (mini) · mini + echo banner · offline Home
· snackbar while the mini player is visible.

---

## 2. Mini player (Player.kt:263-336)

Geometry today: outer padding 8 h / 6 v; card `Radius.m`, `C.p.raised`. Row with padding top 8,
bottom 8, end 4. Pager item: 8 start + art 48 + 12 + text column. Then the progress bar
(2 dp, inset 8) and a 4 dp spacer.
Text column = title (bodyMedium SemiBold, 19) + artist (bodySmall, 17) + device line
(labelMedium, 16; icon 12) = **52 dp**, which is taller than the art (48).

| Element | Always / condition | Layout today |
|---|---|---|
| Card, tap → Now Playing, long-press → track menu, swipe up → open (`:268-279`) | always (when `track != null`) | – |
| Art 48 dp, `Cover` placeholder ♪ when `imageUrl == null` or load error (Common.kt:191, :200) | always | Slot (fixed 48) |
| Title, 1 line, ellipsis (`:292`) | always | – |
| Artist, 1 line, ellipsis; tappable only when `artistId != null` (`:300`) | always (empty string if unknown) | – |
| Invisible device line (`PlayingOn(..., alpha 0)`) (`:304`) | **always**, even in local state | Slot, 16 dp under the artist |
| "Playing on X" (accent, speaker icon), tap → Devices (`:310-313`) | `state.remote != null` | Overlay `BottomStart` of the pager box, outside the sliding item |
| "Last played on X" / "Last played" / "Continuing here…" (dim, devices icon) (`:314-319`, `:350-354`) | `remote == null && state.resume != null`; text: `buffering` → "Continuing here…", `deviceName` empty → "Last played" | Same overlay |
| Neighbour items (prev/next) composed off-screen (`:254-255`) | `neighbor(state, ±1) != null` (`:162`, wraps with repeat-all) | Overlay (translationX) |
| Play/Pause 30 dp; spinner (0.7×) when `buffering && !isPlaying` (`:322`, `:358`) | always | Slot (IconButton 48) |
| Next 28 dp (`:325`) | always | Slot |
| Progress bar 2 dp; fill = `pos/duration`, 0 when `durationMs == 0` (`:329-333`) | always | Slot |

⚠ **V1 (known): text column is not centred on the art.** The column is always 52 dp:
title+artist take the top 36 dp and the invisible device line takes the bottom 16 dp. The row
centres the art in 52 dp (art centre at y = 26), but the visible title+artist block has its
centre at y = 18. In the local (2-line) state the text sits **8 dp above the art's centre line**.
In the 3-line state the 52 dp block is centred on the art, which is correct.
**Rule:** the card's content height is fixed at 52 dp, enough for 3 lines (it is already that
height). Art, Play/Pause, Next and the progress bar never move. The text block is
vertically centred on the art's centre line in both states:
- 2-line (local): title+artist (36) centred, so top inset is 8 dp.
- 3-line (following / last played): title+artist+line (52) centred, so top inset is 0.
**Proposed implementation:** give the pager item's text area a fixed `height(52.dp)` with a
`Column(verticalArrangement = Arrangement.Center)`. Inside it put title, artist and an
invisible `Spacer(16.dp)` **only when** `remote != null || resume != null`. All items, the
neighbours included, use the same flag, so nothing differs mid-swipe. Keep the visible device line as
an overlay at `BottomStart` of that same fixed 52 dp box. Title and artist then shift by 8 dp
when following starts or stops, which is the intended re-centring. Nothing else moves.

Screenshot states: local playing · local paused · buffering (spinner) · following ("Playing on
X") · last state ("Last played on X") · last state with empty device name ("Last played") ·
"Continuing here…" (resume + buffering) · no art · long title + long artist (ellipsis) · long
device name · duration unknown (empty bar) · mid-swipe (neighbour visible) · no next track
(rubber-band).

---

## 3. Now Playing (Player.kt:371-434)

Structure: background glow (top 75%, `artworkColor`, accent if unknown, `:396-400`) → column
(gutter 16): **header row** (56) → **body** `Box(weight 1)` (Artwork **or** Queue, crossfade
`:425`) → **Controls**. Drag down > 220 px closes it (disabled while the queue is open, `:388`).

### 3.1 Header (`:403-423`)

| Element | Condition | Layout |
|---|---|---|
| Close (chevron down), offset −12 | always | – |
| "NOW PLAYING" / "QUEUE" label | text: `showQueue` | Same slot |
| Album name, marquee; tap → album when `albumId != null`; enabled when `album` not empty (`:412-420`) | always (empty string when unknown) | Slot (keeps the header height) |
| More (…), offset +12 | always | – |
| Echo banners | `live`/`asking` not empty (`:429`) | Overlay, TopCenter of the body |

### 3.2 Artwork + title block (`Artwork`, `:438-505`)

| Element | Condition | Layout |
|---|---|---|
| Cover, square `min(maxW, maxH)`, `BiasAlignment(0, 0.25)`; crossfade per track; tap = toggle, long-press = menu; swipe = next/prev (`:443-453`) | always; placeholder when no art | – |
| 24 dp gap | always | – |
| Title, headlineSmall, 1 line, marquee (`:459`) | always | – |
| Artist, bodyLarge, marquee; tap → artist when `artistId != null` (`:466-475`) | always | – |
| Device line (16 dp icon + labelLarge), 4 dp top (`:478-493`) | shown when `remote != null \|\| resume != null`; text/icon/tint: remote → "Playing on X" accent + speaker icon; else `lastPlayedOn()` dim + devices icon | Slot (alpha 0 when hidden, always measured) |
| Heart 26 dp, offset +12, pop scale 1.15 (`:495-502`) | always; filled/red when `fav` | Centred vertically on the whole 72 dp column |

Column height = 28 + 22 + 4 + 18 = 72 dp.

⚠ **V2 (heart off-centre).** The heart is centred on the 72 dp column (y = 36). In the local
state only title+artist are visible (y 0–50, centre 25), so the heart sits about 11 dp below the
visible text's centre, next to the artist line. In the 3-line state it is roughly centred.
**Rule:** the heart is centred on the title+artist block (50 dp) in every state. The device
line is a slot beneath both. **Fix:** wrap title+artist and the heart in their own
`Row(verticalAlignment = CenterVertically)` and put the device-line slot under that row in the
outer Column. The heart then never moves and the cover/title positions stay as they are.

⚠ **V3 (dead slot on plain Jellyfin).** On plain Jellyfin, `remote` and `resume` can never be
set (one-player-per-account is MĒDU-only), so the device-line slot (22 dp) is permanent empty
space. **Rule:** reserve the slot only when `medu` (static per session, rule 4).

### 3.3 Controls (`Controls`, `:508-570`)

| Element | Condition | Layout |
|---|---|---|
| Seek bar 28 dp hit area, 5 → 8 dp while dragging; thumb 16 dp only while `active` (`:639-676`) | always; frac 0 when `durationMs == 0` | Thumb is an overlay |
| Elapsed time, `weight(1)`, start-aligned (`:520`) | always | Slot |
| Centre slot `weight(1.4)`: invisible `Badge(" ")` holds the height (`:523-524`) | always | Slot |
| Error text (danger, 1 line, ellipsis) (`:526`) | `state.error != null` | Fills the centre slot |
| Quality badge, crossfade (`:527`, `:611-615`) | `error == null && remote == null && quality != null` | Fills the centre slot |
| Remaining "-m:ss" / "Buffering…", `weight(1)`, end-aligned (`:529-532`) | text: `buffering` | Slot |
| Shuffle toggle (46, offset −11, tinted when on) | always | – |
| Previous 56 / Play-Pause 72 circle (spinner when `buffering && !isPlaying`) / Next 56 | always | Slots |
| Repeat toggle: icon RepeatOne when `REPEAT_MODE_ONE`, tinted when not OFF | always | – |
| Remote volume row (VolumeDown · SeekBar · VolumeUp), 8 top + 28 (`:559`, `:591-605`) | `state.remote != null`; `volume == null` → 0 | Slot (empty `Spacer` of the same size when local) |
| Devices button: icon, plus the accent pill and device name while following (`:564`, `:574-587`) | `medu`; pill/name when `remote != null` | Re-layout (static, medu) |
| Spacer weight 1 | always | – |
| Sleep button: icon, plus countdown when `sleepAt > 0` (`:679-708`) | always; countdown conditional | Grows leftwards (Spacer absorbs it) |
| Queue toggle (offset +11, tinted when open) | always | – |

⚠ **V3b (dead slot on plain Jellyfin).** The remote-volume slot (36 dp) is also always empty
on plain Jellyfin. **Rule:** reserve it only when `medu`.

⚠ **V4 (long device name pushes sleep/queue off).** `DevicesButton` is an unweighted child
measured before the weighted Spacer. Its `Text` has no width cap (`:584`), so a long device
name can take the whole row and squeeze Sleep and Queue. **Rule:** Sleep and Queue are fixed at the
right edge. **Fix:** `DevicesButton(Modifier.weight(1f, fill = false))` (or `widthIn(max = 55%)`),
with the name ellipsized.

⚠ **V5 (countdown jitters).** The sleep countdown `formatTime(sleepAt - now)` (`:697`) changes
width every second with proportional digits, so the moon icon wobbles. The elapsed and remaining
times do the same, but their slots are weighted so only the text moves. **Fix:**
`fontFeatureSettings = "tnum"` on the countdown and both times.

Screenshot states: local playing (badge shown) · quality unknown (empty centre slot, nothing
moved) · error in the centre slot · buffering (spinner + "Buffering…") · following (accent
device line, volume row, Devices pill with name, no badge) · last state ("Last played on X") ·
plain Jellyfin (no Devices button) · sleep timer on (countdown) · shuffle on + repeat one ·
seeking (thumb visible) · duration 0 · no art (accent glow + placeholder) · long title/artist
(marquee) · long album in header · long device name · echo banner over the art.

---

## 4. Queue panel (Player.kt:714-848)

Replaces the Artwork in the Now Playing body (crossfade). Header label becomes "QUEUE".
Headings and rows are inset `Space.s` inside the gutter.

| Variant | Condition | Contents |
|---|---|---|
| **Local** (`:729-770`) | `remote == null` | "Now Playing" · current QueueRow (accent background, bars overlay) · `NextUpHeader` text: `radio` → "Next Up · Radio", empty → "Next Up", else "Next Up · N" · Clear when `upcoming` not empty · note "Nothing queued after this track" when empty · upcoming rows, swipe-to-remove (red background only while swiping, `:760`), each with a grip at its end (`QueueGrip`, 36 dp): dragging it up or down moves the song, the other rows slide out of its way, and the list scrolls when it is held at the top or bottom edge. The playing row keeps the grip's width free, so the durations stay in one column |
| **Remote, queue fetched** (`RemoteQueue`, `:775-788`) | `remote != null && remote.liveQueue != null` | Same as local but read-only: no Clear (slot invisible), no swipe, menu without `queueIndex` |
| **Remote, queue not yet fetched** (`:721-726`) | `remote != null && liveQueue == null` | "Now Playing" · current row · heading "Queue · N tracks" / "Queue · 1 track" / "Queue" (`queueLength` null) · note "Music is playing on X." |

| Element | Layout |
|---|---|
| Clear (`NextUpHeader`, `:807-812`) | Slot (alpha 0 + disabled when `onClear == null`) |
| QueueRow duration (`if (t.durationMs > 0)`, `:845`) | Re-layout inside the row. The title column (weight 1) absorbs it, and More stays at the end |
| QueueRow More button (`onMore != null`) | Always passed today, so it acts as a fixed slot |
| Current-track bars | Overlay on the art |

⚠ **V6 (remote queue swaps its header).** When `liveQueue` arrives, the panel switches from a
plain Column with "Queue · N tracks" and a note to a LazyColumn with "Next Up · N" and rows.
The heading text and style change (`QueueHeading` vs `NextUpHeader`), and the note is replaced.
**Rule:** one structure for all three variants. Use `NextUpHeader("Next Up · N", onClear = null)`
in the not-yet-fetched state too. Put a placeholder in the first row slot (the note "Loading
X's queue…" or a 64 dp spinner row), so the arrival only fills rows under an unchanged header.

Screenshot states: local with upcoming (Clear visible) · local empty ("Nothing queued", Clear
slot invisible) · local radio ("Next Up · Radio") · swipe-to-remove in progress · remote
fetched · remote not fetched (N known / N unknown) · track without duration · current paused
vs playing bars.

---

## 5. Library (Screens.kt:229-267)

| Element | Condition | Layout |
|---|---|---|
| TopBar "Library" + Settings | always | – |
| "Browse": Playlists, Albums, Artists, Tracks | always | – |
| Radio row (`:244`) | `medu` | Re-layout (static) |
| "Yours": Favorites, History, Downloads | always | – |
| "Recently Added" header + shelf (`:249-258`) | `load("recent-albums")` Ready and not empty | Re-layout at the end of the list (nothing below it, so no harm) |

Screenshot states: MĒDU (Radio row) · plain Jellyfin · with and without Recently Added.

---

## 6. Home (Screens.kt:115-225)

Order: TopBar ("Home", Refresh, Settings) → `Loaded(home)` → "Continue where you left off" →
sections in `settings.home` order, filtered by `shown`.

| Element | Condition | Layout |
|---|---|---|
| Spinner (after 250 ms) / error Message + "Try Again" | `home` Loading / Failed (Common.kt:130-135) | Page state |
| "All home sections are hidden…" + Open Settings (`:149-151`) | `visible.isEmpty()` | Page state |
| **Continue where you left off** + one TrackRow, subtitle "Last played on this phone" / "Last played on {name}" (`:154-163`) | `medu`, devices loaded, `p.track == null`, no device `playing`, and some device has `resume` (newest `lastSeen`) (`:134-135`) | Re-layout, inserted at the top. ⚠ V7 |
| `first` top padding of the first section (`:166`) | `index == 0 && resumeFrom == null` | Re-layout |
| Suggestions / **For you** header + up to 6 TrackRows (`:168-176`) | `forYou` not empty (medu, not disliked) or `h.suggestions` not empty; title "For you" when `forYou` is used | Re-layout. ⚠ V7 |
| Played / Updated playlists header + shelf, or EmptyShelf (64 dp) (`:177-189`) | `playlists != null` (separate load) | Re-layout. ⚠ V7 |
| New releases / Recently added / Random / New artists shelf (`:190-205`) | list not empty | Re-layout (part of the `home` load, so no jump) |

⚠ **V7 (Home content jumps after first paint).** Home renders once `home` is Ready, but three
other loads finish later and change the layout above content the user may already be reading:
`devices-home` inserts "Continue where you left off" at the top and changes the first header's
padding; `for-you` replaces the Suggestions title and all 6 rows; `playlists` inserts the
playlist shelves. **Rule:** the first frame of Home content is final for everything above the
fold. **Fix:** inside `Loaded`, also wait while `devicesState`/`forYouState`/`lists` are
`Load.Loading`, with a cap of about 1.5 s. After the cap, render without them, and anything that
arrives later is placed only below what is visible, never above. The cache (`Memo`) keeps later
visits instant.

Screenshot states: loading · error · all sections hidden · plain Jellyfin (Suggestions) · MĒDU
"For you" · Continue (other device) · Continue (this phone) · empty playlist shelves (EmptyShelf
texts) · artists shelf (round cards) · now-playing row marked in For you.

---

## 7. Artist (Screens.kt:499-555)

| Element | Condition | Layout |
|---|---|---|
| TopBar back · More | More when `state is Ready` | Re-layout of the action area only |
| Round cover 180, placeholder person | always | – |
| Name, headlineSmall, centred, **no maxLines** (`:519`) | always | Grows. Allowed (load-time) |
| Meta "N albums · M songs" (`:520-524`) | `meta` not empty | Re-layout (load-time) |
| Overview, 3 lines, tap to expand (`:525`, `:489-495`) | `overview` not blank | Re-layout (user tap) |
| Play / Shuffle / Radio pills | always | – |
| Albums header + shelf | `albums` not empty | Re-layout |
| Songs header + TrackRows; subtitle drops the artist when it is this artist | `tracks` not empty | – |
| "No songs by this artist" | both empty | – |

Screenshot states: full · no albums · no songs, no albums · no art · long name (wraps) ·
overview collapsed/expanded · loading · error.

---

## 8. Album / Playlist (Screens.kt:389-495)

| Element | Condition | Layout |
|---|---|---|
| TopBar back; title "" | always | – |
| Order button Asc/Desc (`:400-404`) | `playlist && Ready` | Re-layout of the action area (load-time) |
| Download-all (None/Queued spinner/Done) · Heart · More (`:405-411`) | `Ready` | Same. Download icon/spinner in a fixed IconButton slot |
| Cover 232, Title (2 lines, ellipsis) | always | – |
| Album artist (accent, tappable when `artistId != null`) (`:432-439`) | `!playlist && subtitle` not empty | Re-layout. Meta top padding compensates (0 vs xs, `:447`) |
| Meta: genres (albums only) · year · N tracks · length | always (parts optional) | – |
| Overview | `overview` not blank | Re-layout (tap) |
| Play / Shuffle | always | – |
| "This album/playlist is empty" | `tracks` empty | – |
| "Disc N" sub-header (`:457-459`) | album with more than one distinct `disc` | Re-layout (load-time) |
| Rows: album → numbered, no art, `compact` 52, subtitle only when `t.artist != album artist`; playlist → art rows 64, subtitle = artist (`:460-466`) | – | ⚠ V8 |

⚠ **V8 (album rows have uneven heights).** `ListRow` uses `heightIn(min = height)` plus 4 dp
row padding and 4 dp column padding (design/Components.kt:70-79). A 2-line row's content is
22 + 19 + 8 + 8 = 57 dp, more than `RowHeight.compact` (52). On compilation or "feat." albums,
rows with a subtitle are 57 dp and rows without are 52 dp, so the list has a ragged rhythm. The
same applies to any `ListRow` that passes 52 dp with an optional subtitle. **Rule:** a list's
rows have one height whatever optional subtitle they carry. **Fix:** remove the inner
`Column.padding(vertical = Space.xs)` (Components.kt:79), so 2 lines = 49 dp ≤ 52. Or raise
`RowHeight.compact` to 58, or give album rows `media` height when any row has a subtitle.
Check every row-height golden test after the change.

Screenshot states: album single-disc · multi-disc · compilation (mixed subtitles) · playlist
Asc/Desc · empty · no art · long title (2 lines) · downloading (spinner icon) / downloaded ·
current track (bars replace the number) · loading · error.

---

## 9. Search (Screens.kt:595-681)

| Element | Condition | Layout |
|---|---|---|
| TopBar "Search", FilterField (clear × when not empty) | always | Clear × appears inside the fixed 44 dp field |
| Recent Searches list | `results == null` (query < 2 chars) and recents not empty | Page state |
| "Search your whole library" | `results == null` and no recents | Page state |
| Spinner | first search (`results` was not Ready) | Page state. Old results stay while retyping (`:626`) |
| Error Message (no retry button) | Failed | Page state |
| "No matches for “q”" | `s.isEmpty && vibe.isEmpty()` | Page state |
| "Sounds like “q”" + TrackRows (`:658-664`) | `medu && looksLikeVibe(q)` and vibe returned tracks | ⚠ V9 |
| Artists / Albums / Playlists shelves, Tracks rows; `first` on the first present section | not empty | Re-layout per query |

⚠ **V9 (vibe results land on top).** Vibe search has its own debounce and request
(`:609-618`). It usually lands after `search` and is inserted **above** the Artists/Albums
results already on screen, pushing them down by up to 12 rows. It also takes the `first`
padding away from the Artists header. **Rule:** results already on screen don't move. **Fix:**
render the results only when both requests have finished, with a vibe cap of about 1.5 s
after which vibe is dropped for that query. Alternatively, place "Sounds like" after Tracks.

Screenshot states: empty + recents · empty + no recents · loading · no matches · regular
results · vibe + regular · error.

---

## 10. Settings (Settings.kt:54-342)

| Element | Condition | Layout |
|---|---|---|
| Account row (initial avatar, user, "server · MĒDU Server · host"), Sign Out | always; "MĒDU Server" part when `medu` | – |
| Library choices: "All Libraries" + one per library (`:89-95`) | libraries when `load("libraries")` Ready | ⚠ V13 |
| Streaming, Playback, Devices, Appearance, Home, Offline, Storage, About groups | always | – |
| MĒDU Echo group (`:116-137`) | `medu` | Re-layout (static) |
| Accent swatch check + border | selected | Overlay inside the 34 dp swatch |
| Home row arrows dimmed at the ends | `canUp` / `canDown` | Fixed IconButton slots |
| "Remove All Downloads" (`:183`) | downloads not empty | Re-layout (rare) |
| Value rows (Device name, Downloaded, Audio cache, version) (`:300-302`) | always | ⚠ V14 |

⚠ **V13 (Library choices pop in).** The first visit shows one row ("All Libraries") and then
inserts N rows, pushing every group below down. **Fix:** while Loading, show the last known
list (Memo) or one fixed-height spinner row, and render Settings once the list is Ready.

⚠ **V14 (long value squeezes the label).** The `Value` trailing text has no width cap or
ellipsis. In `ListRow` it is measured before the weighted title column, so a long device name
squeezes the label to nothing. **Fix:** trailing `Text(maxLines = 1, overflow = Ellipsis,
modifier = Modifier.widthIn(max = 180.dp))`, or make the label unweighted with the value
weighted.

Screenshot states: plain Jellyfin · MĒDU (Echo group) · libraries loaded · long device name ·
with and without downloads · light / dark / each accent.

---

## 11. Downloads (DownloadsScreen.kt:128-231)

| Element | Condition | Layout |
|---|---|---|
| TopBar "Downloads" + back / "Downloaded" + Settings | `root` (offline Home) | Static per route |
| Offline banner + Go Online (`:148`) | `settings.offline` | Re-layout (rare) |
| "Downloading N tracks" + Cancel All, JobRows (max 50), "and N more waiting" (`:149-158`) | `jobs` not empty | Re-layout. List grows and shrinks as jobs finish, which is inherent |
| Empty message in a 420 dp box | `tracks` and `jobs` empty | Page state |
| Summary "N tracks · size", Play/Shuffle | `tracks` not empty | – |
| Filter field (`:172`) | `tracks.size > 8` | Re-layout (rare threshold) |
| JobRow subtitle: "Waiting · artist" / "x of y" / "x" | `running`, `total > 0` | Same slot |
| JobRow progress bar 3 dp (determinate when `total > 0`) (`:223-227`) | `job.running` | ⚠ V15 |

⚠ **V15 (job title jumps when the download starts).** The JobRow is 64 dp with a vertically
centred column. When `running` becomes true, the progress bar (3 dp + 2 dp gap) is added and
title and subtitle move up by about 2.5 dp. **Fix:** always compose the progress bar slot
(alpha 0, or `C.p.track` with 0 progress, while waiting). `animateContentSize` on a fixed-height
row (`:208`) then does nothing and can go.

Screenshot states: empty · downloading only · downloaded only · both · > 8 (filter) · > 50 jobs ·
waiting vs running (determinate / indeterminate) · offline root.

---

## 12. Devices sheet (Devices.kt:74-204)

| Element | Condition | Layout |
|---|---|---|
| Title "Devices" / "Play “T” on…" (`:111`) | `pick.track != null` | Same slot |
| Error text (`:117`) | `devices == null && error != null` | Sheet state |
| Spinner (`:118`) | `devices == null` | Sheet state |
| "Current device" + DeviceRow (active) (`:128-131`) | `current` found (`target` ?: `activeId` ?: this phone) | – |
| "Select another device" + rows (`:132-146`) | `others` not empty (online, this phone, or offline with `resume`) | – |
| Row trailing: "Play here" pill (this phone), "Continue here" pill (offline with resume), ⋮ Forget (offline, not this phone) (`:136-142`, `:177-200`) | as stated; never when `pick.track != null` | Re-layout of the trailing slot |
| Row leading: playing bars (active, not paused) or device icon, in a 48 circle | – | Slot |
| Row dimmed (alpha 0.4) when unusable and no Continue (`:163`) | `!(current \|\| online && controllable)` | – |
| Subtitle `deviceLine` (`:62-71`) | always | – |
| Footnote "Open MĒDU on another device…" (`:148`) | `list.size <= 1` | – |

⚠ **V16 (minor: ⋮ off the gutter).** A row with the Forget ⋮ IconButton keeps
`endPadding = Gutter`, so its icon sits 12 dp inside the gutter, unlike every other trailing
IconButton. **Fix:** `endPadding = if (onForget != null) IconButtonEdge else Gutter` in
`DeviceRow`.

Screenshot states: loading · error · only this phone (footnote) · following another device ·
offline device with resume (Continue + ⋮) · uncontrollable (dimmed) · "Play “T” on…" mode ·
long device names.

---

## 13. Track menu sheet (Sheets.kt:130-301)

| Element | Condition |
|---|---|
| Header: art 48, title, artist; divider | always |
| Start Radio, Similar Tracks, Favorite/Unfavorite | always (label/icon follow `t.favorite`) |
| Dislike (`:174`) | `medu` |
| Album row (`:176`) | `albumId != null && album` not empty |
| Artist row (`:177`) | `artistId != null && artist` not empty |
| Add to Playlist… (→ picker page) | always |
| Play Next, Add to Queue, Play Now | always |
| Play on… (`:185`) | `medu` |
| Download / Cancel Download / Remove Download (`:186-192`) | `DownloadState` |
| Remove from Queue (`:193`) | `menu.queueIndex != null` |
| Remove from Playlist (`:196`) | `playlistId != null && t.playlistEntryId != null` |
| Delete from Jellyfin → confirm dialog | always |
| Playlist picker: back row, filter, "New Playlist…" (only when the filter is blank), "No playlists match", list (max 460 dp) | page 1 |

Layout: re-layout. The list is static while the sheet is open, and the page switch is a user
tap (slide). The sheet scrolls on short screens (`:95`). No violations.

Screenshot states: MĒDU full · plain Jellyfin · no album/artist ids · from queue · from
playlist · downloaded / downloading · picker (empty filter / no match) · delete dialog.

(MediaSheet `:306-345`: fixed list; "Artist" row only when `kind == Album && artistId != null`.)

---

## 14. Login (Login.kt:73-211)

| Element | Condition | Layout |
|---|---|---|
| Glow, card (max 420), logo, "Welcome to MĒDU", subtitle | always | – |
| Server / Username / Password fields (label tint + border when focused) | always | – |
| Error box (`:135-141`) | `error != null` | Re-layout (expandVertically). ⚠ V17 |
| Sign In button 50 dp; Dots instead of the label when `busy`; 60% alpha when busy | always | Slot |
| Footnote "Your password is sent only…" | always | – |

⚠ **V17 (error moves the whole form).** The outer column uses `Arrangement.Center`
(`:110`), so when the error box expands (about 50 dp), the logo and every field shift up by
half its height. The user is looking at the fields when this happens. **Rule:** fields never move.
**Fix:** show the error in the footnote's slot under the button (danger colour, 2 lines
reserved with `minLines = 2`, replacing the footnote while an error exists), so the card height
stays constant. Alternatively, align the card with a fixed top bias instead of centring it, so
growth happens below the button only.

Screenshot states: empty · filled · focused field · busy · error (short / 2-line) · keyboard up.

---

## 15. Echo banner (EchoBanner.kt)

| Element | Condition | Layout |
|---|---|---|
| Whole block | `live` or `asking` not empty (`:51`) | Shell: re-layout (V10). Now Playing: overlay |
| Ask card: dot, "Echo from X", Ignore, Listen (`:53-59`) | per `asking` | – |
| Live card: dot, "Echo from X · N ms" (ms when `latencyMs != null`) | per `live` | – |
| Note "Connecting… · relayed · higher delay · Bluetooth adds delay" (`:75-80`) | any flag set | ⚠ V10 |
| Level meter (0 when muted), mute/unmute, Leave | always | – |
| Volume slider 32 dp (`:89`) | `open` (tap on the card) | Re-layout (user tap) |

⚠ **V10 (Echo banner resizes the page).** In the shell (MainActivity.kt:459) the banner sits
in the column, so it shrinks the page area when it appears. The live card also shrinks by
16 dp when "Connecting…" clears, which happens by itself a moment later, so the mini player and
the page edge move twice. **Rule:** a live card has one height while live. **Fix:** always
reserve the note line (alpha 0 when empty), or put the note inline after the title. Also
decide between overlay and re-layout for the shell: the arrival is rare, so re-layout can stay,
but the card itself must not change height afterwards.

⚠ **V11 (snackbar overlaps the mini player).** The snackbar is offset by a fixed 140 dp above
the navigation-bar inset (MainActivity.kt:488). The navigation bar is 80 dp and the mini
player is about 86 dp (6 + 74 + 6), so with the mini player shown the bottom chrome is about
166 dp and the snackbar covers the mini player's top half. Without the mini player it floats
60 dp too high. **Fix:** measure the bottom chrome (nav + mini + shell echo) with
`onSizeChanged` and pad the snackbar by that height plus `Space.s`.

Screenshot states: ask · live connecting · live settled · relayed + bluetooth · muted ·
expanded slider · two live streams · over Now Playing art.

---

## 16. Shared rows (design/Components.kt, Common.kt)

| Component | Always | Conditional (layout) |
|---|---|---|
| `ListRow` (Components.kt:43-96) | title (1 line, ellipsis), gutter start, `heightIn(min = 56/64)` | leading + gap (re-layout by caller); subtitle (row grows, see V8); `titleMarks` right after the title (`weight(1, fill = false)`, so the marks follow the text); trailing + 8 gap; `endPadding` |
| `TrackRow` (Common.kt:284-334) | title, subtitle, More (…) | art 48 **or** number column 28 (`showArt`); playing bars overlay on art / replace the number when `current` (slot); title accent when `current`; heart 12 dp when `favorite`; download mark (`DownloadMark`, DownloadsScreen.kt:78) when not None; duration before More when `!showArt && durationMs > 0` |
| `SectionHeader` (Components.kt:121-138) | titleMedium, min height 48 | top padding 8 (`first`) vs 20; chevron + click when `onMore`; trailing pushes to the end with an IconButton edge |
| `SubHeader`, `Footnote`, `TopBar` | – | TopBar back button vs gutter spacer when `onBack == null` |
| `Cover` (Common.kt:183-204) | square, `raised` background | placeholder icon at 40% when `url == null` or on error (slot) |
| `MediaCard` (Common.kt:340-363) | cover, title | subtitle (or year) only when not empty and not an artist. ⚠ V18 |
| `Loaded` / `Spinner` / `Message` (Common.kt:130-168) | – | the spinner appears only after 250 ms (no flash) |

⚠ **V18 (minor: shelf/grid cards of unequal height).** `MediaCard` drops its subtitle line
when it is empty. In a LazyRow that is harmless, but in `LazyVerticalGrid` rows the cells get
different heights and the next row's covers don't line up. **Fix:** always reserve the
subtitle line for non-artist cards (empty `Text(" ")` at alpha 0).

Screenshot states (TrackRow): plain · current playing · current paused · favourite · downloaded ·
downloading · numbered (album) with and without subtitle · no art · long title with marks
(marks stay visible, title ellipsizes).

---

## Violations summary

| # | Where | Problem | Fix |
|---|---|---|---|
| V1 | Player.kt:286-305, 310-320 | Mini player title+artist sit 8 dp above the art centre (invisible device line under them) | Fixed 52 dp text box, `Arrangement.Center`; spacer 16 dp only when `remote \|\| resume`; device line overlay at the bottom of the same box |
| V2 | Player.kt:455-503 | Heart centred on a 72 dp column including the hidden device line, 11 dp low in the local state | Heart in a row with title+artist only; device-line slot below that row |
| V3 / V3b | Player.kt:482-484, 559 | Device-line and volume slots are permanent dead space on plain Jellyfin | Reserve both only when `medu` |
| V4 | Player.kt:564, 584 | Long followed-device name squeezes Sleep/Queue | `weight(1f, fill = false)` + ellipsis on DevicesButton |
| V5 | Player.kt:697, 520, 530 | Countdown and times change width each second | Tabular figures (`tnum`) |
| V6 | Player.kt:718-727 vs 775-788 | Remote queue header/structure swaps when `liveQueue` arrives | One structure: `NextUpHeader` + placeholder row until fetched |
| V7 | Screens.kt:130-189 | Continue / For you / playlist shelves arrive after first paint and push Home | Wait for all loads (≤ 1.5 s cap); late items only below the fold |
| V8 | Components.kt:70-79; Screens.kt:460-466 | 2-line ListRow is 57 dp > compact 52, so album rows have uneven heights | Drop the inner column padding, or compact = 58 |
| V9 | Screens.kt:609-618, 658-670 | Vibe results inserted above results already on screen | Render after both finish (vibe cap 1.5 s), or put vibe last |
| V10 | MainActivity.kt:459; EchoBanner.kt:75-80 | Echo note line appears/disappears, so the banner and page edge move | Reserve the note line (or inline it) |
| V11 | MainActivity.kt:488 | Snackbar fixed 140 dp overlaps the mini player | Pad by the measured bottom chrome height |
| V12 | MainActivity.kt:460, 481; Player.kt:265, 373 | Exit animations render empty (track already null) | Keep the last non-null state for the exit |
| V13 | Settings.kt:89-95 | Library rows pop in and push all groups | Show cached rows / a fixed placeholder until Ready |
| V14 | Settings.kt:300-302 | Long value squeezes the label | Cap the value width + ellipsis |
| V15 | DownloadsScreen.kt:223-227 | Job title jumps when the progress bar appears | Always reserve the bar |
| V16 | Devices.kt:158-201 | ⋮ Forget not on the IconButton edge | `endPadding = IconButtonEdge` when trailing has ⋮ |
| V17 | Login.kt:110, 135-141 | Error box re-centres the form (fields move) | Error in a fixed 2-line footnote slot under the button |
| V18 | Common.kt:358-360 | Grid cards without a subtitle are shorter, so grid rows don't line up | Reserve the subtitle line for non-artist cards |

## Status (2026-11-19, second round)

**Fixed**
- **V1** The mini player has a fixed body: three text lines or the 48 dp art, whichever is taller. The text block is centred on the art in both its 2-line and 3-line forms. The device line is an overlay with the same structure, so it lines up exactly.
- **V2** The heart sits in the title/artist row. The device line has its own reserved row.
- **V3 / V3b** The device-line slot and the empty volume row are reserved only on a MĒDU Server (`app.medu`, static per session). Plain Jellyfin has neither. Goldens: `now-playing/jellyfin-local-playing*.png`.
- **V4** The devices button is capped at 220 dp and ellipsized.
- **V5** Times and the sleep countdown use `tnum` (tabular figures).
- **V6** Another device's queue shows "Next Up" plus a "Loading X's queue…" note until it is fetched.
- **V7** Home waits up to `HOME_SETTLE_MS` (1.5 s) for the MĒDU probe (`AppContainer.meduKnown`), the device list and the playlists before its first frame. "Continue where you left off" is decided at that first frame and is never inserted later. On a MĒDU Server the first section is "For you" from the first frame, with 6 `TrackRowPlaceholder` rows of the final height that fill in place. It falls back to Suggestions only when For you has no picks. Playlist shelves hold a `ShelfPlaceholder` of a shelf's height while loading. Checked on the emulator with a cold-start burst: section headers keep the same y from the first frame on.
- **V8** `ListRow` drops the inner column padding for one-line subtitles. Title + subtitle are 41 dp, so rows are one height with or without a subtitle (album rows measure 56 dp each, set by the 48 dp "…" button). Multi-line notes (`subtitleLines > 1`) keep their padding.
- **V9** Regular search results render as soon as they arrive. "Sounds like" always comes **after** them, so its arrival moves nothing. With no regular match, the page waits for the vibe search (≤ 15 s) instead of flashing "No matches". Checked on the emulator ("hotline bling billie": 5 tracks + 1 album first, vibe below, nothing moved between frames).
- **V10** The live Echo card always reserves its note line (blank when empty), so "Connecting…" clearing no longer changes its height.
- **V11** The snackbar sits `Space.s` above the measured bottom chrome (Echo banners + mini player + navigation bar), and above the controls over Now Playing. Checked on the emulator: "Added to queue" floats above the mini player.
- **V12** The mini player and Now Playing exit animations draw the last state that had a track (`lastWithTrack`). The mini player now slides out instead of collapsing.
- **V13** Settings waits for the library list (≤ 1.5 s, cached afterwards) and shows every library row at once. Checked on the emulator.
- **V14** Setting values are capped at 180 dp and ellipsized (golden: a long device name).
- **V15** A waiting download job reserves its 3 dp progress line, so the text doesn't move when it starts.
- **V16** The ⋮ Forget button ends the row on `IconButtonEdge`, after "Continue here". In "Play “T” on…" mode the ⋮ is hidden.
- **V17** The sign-in error replaces the note in one fixed 2-line slot under the button, so the card and fields never move (`LoginScreenshotTest.anErrorDoesNotMoveTheFields`). The glow behind the card now fades out within its box on every density; it used to end in a hard edge on hdpi.
- **V18** Album and playlist cards always reserve the subtitle line, so grid rows line up. Artist names under round pictures are centred.

**Also changed in this round:** the artist page's overview is centred like the header. Album cards on the artist page show the year instead of repeating the artist. The playlist and album overview are centred too.

**Guarded by golden tests:** `app/src/test/screenshots/{mini,now-playing,queue,rows,screens,login}/*.png` (89 images).
- **Commands:** record with `./gradlew :app:recordRoborazziDebug`. Every `:app:testDebugUnitTest` verifies the goldens (`roborazzi.test.verify=true` in gradle.properties), and any pixel change fails the build.
- **Screens** (`ScreensScreenshotTest`, run once dark and once light, against `FakeServer` in `FakeBackend.kt`): Home (MĒDU / Jellyfin), Library (MĒDU / Jellyfin), Artist (albums row + every song; no albums + long name), Album (two discs, mixed subtitles), Playlist, Search (empty / recents / results / vibe / vibe only / no matches), Settings (MĒDU / Jellyfin, full height), Devices sheet content (following / local / last state / only this phone / loading / error / Play on…), Track menu (MĒDU / plain Jellyfin, with Remove from Playlist).
- **Test hook:** `AppContainer.showBackendForTests(backend, medu)` shows screens against a fake server without a sign-in or a device feed. The sheets render their content composables (`DevicesContent`, `TrackMenuContent`), because a `ModalBottomSheet` is a separate window.
- **Bounds tests:**
  - `MiniPlayerScreenshotTest.textBlockIsCentredOnTheArtAndNothingMoves`: text centre is within ±1 dp of the art centre in the local, following, last-state and buffering states. Art, bar and card height are identical across them.
  - `NowPlayingScreenshotTest.titleBlockAndHeartNeverMove` (now on a MĒDU Server, as in the app).
  - `LoginScreenshotTest.anErrorDoesNotMoveTheFields`.

**Open:** none of V1–V18. Not covered by goldens yet: Downloads (V15 is checked by reading the code only), the Echo banner (V10 likewise), and the Radio, Similar, Favorites, History and grid pages.
