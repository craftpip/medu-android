# MĒDU Android: rebuild plan

Status: audit and plan, 2026-11-19. Read-only audit of the code at `7c91354` plus uncommitted edits seen that day. Paths are relative to `app/src/main/java/pe/boniface/medu/` unless stated. References: desktop `~/space/medu/src/{app,playback,party,remote,artwork}.rs`; server `~/space/medu-server/plans/one-player.md`, `plans/echo.md`, `medu_server/{api,devices}.py`.

**Verdict:** do an incremental rewrite behind stable interfaces, not a big-bang rewrite. The pure logic in `data/` and `player/EchoProtocol.kt` is good and has unit tests. The damage is concentrated in three places:

- `player/PlayerConnection.kt` (883 lines), a God object;
- the way `player/PlaybackService.kt` and `player/Remote.kt` write to ExoPlayer behind its back;
- composables that do I/O themselves.

The UI only consumes `PlayerUi` and a few `StateFlow`s, so the producer can be replaced without rewriting the screens all at once.

---

## 1. Audit

### 1.1 The two reported bugs: root causes

**Bug A: the mini player flickers between "Desktop" and the artist.**

The mini player shows the device name *instead of* the artist whenever `state.remote != null`, and only for the centre pager item (`ui/Player.kt:286-297`). Any of the following makes it flip:

1. **Following turns off and on.** `PlayerConnection.emit()` (`player/PlayerConnection.kt:103-113`) shows the *local* paused queue (its track and artist) whenever `remote == null`, and the remote track plus "Desktop" otherwise. Several things toggle `remote` with no hysteresis:
   - **Pin grace expiry.** `pinTo()` re-runs `decide()` after `PIN_GRACE_MS + 200` (`:513-523`). If the server hasn't made the picked device active by then, `followTarget` (`data/Party.kt:141-162`) returns `null`, so the app un-follows, then follows again on the next push. The desktop has no pins: it trusts `active` (`~/space/medu/src/party.rs:138-150`).
   - **`exoPlaying` feedback.** `PlaybackService.Reporter.onIsPlayingChanged` calls `setLocalPlaying` (`player/PlaybackService.kt:341-343`), which runs `decide()` (`PlayerConnection.kt:754-759`). The phone's own ExoPlayer is still driven while following (see the RemoteLink point below), and every local play or pause blip un-follows and then re-follows.
   - **Old poll results applied after newer pushes.** `DeviceFeed.fetch()` only checks `backend === b` (`player/DeviceFeed.kt:68-74`). A slow poll started before the socket's first message, or a `refresh()` 700 ms after each command (`PlayerConnection.kt:742-748`), can apply an older list after a newer socket push.
   - **Feed and backend restarts.** `MeduApp.open()` builds a new backend instance on every device-name or library change (`MeduApp.kt:80, 155`). `watchFeed` then calls `follow(null)` whenever the combined flow changes (`PlayerConnection.kt:545-555`).
   - **`medu` starts as false.** `_medu` starts `false` and flips after `meduProbe()`, which has a 2 s timeout (`MeduApp.kt:55-66`, `data/Jellyfin.kt` `meduProbe`). Until then `followTarget(auto=false)` returns `null`, so a slow probe means local first, then a jump to remote.
2. **Swipes and track changes flip the label by design.** The neighbour items in `MiniTrackPager` always show the artist (`current=false`), and the centre item shows the device name. When a swipe commits, the neighbour becomes the centre item, so the subtitle text swaps at the end of every slide (`ui/Player.kt:188-198, 250-253`).
3. **The notification and lock screen disagree with the app.** `RemoteDevicePlayer` sets `subtitle = "On Desktop"` with `artist` (`player/RemoteDevicePlayer.kt:233-239`). Some System UI versions prefer the subtitle and others the artist.

**How to confirm before fixing (phase 0):**
- log every follow transition with its reason (pin expiry, local playing, null active, feed restart) and the list's source and sequence number;
- run `adb logcat -s MEDU` while the desktop plays.

The existing `Devices: following` / `stop following` lines (`PlayerConnection.kt:594, 608`) already show the flips; when I checked, the buffer had been cleared by a reinstall.

**The fix (by design, not a patch):**
- one `PlayerUiState` with `artist` always under the title;
- the device shown in a separate "Playing on X" strip, which one-player.md already asks for;
- `ConnectManager` follows `active_device_id` exactly as the desktop does, with a single "transfer pending" state instead of time-based pins;
- feed messages carry a monotonic sequence, and stale ones are dropped.

**Bug B: the album art is wrong.**

1. **The server sends album art for the remote track.** It sends `image_id = AlbumId if AlbumPrimaryImageTag else Id` (`medu_server/devices.py:120`). For singles grouped under one album such as "NA" (on screen right now on the emulator: "Playing on Desktop · NA · Sans lendemain"), that is another song's cover. The phone builds the URL from it (`data/Party.kt:313`, `data/Jellyfin.kt` `coverFor`). Local tracks use the opposite rule, track first and album second (`data/Jellyfin.kt:206`).
2. **The art is corrected late, and sometimes never.** `known()` swaps in the track's own image only after `fetchTrack()` returns (`PlayerConnection.kt:652-673`), so the cover changes mid-display. If the fetch fails it stays wrong, because `fetchingTracks` is cleared but nothing retries. The queue panel's tracks come from `deviceQueue()` mapped with `track()` (correct art), so the current item and its own queue entry show different covers.
3. **Untagged URLs are cached forever.** `coverFor()` builds URLs with no `tag` (`data/Jellyfin.kt:463-464`). The Coil disk cache runs with `respectCacheHeaders(false)` (`MeduApp.kt:159-165`), so an untagged URL is cached indefinitely and a changed cover never refreshes. The same image is also cached twice, under the tagged and the untagged key.
4. **`ArtworkColor` also keys on the URL** (`ui/ArtworkColor.kt:23-28`), so the glow behind the art follows whichever wrong URL was shown first.

**The fix:**
- one `ArtworkRef(itemId, tag?)` type and one `ArtworkUrls` builder, with the cache key `"${itemId}:${tag}"`;
- remote tracks always hydrated through `TrackRepository` before their art is shown, with a placeholder (not the album cover) until then;
- ask the server to send the track's own image id and tag. This is a small `devices.py:track()` change: prefer `ImageTags.Primary` on the item, then fall back to the album, and add `image_tag`.

### 1.2 State management

- **Several sources of truth for "what plays":**
  - ExoPlayer itself, written by `PlayerConnection` through the MediaController and directly by `RemoteLink` (`player/Remote.kt:250-303`) and `PlaybackService.restore()` (`PlaybackService.kt:198-208`);
  - `PlayerConnection.localUi`, a stale copy that only updates while `deviceInfo` is LOCAL (`:761-783`);
  - `PlayerConnection.original` (shuffle order), which `RemoteLink` bypasses: it sets `player.shuffleModeEnabled` and calls `forgetQueueState()` (`Remote.kt:293-294`);
  - the `radio` refill state, which runs only while the UI's controller publishes (`:422-447`), so a radio queue doesn't refill in the background without UI events.
- **UI state shared across layers.**
  - The service reads it back: `Reporter.playState()` sends `shuffle = app.player.state.value.shuffle` (`PlaybackService.kt:296`). While following, that is the **remote device's** shuffle, reported as this phone's own.
  - `RemoteDevicePlayer.getState()` reads `connection.state.value` (`RemoteDevicePlayer.kt:198`), the merged UI state, rather than a remote model.
  - `Sheets.kt:237` reads `a.player.state.value.queue` imperatively.
- **Optimistic writes with no reconciliation.** `toggle()`, `seekTo()`, `toggleShuffle()`, `setRemoteRepeat()` and `toggleRemoteMute()` mutate `remote` locally (`:283-381, 716-727`). The next push overwrites them, so the play/pause icon can bounce. Only volume has a hold window (`volumeWanted`, `:627`). The same "pending until confirmed" idea should cover every remote command.
- **Global mutable singletons:** `MeduApp.instance` is used from player code (`PlayerConnection.kt:159-163, 427, 543, 806`), `Remote.kt:118` and `PlaybackService.kt:58`, alongside `JellyfinAuth.deviceName` (`MeduApp.kt:72-79`), `EchoHub` (`player/Echo.kt:71`) and `Memo` (`ui/Common.kt:108`). Nothing in `player/` can be built in a unit test.
- **Two-way callback wiring.** `PlayerConnection.onFollowChanged` is a single nullable lambda set by the service (`PlaybackService.kt:190-194`). If the service isn't running, follow changes don't move the media session. If the service restarts, the state at that moment is replayed once, but any follow change between `onDestroy` and the next `onCreate` is lost.

### 1.3 Threading and coroutines

- **Unbounded scopes.** `PlayerConnection.scope` (`:116`) and `MeduApp.scope` (`MeduApp.kt:47`) use `SupervisorJob + Main` and are never cancelled. That is acceptable for app-lifetime objects, but `sendRemote` launches unbounded jobs (`:742`), so 10 taps send 10 commands and 10 refreshes, with no ordering or deduplication.
- **Main-thread work.**
  - `Reporter.save()` serialises the whole queue to JSON and writes SharedPreferences on Main: on every transition, every play/pause, every timeline change and every 10 s (`PlaybackService.kt:271-275, 333, 346, 358, 382`). That is O(queue) work on the playback thread.
  - `trackOf()` decodes JSON from the extras for every item on every `publish()` (`PlayerConnection.kt:767, 824-834`), so a 1000-track queue means 1000 JSON decodes per player event.
- **Report storms.** The `ContentObserver` on `Settings.System.CONTENT_URI` uses `notifyForDescendants=true` (`PlaybackService.kt:133-135`), so *any* system setting change fires `requestReport()`.
- **Background threads.** `RemoteLink.play()` uses `Dispatchers.IO` correctly. `Echo.kt:332-333` starts raw `Thread`s, which is fine for audio, but their lifecycle is tied to `EchoReceiver.close()` only.
- **Cleanup on failure.** `DeviceFeed` and `RemoteLink` hop to Main correctly, but the `fetchTrack`/`fetchQueue` jobs aren't cancelled when the follow target changes (`:662-688`). Only the `remote.device.id` check guards them.

### 1.4 The Media3 service/controller split

- **The UI's controller is also the source of local state.** While following, the session's player is swapped to `RemoteDevicePlayer` (`PlaybackService.kt:186-194`), so the UI's `MediaController` sees the stand-in. `publish()` then has to *ignore* its own controller (`PlayerConnection.kt:765`), and the local queue goes stale. The UI should never read local state through a controller that can point at the remote.
- **Queue edits bypass the controller.** `RemoteLink` (owned by the service) edits ExoPlayer directly while `PlayerConnection` edits it through the controller. There are two writers, and each keeps its own model of the queue.
- **Weak metadata path.** `trackOf()` round-trips the full `Track` as JSON in `MediaMetadata.extras` (`:791-799`). Extras are dropped by some controllers, so the code falls back to a reduced `Track` (`:827-833`), and favourites and art can then disagree.
- **Recommended structure:**
  - the service owns ExoPlayer and a `QueueController`, the single writer, which holds the shuffle order, radio refill and the play/next/last commands;
  - local and remote commands both go through the `QueueController`;
  - the UI gets local state from a service-side `LocalPlaybackState` flow, through a bound in-process `Binder` or a shared app-scoped holder, *not* from the session controller;
  - `MediaSession` stays for the system UI only.

### 1.5 Networking

- **`Net.call`** (`data/Net.kt:53-65`) is decent: it maps errors to `ApiException` and runs on IO. However:
  - there are no retries except OkHttp's `retryOnConnectionFailure`;
  - nothing handles 401 globally (no sign-out or re-auth prompt), so an expired token gives a toast on every screen;
  - there is no per-request cancellation tied to the screen.
- **`JellyfinBackend`** (`data/Jellyfin.kt`, 580 lines) mixes five things: auth, the Jellyfin library, MĒDU server endpoints, Party (two implementations switched by a mutable `medu` flag, `:449-455`) and DTO mapping. `MeduApp.open()` sets `medu` and `libraryId` as mutable fields on a shared instance (`MeduApp.kt:99-102, 152-155`).
- **Devices socket.** It treats close code `4401` as "rejected" (`DeviceFeed.kt:116`), but the server closes with `1008` (`medu_server/api.py:187`). It also starts polling and the socket together (`:356-357`); after the first push, the list it applies can be an older one (see Bug A).
- **The devices socket and RemoteLink each build their own OkHttp client** (`DeviceFeed.kt:332`, `Remote.kt:120`). That is fine, but each derives its own URL and auth string. Centralise this.

### 1.6 Image loading

- **No canonical image identity.** There are three URL builders (`image()` and `coverFor()` in `data/Jellyfin.kt:194, 463`, and the mosaic URI) and two cache policies (Coil, plus Media3's `DataSourceBitmapLoader` for the notification, `PlaybackService.kt:157`). The notification bitmap and the in-app art can show different images for the same track.
- **Placeholders.** `Cover()` (`ui/Common.kt:173-194`) uses `remember(url)` correctly, but nothing renders while the image loads (no `placeholder`), so the background colour pops in. The mini pager composes neighbour covers ahead of time, which is good; keep that.

### 1.7 Navigation

- The custom `Nav` with a back stack per tab (`ui/MainActivity.kt:159-204`) is reasonable, but:
  - it is held in `remember` and lost on process death (`configChanges` in the manifest saves it from rotation, not from being killed);
  - Now Playing, sheets and the Devices picker are booleans and nullable fields on `Actions` (`:213-217`), so they are not navigable or saveable;
  - pages are keyed only by route, and the data loads in the composable (`load()`, `ui/Common.kt:86-105`).
- **Keep:** the per-tab stack idea and the custom `Nav`. Make it saveable and move the overlays into it.

### 1.8 Persistence

- `Store` (`data/Store.kt:56-117`) writes JSON blobs to SharedPreferences. That is acceptable for settings, not for the queue:
  - `queue` is rewritten wholesale, very often, on Main (§1.3);
  - `account`, including the token, sits in plain prefs; move it to `EncryptedSharedPreferences` or keep it but note it;
  - `Memo` is a process-global page cache keyed by strings like `"albums"` with no account or library scope. It is cleared by a `LaunchedEffect(backend)` *after* the first composition with the new backend (`MainActivity.kt:421`), so a stale page can flash.

### 1.9 Testability and tests

- **Good unit tests exist for the pure parts:** `OnePlayerTest`, `PartyTest`, `EchoTest`, `HomeTest`, `DownloadsTest`, `MeduServerTest`, `RadioPageTest`, `SquareArtTest`, `PlaylistMosaicTest`, `RadioQueueTest` and `PlayerDetailsTest` (`app/src/test/...`).
- **Nothing that matters at runtime is tested:** the `PlayerConnection` state machine, follow/unfollow, the media session swap, reporting and the RemoteLink commands all depend on `MeduApp.instance` and Android types. There are no instrumented tests.

### 1.10 Dead or duplicated code

- `PlayerConnection.refreshDevices()` (`:539`) and `bufferedPosition()` (`:153`) are unused.
- `Party.devices()` and `parseDevices()` are used by tests only (`data/Party.kt:169, 280`).
- `PartyAction.RESUME` and `STOP` are only map entries.
- There is a duplicate KDoc at `PlayerConnection.kt:365-366`.
- `ServerKind.Medu` builds the same `JellyfinBackend` (`MeduApp.kt:98`).
- `deriveActive` and `notePlayingSince` duplicate the server's rule. That is only needed for old servers, and one-player.md says plain Jellyfin is local-only. Drop it once the server always sends `active_device_id`, which it does now (`devices.py:376`).
- `volumeToast` and the volume key handling in the Activity (`MainActivity.kt:108-123`) duplicate the session's remote volume (`RemoteDevicePlayer.kt:271-277`).

### 1.11 UI, spacing and alignment (user report: "Library listings not equally spaced, alignment not good")

Seen in the code, and in a screenshot of the emulator's current screen (Now Playing while following the desktop). I did not navigate to Library on the emulator, so the app's state was left alone.

- **No gutter token.** Content starts at different x positions on different screens:
  - `TopBar` title at 4+12 = **16 dp** (`ui/Common.kt:234, 241`);
  - `LibraryLink` at **18 dp** (`ui/Screens.kt:259`); `SectionTitle`, `TrackRow` and `Shelf` at **16 dp** (`ui/Common.kt:256, 318, 397`);
  - Settings rows at 16+14 = **30 dp**, with their group headers at 16+4 = **20 dp** (`ui/Settings.kt:68, 70, 88, 311`);
  - Devices sheet **20 dp** (`ui/Devices.kt:92, 127, 144`); track sheet **20 dp**, header **18 dp**, playlist picker 18 dp, back row 14 dp (`ui/Sheets.kt:100, 114, 257, 270`);
  - Now Playing **22 dp** (`ui/Player.kt:362`); Login 22 dp (`ui/Login.kt:107`); Home's "Continue" card 16+18 (`ui/Screens.kt:212-213`).
- **Library page specifically** (`ui/Screens.kt:225-267`):
  - icons and labels sit 2 dp right of the title and of the "Recently Added" header;
  - the rows are ~52 dp high (vertical padding 14×2 + 24 dp icon), against 62 or 54 dp for track rows;
  - the only grouping is an unlabelled `Spacer(10.dp)` between Radio and Favorites (`:237`), so the gaps look uneven. There is no divider and no header;
  - the label is 17 sp, while track titles are 15 sp and the top bar title is 20 sp.
- **No type scale in use.** `Theme.kt:115-125` defines a Material 3 `Typography`, but the UI uses it once (`Common.kt:152`). There are **17 distinct hard-coded `fontSize` values** (11, 11.5, 12, 12.5, 13, 13.5, 14, 14.5, 15, 16, 17, 18, 19, 20, 22, 23, 24 sp) across `ui/*.kt`.
- **Spacing is off-scale.** Horizontal paddings use 4, 6, 8, 10, 12, 14, 16, 18, 20 and 22 dp. `spacedBy` uses 1, 3, 4, 7, 8, 12 and 14 dp. Card spacing is 14 dp in both `Shelf` and `GridScreen` (`Common.kt:397`, `Screens.kt:289`); card captions use `Spacer(7.dp)` (`Common.kt:385`).
- **Rows are hand-built per file.** `LibraryLink`, `TrackRow`, `DeviceRow`, the sheet `Item` rows, Settings `Row(...padding(14.dp))` ×15 and `HomeRow` each pick their own height and padding.

---

## 2. Keep vs rewrite

| Keep (move into the new layout, little or no change) | Why |
|---|---|
| `player/EchoProtocol.kt` (cipher, replay window, jitter buffer, resample, offer parsing) | Pure, matches the echo.md wire protocol, covered by `EchoTest` |
| `data/Party.kt` pure helpers: `parseDeviceList`, `parseDevicesMessage`, `commandBody`, `reportBody`, `playWindow`, `extrapolate`, `volumePercent`/`volumeStep`, `repeatWord`/`repeatFromWord`, `sessionDevices`/`sessionQueue` | Correct against `devices.py`/`api.py`; tested |
| `player/Remote.kt` `parseRemote`, `reconnectDelay` | Pure, correct |
| `data/Net.kt` | Sound; add a 401 hook and a retry policy |
| `data/Home.kt`, `RadioPage.kt`, `Downloads.kt` helpers, `player/SquareArt.kt`, `ui/PlaylistMosaic.kt` (fetcher), `describeAudio`, `nextRepeat` | Pure and tested |
| `PlaybackService` data-source stack (`LocalOrStreamed`, `SimpleCache`, `ResolvingDataSource` auth, load control) | Correct and well tuned |
| `player/Echo.kt` receiver threads and `OpusDecoder` | Works; only wiring changes (owned by `EchoManager`, no global `EchoHub`) |
| `ui/Theme.kt` palette, `ui/Player.kt` visual layout, `MiniTrackPager` gesture code | The visuals are fine; only their inputs change |

| Rewrite | Why |
|---|---|
| `player/PlayerConnection.kt` | God object: local queue, remote follow, feed, sleep, radio and the UI merge in one class; root of Bug A |
| `followTarget`/`Pin` in `data/Party.kt` | Replace with a desktop-equivalent rule plus an explicit `TransferPending` state |
| `player/RemoteDevicePlayer.kt` | Keep the idea; read `ConnectState` instead of UI state |
| `PlaybackService` wiring and `Reporter`; `Remote.kt` `RemoteLink.play/playstate` | Single writer (`QueueController`); report from the queue model, not UI state |
| `player/DeviceFeed.kt` | Mostly keep; add sequence numbers and stale-drop, use code 1008, poll only while the socket is down |
| `data/Jellyfin.kt` | Split into `JellyfinApi` (library), `MeduApi` (backend/v1), `ConnectApi` (devices) and `Mappers`; no mutable `medu`/`libraryId` |
| `MeduApp.kt` | Becomes `AppContainer` (manual DI) |
| `ui/MainActivity.kt` `Actions` and the screens' `load()`/`Memo` | Per-screen state holders with explicit Loading/Empty/Error/Content; caches scoped per account+library |
| Row and spacing code in all of `ui/*` | Design system (§3.8) |

---

## 3. Target architecture

### 3.1 Packages

```
pe.boniface.medu
  app/        AppContainer (manual DI), MeduApplication, Session (account+server+library, immutable)
  core/       Net, Json, Result/ApiError, Clock, Dispatchers (injectable), Logger
  api/        JellyfinApi, MeduApi, ConnectApi (+ DTOs, mappers), ArtworkUrls
  data/       LibraryRepository, TrackRepository (by-id cache + hydration), DeviceRepository (feed),
              SettingsStore, QueueStore (debounced, IO), DownloadsRepository
  connect/    ConnectState (pure), ConnectReducer (pure), ConnectManager (effects), RemoteCommands
  playback/   PlaybackService, QueueController (single writer to ExoPlayer), LocalPlaybackState,
              Reporter, RemoteControlLink (Jellyfin /socket → QueueController), RemoteSessionPlayer
  nowplaying/ NowPlayingRepository → PlayerUiState (the one thing the UI reads)
  echo/       EchoProtocol, EchoReceiver, EchoManager
  ui/         design/ (tokens, ListRow, SectionHeader, Cover, TopBar), screens/*, nav/
```

There is one Gradle module. Splitting into modules isn't worth it at roughly 10k lines; package boundaries plus `internal` are enough.

### 3.2 One source of truth for the player UI

```kotlin
data class PlayerUiState(
  val source: Source,                // Local | Remote(deviceId, deviceName)
  val track: TrackUi?,               // title, artist, album, art: ArtworkRef, favorite
  val playing: Boolean, val buffering: Boolean,
  val position: PositionClock,       // positionMs + atElapsed + rate; UI extrapolates, never asks a player
  val durationMs: Long,
  val queue: QueueUi,                // items + index; Loading while a remote queue is being fetched
  val shuffle: Boolean, val repeat: Repeat,
  val volume: VolumeUi?,             // remote only, with a pending flag
  val pending: Set<PendingOp>,       // optimistic ops awaiting confirmation
  val error: String?, val sleepAt: Long?, val quality: String?, val radio: Boolean,
)
```

- **How it is built:** `NowPlayingRepository` computes `combine(connect.state, local.state, trackRepo.hydrated)`, then `when (connect.mode) { Local -> fromLocal(...); Following(d) -> fromRemote(d, ...) }`. This is one pure function, `derive()`, with unit tests.
- **Only one side is ever shown.** Exactly one of the local or remote side feeds the output, and switching is a single, logged event.
- **Rendering rules:** the artist is always under the title, and "Playing on X" is a separate accent strip above the mini player and in Now Playing. Neighbours in the pager use the same subtitle rule.
- **Optimistic state** lives in the `ConnectManager` as pending operations with a deadline, mirroring the existing `volumeWanted`. A push that confirms or times out an operation clears it, so there is no bouncing.

### 3.3 Connect manager (one-player.md, exactly)

- **`ConnectState`** holds:
  - the device list and its sequence number;
  - `activeId`, from the server only;
  - `mode`: `Local` / `Following(deviceId)`;
  - `transfer`: `None` / `Pending(to, sinceElapsed)`;
  - `localPlaying`.
- **The reducer is pure.** Inputs: `DevicesReceived(list, seq)`, `LocalPlayingChanged`, `PickDevice(d)`, `PlayHere`, `TransferDone`/`TransferFailed`, `Tick(now)`, `SignedOut`/`MeduChanged`.
- **Rules (one-player.md "Clients"; desktop `party.rs:138-150`):**
  - plain Jellyfin → always `Local`;
  - `localPlaying` → `Local`;
  - active is another online, controllable device → `Following(active)`;
  - active is null or this device → `Local`;
  - the active device goes offline → `Local`, no auto-play, one "X disconnected" notice;
  - `Pending(to)` holds the mode the user picked until the list shows `active == to`, or the transfer call fails, or 10 s pass. On a timeout, show an error instead of silently flipping.
- **Effects** run in `ConnectManager`: transfer and command calls through a **serial command channel** (ordered, with idempotent deduplication of PLAY_PAUSE bursts), queue fetches keyed by `(deviceId, trackId, queueLength)`, and track hydration.
- **DeviceRepository:**
  - socket first; poll every 3 s only while the socket is down or before its first message, with backoff of 1, 2, 5, 15 then 30 s;
  - a feed `seq` stamped per accepted message: poll results launched before the latest push are dropped;
  - close code 1008 or HTTP 401/403 are treated as auth failures and go to the session's 401 handler.
- **Media session.** `RemoteSessionPlayer` (the renamed `RemoteDevicePlayer`) reads `PlayerUiState` where `source == Remote`. The service collects `connect.mode` and swaps `session.player`. There is no lambda callback.

### 3.4 Playback (local)

- **`QueueController`** lives in the service and is the only writer to ExoPlayer. It holds the queue and its unshuffled order, radio refill (triggered from ExoPlayer events, so it works in the background) and the sleep timer. It exposes `StateFlow<LocalPlaybackState>`.
- **Commands from both sides go through it:** UI play actions while `Local`, and `RemoteControlLink` (Jellyfin `/socket`) commands.
- **`Reporter`** reads `QueueController` state for shuffle, repeat and queue, never UI state. It reports on a 300 ms debounce, plus every 10 s while playing. It listens to `VOLUME_CHANGED_ACTION` only, without the `Settings.System` observer.
- **`QueueStore`** saves on a 2 s debounce on IO, plus on `onDestroy`.
- **Metadata.** Items carry `mediaId` only. `Track` data comes from `TrackRepository`'s in-memory cache, so there is no JSON in the extras. The notification art uses the same `ArtworkUrls` as the in-app art.

### 3.5 Repositories and API

- **Three interfaces:** `JellyfinApi` (library, auth, reports), `MeduApi` (ready, radio, recommendations, vibe, feedback, events, playlists) and `ConnectApi` (devices list, socket URL, queue, transfer, command, matching `api.py:175-216`).
- **`Session`** is immutable (server, user, token, deviceId, libraryId, isMedu). Changing the library or device name creates a new `Session`, which every repository observes; nothing mutates a shared backend.
- **Caching.** `LibraryRepository` caches per `Session.key` in memory, as stale-while-revalidate, which replaces `Memo`. `TrackRepository` keeps an LRU of tracks by id, with batch hydration.
- **Errors.** `ApiError` is a sealed type: Offline, Unauthorized, NotFound, Server or Unknown. Unauthorized goes to one place, a sign-in-expired banner that leads to Login.

### 3.6 Echo

`EchoManager` in the container replaces the `EchoHub` object. The service starts and stops the receiver from `combine(session, settings)`. Keep `EchoProtocol` as it is; re-check it against the echo.md wire section in phase 7.

### 3.7 DI

A manual `AppContainer` created in `Application.onCreate`. The service and Activity get it through `(application as MeduApplication).container`. The constructors take interfaces plus `CoroutineScope`, `Clock` and `CoroutineDispatcher`, so they can be tested with fakes. No Hilt.

### 3.8 Design system (`ui/design/`)

- **Spacing tokens:** `Space.xs=4, s=8, m=12, l=16, xl=24, xxl=32` dp. `Gutter = 16.dp` is used by **every** screen, sheet and header.
- **Row heights:** `RowHeight.single = 56.dp` (nav links, settings, sheet actions), `RowHeight.media = 64.dp` (track or device with art), `RowHeight.compact = 52.dp` (numbered album tracks).
- **Components:**
  - `ListRow(leading, title, subtitle?, trailing, onClick, onLongClick)`, the only row component. `TrackRow`, `DeviceRow`, the Library links, Settings rows and sheet items are thin wrappers around it;
  - `SectionHeader(text, action?)`: `titleMedium`, `Gutter` start, `Space.xl` top, `Space.s` bottom;
  - `TopBar`: the title starts at `Gutter` with or without the back button (the back button's slot sits in the 16 dp inset);
  - card grid and shelf: `Space.m` gaps, a `Space.s` caption gap, and one card-width formula shared by both.
- **Typography:** Material 3 roles only, with no raw `fontSize` in screens:
  - `titleLarge` for page titles, `titleMedium` for section headers;
  - `bodyLarge` for row titles, `bodyMedium` for subtitles;
  - `labelMedium` for metadata and durations, `labelSmall` for badges.

  Add a lint check: grep CI for `fontSize =` outside `ui/design/`.
- **Library page:** two labelled groups ("Browse": Playlists, Albums, Artists, Tracks, Radio; "Yours": Favorites, History, Downloads), each built from `ListRow(single)` with `Space.s` between groups and the same gutter as "Recently Added".
- **States:** shared `LoadingState` (spinner after 250 ms, as today), `EmptyState(icon, text, action?)` and `ErrorState(message, retry)`.

### 3.9 Testing

- **Pure JVM tests:**
  - `ConnectReducer`, a table-driven suite with each one-player.md acceptance case as a test;
  - `derive()` for `PlayerUiState`, including "never both" and "artist always shown";
  - `ArtworkUrls` and the cache key;
  - feed sequencing and stale-drop, using a fake clock;
  - the queue model (shuffle, unshuffle, radio refill), as a pure `QueueModel` behind `QueueController`.
- **Fakes:** `FakeConnectApi` (a scriptable device list and socket), `FakeJellyfinApi`, `FakeLocalPlayback`. Wire the real `ConnectManager` and `NowPlayingRepository` to the fakes and assert the flows with `kotlinx-coroutines-test`.
- **Instrumented tests (emulator):**
  - service start, a session-player swap when the mode changes, and the notification metadata (title and artist; the device in the subtitle only);
  - volume keys while following;
  - a Compose UI test of the mini player across 50 fake device pushes: the subtitle stays the artist and the strip stays visible.
- **Manual, live** on `http://your-server:8097`: the four one-player.md acceptance checks.
- **Screenshot check:** `adb exec-out screencap` of Library, Home, Album, Now Playing and the Devices sheet before and after the design-system phase.

---

## 4. Phased migration

Every phase must build (`./gradlew assembleDebug testDebugUnitTest`), be installed on the emulator and checked there, and be reinstalled and committed to main before the next starts. Estimates are focused working days.

| # | Phase | Touches | Acceptance | Est. |
|---|---|---|---|---|
| 0 | **Baseline and diagnosis.** Log follow transitions with reasons and feed `seq`/source; capture screenshots of the main screens; record logcat while the desktop plays. | `PlayerConnection.kt` (logging only), `DeviceFeed.kt` | A log that names which trigger causes the "Desktop" flip | 0.5 |
| 1 | **Fix the two reported bugs inside today's structure.** Mini player: artist always, device in an accent "Playing on X" strip (`Player.kt:286-297`). Remove the time-based pin flip (hold the pick until `active` matches, the transfer fails, or 10 s, then show an error). Drop stale poll results (`seq`). Treat 1008 as auth failure. Art: hydrate the remote track before showing art, placeholder until then; add `tag` to `coverFor` URLs; key `ArtworkColor` on the same reference. Server PR: `devices.py:track()` sends the track's own image id and `image_tag`. | `ui/Player.kt`, `player/PlayerConnection.kt`, `data/Party.kt`, `player/DeviceFeed.kt`, `data/Jellyfin.kt`; medu-server `devices.py` + test | 10 minutes following the desktop with no subtitle flips (logcat shows 0 unfollows); the "NA" singles show their own covers in the mini player, Now Playing, the queue and the notification; unit tests for the stale-drop and the new follow rule | 1.5 |
| 2 | **Design system and Library.** `ui/design/` tokens, `ListRow`, `SectionHeader`, `TopBar` gutter, wired-up typography; migrate Library, Settings, sheets, Devices and track rows. | `ui/Common.kt`, `ui/Screens.kt`, `ui/Settings.kt`, `ui/Sheets.kt`, `ui/Devices.kt`, `ui/DownloadsScreen.kt`, `ui/Theme.kt`, new `ui/design/*` | Every screen's content edge at 16 dp (check screenshots against a 16 dp grid overlay); no `fontSize =` outside `ui/design/`; Library in two labelled groups with equal row heights | 2 |
| 3 | **Seams: container, Session, API split.** Add `AppContainer`; make `Session` immutable; split `Jellyfin.kt` into `JellyfinApi`/`MeduApi`/`ConnectApi`/mappers behind interfaces; remove `MeduApp.instance` from `data/`. Keep the `MusicBackend` facade delegating to the new APIs so the screens don't change yet. | `MeduApp.kt`, `data/Jellyfin.kt`, `data/Backend.kt`, `data/Net.kt` (401 hook), new `app/`, `api/` | Existing tests green; new MockWebServer tests per API; a library switch doesn't rebuild the backend; an expired token shows one banner | 2 |
| 4 | **ConnectManager and DeviceRepository.** Pure reducer plus effects; serial command channel; pending operations; replace `followTarget`/`Pin` and the follow half of `PlayerConnection` (`:467-749`). `PlayerConnection` delegates to it (stable interface). | new `connect/*`, `data/DeviceRepository.kt` (from `DeviceFeed.kt`), `PlayerConnection.kt`, `data/Party.kt` | The reducer suite covers every one-player.md bullet; live checks 1–4 of one-player.md pass; play/pause with three fast taps ends in the right state with no icon bounce | 3 |
| 5 | **Single writer for local playback.** `QueueController` in the service (queue, shuffle order, radio refill, sleep); `RemoteControlLink` routes into it; `Reporter` reads it; `QueueStore` debounced on IO; items carry `mediaId` only, with `TrackRepository` for metadata. | `player/PlaybackService.kt`, `player/Remote.kt`, local half of `PlayerConnection.kt`, `data/Store.kt` | Shuffle from the desktop and from the phone agree with the queue panel; the radio refills with the screen off; the phone never reports a remote device's shuffle as its own; StrictMode shows no disk writes on Main | 3 |
| 6 | **PlayerUiState and NowPlayingRepository; retire PlayerConnection.** Pure `derive()`; the UI reads only `PlayerUiState`; `RemoteSessionPlayer` reads the same state; the session swap is driven by a flow. Delete `PlayerConnection`. | new `nowplaying/*`, `ui/Player.kt`, `ui/MainActivity.kt`, `ui/Sheets.kt`, `player/RemoteDevicePlayer.kt`, `PlaybackService.kt` | Compose test: 50 scripted pushes with no subtitle or art changes for an unchanged track; notification, lock screen and app always agree; position doesn't jump on a follow/unfollow | 3 |
| 7 | **Screens and state; Echo; cleanup.** Per-screen state holders backed by `LibraryRepository` with Loading/Empty/Error/Content; overlays and the back stack saved with `rememberSaveable`; `EchoManager` replaces `EchoHub` (re-check against the echo.md wire section); token in encrypted prefs; remove the dead code in §1.10 and `deriveActive`. | `ui/Screens.kt`, `ui/MainActivity.kt`, `ui/Common.kt` (`load`/`Memo` go), `player/Echo.kt`, `ui/EchoBanner.kt`, `data/Store.kt` | Process-death test (`adb shell am kill`) restores tab, stack and Now Playing; Echo listen, leave and ask all work live; `EchoTest` green; no `object` singletons holding state | 3 |
| 8 | **Instrumented suite and hardening.** Emulator tests (§3.9); xrun and network-loss stress (toggle airplane mode while following and while playing locally). | `app/src/androidTest/*`, `build.gradle.kts` | CI-runnable `connectedDebugAndroidTest` green; after airplane mode on then off, the following resumes within 5 s with no auto-play | 1.5 |

**Total: about 19.5 days.**

**Ordering:** phases 1–2 fix what the user sees first, with no structural risk. From phase 3 on, each phase keeps the `PlayerUi`/`PlayerConnection` facade working until phase 6 replaces it, so every phase can ship on its own.
