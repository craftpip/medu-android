# MĒDU Party on Android: play on any device, control from any device

**Status (2026-11-19): one player per account.** Android now follows the account's active device automatically instead of the user picking a target. The model is the shared spec `medu-server/plans/one-player.md`, and the phases below are the groundwork it builds on.

- **Following (`PlayerConnection`):**
  - **Active device:** the server's `active_device_id`. When the server doesn't send it (older server), the app works it out with the same rule (`deriveActive` in `data/Party.kt`): the playing device that started most recently, else the most recent one paused within 30 minutes.
  - **Who follows whom:** `followTarget` decides. The phone follows the active device when it's another online, controllable device. It doesn't auto-follow while it plays itself. It drops back to local, without auto-playing, when that device goes offline or stops. On plain Jellyfin it only follows a device the user picks.
  - **`target`** is the followed device. Everything that used to act on a picked target (play actions, transport, seek, volume, shuffle and repeat, the queue) now acts on it.
- **Updates (`player/DeviceFeed.kt`):** `WS /backend/v1/devices/socket`, signed in with the `Authorization` header.
  - **Polling:** `GET /devices` every 3 s until the socket delivers its first `devices` message, and again whenever the socket is down.
  - **Reconnect:** backoff of 1, 2, 5, 15 and 30 s. A 401, 403 or 4401 waits the full 30 s.
  - **On plain Jellyfin:** it only polls, and only while following or while the device sheet is open.
- **Picker (`ui/Devices.kt`):** sections "Current device" and "Select another device".
  - **This phone:** "This phone · Play here" runs `transfer {to: me, from: active}`.
  - **Another device:** `transfer {to: it}`.
  - **Offline with `resume`:** "Continue here".
  - **Pin:** a pick briefly overrides the server's active device (`Pin`, 8 s) while the move happens.
- **Now Playing:** an accent "Playing on X" bar and a live volume slider. Shuffle and repeat use the active device's state and send the `shuffle` and `repeat` actions. The queue panel shows the active device's queue from `GET /devices/{id}/queue`; tapping an entry plays from there.
- **Mini player:** the title, the artist, and a separate accent line "Playing on X".
- **System controls:**
  - **Volume keys in the foreground:** while following, they step the device's volume by 5 (`MainActivity.dispatchKeyEvent`).
  - **Volume keys in the background, notification, lock screen:** handled by `RemoteDevicePlayer`, with remote volume 0–100.
  - **Swap:** the media session switches between `RemoteDevicePlayer` and the ExoPlayer synchronously, at the moment following starts or stops.
- **This phone's volume:** reported right away on change, through the `VOLUME_CHANGED_ACTION` broadcast plus the `Settings.System` observer, including while paused. When nothing is loaded the phone can't send a report, so the server's remembered value stands.
- **Covers:** the device list's `image_id` is the album's image even when the track has its own cover. The app looks the track up once and uses its own cover, as the local player does.

Earlier status:
- **Server side:** done in `medu-server` (see "Server API").
- **Android:** done (phases 1–3), tested against the live server with a scripted stand-in desktop:
  - **Receiver:** `player/Remote.kt` (`RemoteLink`), started by `PlaybackService`.
  - **Controller:** `PlayerConnection` (`target`, `RemoteState`), `ui/Devices.kt` and `data/Party.kt`.
  - **System controls:** `player/RemoteDevicePlayer.kt`.
  - **Socket sign-in:** the socket signs in with the `Authorization` header, as the desktop does. `?api_key=` gets a 403 through the gateway.
  - **Capabilities:** posted after the socket opens.
- **Desktop:** has the matching plan in `medu/docs/PARTY-PLAN.md`. Both apps follow the same protocol, so the phone can control the desktop and the desktop can control the phone.

Goal: a Spotify Connect-style experience. The phone shows "Playing on Living-room PC" and acts as a remote for it (play/pause, skip, seek, volume, start music, move the queue). The desktop, the dashboard or another phone can control the phone's playback.

## How it works

The feature is built on Jellyfin's own session remote control; MĒDU Server passes it through, and adds remembered offline devices, one-call transfer, and "one device at a time".

```
 phone ──REST──▶ MĒDU Server ──▶ Jellyfin ──/socket──▶ desktop / other phone
 (controller)    /backend/v1/devices*      (pushes Play, Playstate, GeneralCommand)
```

To be controllable, a device must post its capabilities and keep Jellyfin's `/socket` WebSocket open. OkHttp already supports WebSockets, so this needs **no new dependency**.

## Server API (done)

All of these use the account token. The phone is identified by the `DeviceId` in `JellyfinAuth.header`, which is already stable per install.

- **`GET /backend/v1/devices`** lists your devices.
  - **Ordering:** this device first, then playing, then online, then offline.
  - **`now_playing`:** `{track, paused, position_seconds, queue_length}`. The position is extrapolated between reports.
  - **`resume`:** what an idle or offline device last played.
  - **Other fields:** `device_id`, `name`, `client`, `online`, `controllable`, `current`, `volume` (0–100), `muted`, `last_seen` (epoch seconds).
  - **Track fields:** `id`, `name`, `artists`, `album`, `album_id`, `image_id`, `duration_seconds`.
- **`POST /backend/v1/devices/transfer`** with `{"to", "from"?}` moves the queue (up to 200 tracks around the current one) and the position to the target, then stops the source.
  - **Without `from`:** moves whatever is playing; failing that, what played last, even from an offline device.
  - **Errors:** `404` means the target is offline, and `409` means it can't be controlled or nothing is playing.
- **`POST /backend/v1/devices/command`** with `{"device_id", "action", …}`. `action` is one of:
  - `play_pause`, `pause`, `resume`, `next`, `previous`, `stop`;
  - `seek` with `position_seconds`;
  - `volume` with `volume` from 0 to 100;
  - `mute`, `unmute`, `toggle_mute`;
  - `play`, `play_next`, `play_last` with `item_ids` (at most 200) and `start_index`.
- **One device at a time:** when the phone reports a start or resume, the server pauses your other playing devices, and the other way round. It's controlled by the server setting `EXCLUSIVE_PLAYBACK`, on by default.
- **Report limit:** report bodies over 64 KB are forwarded, but the server won't record their state.

## Phase 1: be a device (receiver), about 1 day

The receiver lives in **`PlaybackService`**, not the activity, so the phone stays controllable while the screen is off and music plays.

1. **New file `player/Remote.kt`:** a `RemoteLink` class owned by `PlaybackService`.
   - **On create and after every reconnect:** `POST Sessions/Capabilities/Full` with:
     ```json
     {"PlayableMediaTypes":["Audio"], "SupportsMediaControl":true,
      "SupportedCommands":["SetVolume","Mute","Unmute","ToggleMute","VolumeUp","VolumeDown",
                           "SetRepeatMode","SetShuffleQueue","DisplayMessage"]}
     ```
   - **Socket:** `OkHttpClient.newWebSocket(wss?://{server}/socket?api_key={token}&deviceId={deviceId})`.
   - **Keep-alive:** when the server sends `ForceKeepAlive` (data: seconds), send `{"MessageType":"KeepAlive"}` at half that interval, from a coroutine on the service scope.
   - **Reconnect:** back off 1, 2, 5, 15, then 30 s. Reconnect immediately when `ConnectivityManager` reports the network is back.
   - **Close** the socket on sign-out, in offline mode, and in `onDestroy`.
2. **Dispatch commands to the `ExoPlayer`** on the main looper (`Handler(Looper.getMainLooper())`, or the service's main-thread scope). Parse messages into a `sealed class RemoteCommand` in a pure function, so it can be unit tested.
   - **`Play`** carries `{ItemIds, StartIndex, StartPositionTicks, PlayCommand}`:
     - `PlayNow` fetches the tracks in one `Users/{uid}/Items?Ids=…` call, builds media items the same way `PlayerConnection.play` does (so downloaded files still play locally), then calls `setMediaItems(items, StartIndex, ticks / 10_000)`, `prepare()` and `play()`;
     - `PlayNext` and `PlayLast` add the items after the current one or at the end.
   - **`Playstate`:** `PlayPause`, `Pause`, `Unpause`, `NextTrack`, `PreviousTrack`, `Seek` (`SeekPositionTicks / 10_000` ms), `Stop`.
   - **`GeneralCommand`:**
     - `SetVolume` sets the **system media volume** (`AudioManager.STREAM_MUSIC`, scaled from 0–100) rather than `player.volume`, as Spotify Connect does, so the phone's volume buttons and the remote agree;
     - `Mute`, `Unmute`, `ToggleMute` use `ADJUST_MUTE` and `ADJUST_UNMUTE`;
     - `SetRepeatMode` sets `REPEAT_MODE_*` and `SetShuffleQueue` sets `shuffleModeEnabled`;
     - `DisplayMessage` shows a toast.
3. **Richer reports.** `MusicBackend.reportProgress` gains a `PlayState` argument, filled in by `PlaybackService.Reporter`:
   - **New fields:** `VolumeLevel` (system media volume, 0–100), `IsMuted`, `RepeatMode` (`RepeatNone`, `RepeatAll` or `RepeatOne`), `ShuffleMode` (`Sorted` or `Shuffle`), and `NowPlayingQueue: [{Id, PlaylistItemId}]` with the current `PlaylistItemId`. A stable `"q{index}"` per media item is enough.
   - **When to report:** right away on `onIsPlayingChanged`, seeks (`onPositionDiscontinuity`), `onMediaItemTransition`, `onTimelineChanged` (queue edits), repeat and shuffle changes, and volume changes. Listen for volume with a `ContentObserver` on `Settings.System`, or the `VOLUME_CHANGED_ACTION` broadcast. Debounce to at most one report every 300 ms.
   - **Size cap:** at most 500 queue entries around the current track, to stay under 64 KB.
4. **Lifetime:** this matches Spotify, where a phone with the app closed isn't listed.
   - **While playing:** the service is in the foreground, so the socket stays up.
   - **Paused for a long time or swiped away:** Media3 lets the service stop, the socket closes, and the phone shows as offline with a `resume` entry in the list.
   - **App opened again:** the service starts and reconnects.
   - **Phase 1 doesn't** keep a background socket alive while idle: that would cost battery and fight Doze.
5. **Settings (`ui/Settings.kt`):**
   - **"Device name":** default `MANUFACTURER MODEL`, saved in `Store`. `JellyfinAuth.header` reads it instead of `deviceName()`.
   - **"Let my other devices control this phone":** default on. When off, send `SupportsMediaControl: false` and keep the socket closed.

**Test:**
- Play on the phone and open the dashboard's "Your devices" panel. Pause, skip and "Move music here" should all work from there.
- Also try Jellyfin Web's cast icon.

## Phase 2: control other devices (controller), about 1.5 days

### Where it shows up in the UI

- **Now Playing screen (`ui/Player.kt` `Controls`):** add a devices button (`Icons.Rounded.Cast`, or `Devices`) to the bottom row next to the Queue toggle.
  - It's tinted accent while playback is on another device.
  - Tapping it opens a **Devices bottom sheet** (`ui/Sheets.kt`) built from `GET /backend/v1/devices`:
    ```
    Current device
      ▶ Living-room PC          ▂▄▆
        Tum Hi Ho · Arijit Singh
    Select a device
      📱 This phone (Pixel 8)
      🖥  Work laptop · paused
      💤 Laptop · offline · last: Kesariya   [Continue here]
    ```
  - **Icons** come from `client`: "MEDU" gets a desktop, "MEDU Android" a phone, "Jellyfin Web" a globe.
- **Mini player (`MiniPlayer`):** while the target is another device, a second line in accent, "🔊 Living-room PC", under the title, as Spotify does. Tapping it opens the sheet.
- **Now Playing while the target is another device:**
  - It shows that device's track, artwork (`image_id`), position and volume.
  - Transport buttons call `command`; the seek bar sends `seek` from `onDone`, not while dragging.
  - The device's volume replaces the quality badge as a slider, because the hardware volume keys change the local phone. The keys can control the target too; see phase 3.
  - Between polls, the position moves forward locally.
- **Every play action** (album, playlist, track, radio, Similar) goes through `LocalActions.player`. When the target is another device, `PlayerConnection.play/playNext/addToQueue` send `command play/play_next/play_last` with the track IDs instead of building media items.
- **Queue view:** read-only from the target, plus "jump to" (`play` with a new `start_index`).
- **Track menu (`Sheets.kt`):** a "Play on…" item opens the device sheet for that track only.

### State and refresh

- **The target:** `PlayerConnection` holds `target: StateFlow<Target?>`, where `null` means this phone, and `PlayerUi` gains `remote: RemoteState?`. Screens keep reading `PlayerUi`, so most of the UI only needs the device line.
- **Polling:** fetch `GET /backend/v1/devices` every 2 s while the sheet or Now Playing is visible and the target is another device, every 10 s when it's only the mini player, and not at all when the app is in the background. Commands update the UI optimistically; the next poll corrects it.
- **Target disappears:** drop back to local with the toast "Living-room PC disconnected", and don't start local playback.

## Phase 3: transfer, resume and system controls, about 1 day

- **Picking a device while music plays:** call `POST /backend/v1/devices/transfer {"to": id}` and set the target to it. The server stops the phone's own playback, through the socket.
- **Picking "This phone":** call `transfer {"to": ownDeviceId}`. This needs phase 1, because the phone must be connected for the server to send it the queue.
- **Home:** if this phone has a `resume` entry and nothing plays anywhere, show "Continue where you left off".
- **Lock screen, notification, Bluetooth and volume keys controlling the target** (Spotify's behaviour):
  - Implement a Media3 `SimpleBasePlayer` called `RemoteDevicePlayer`. It reports the target's state and sends commands for play/pause, seek, next, previous and set volume.
  - While the target is another device, call `session.player = remotePlayer`; switch back to the `ExoPlayer` when the target is local.
  - Its `DeviceInfo` is `PLAYBACK_TYPE_REMOTE` with a volume range of 0–100, so Android's volume keys and the system volume panel drive the target's volume.
  - This is the largest single piece of the work, so do it last.

## Plain Jellyfin fallback

Without MĒDU Server (when `meduProbe()` is false), the same features work directly against Jellyfin:
- **List:** `GET Sessions?activeWithinSeconds=960`, filtered to our user.
- **Playstate commands:** `POST Sessions/{sessionId}/Playing/{Command}`.
- **Play:** `POST Sessions/{sessionId}/Playing?playCommand=PlayNow&itemIds=…&startIndex=…&startPositionTicks=…`.
- **General commands:** `POST Sessions/{sessionId}/Command` with `{Name, Arguments}`.

Transfer is then done in the app (play on the target, stop the source). There's no offline resume and no "one device at a time".

Put this behind a `MeduFeatures`-style interface (`Party` in `data/MeduServer.kt`, with `devices()`, `transfer()` and `command()`) so the UI doesn't care which server it talks to.

## Edge cases

- **Two controllers at once:** the last command wins, and both catch up on the next poll.
- **Downloaded tracks:** a `Play` command for a downloaded track plays the local file. This comes free from `LocalOrStreamed`.
- **Offline mode:** no socket, so the phone isn't listed as online.
- **Audio focus:** remote `Play` commands go through the normal `ExoPlayer` audio-focus handling. If a call is in progress, the command is accepted and playback waits for focus.
- **Security:** nothing new is exposed. Everything uses the account's own token, and Jellyfin limits control to the user's own sessions.

## Tests

- **Unit tests (JVM):**
  - parsing socket messages into `RemoteCommand`, including unknown messages, which are ignored;
  - building the report body, including the queue cap;
  - mapping volume between 0–100 and stream steps;
  - position extrapolation.
- **`MockWebServer`:**
  - `devices`, `transfer` and `command` request shapes;
  - capabilities posted on connect;
  - reconnect after the socket closes.
- **Manual:**
  - the dashboard controls the phone;
  - the phone controls the desktop;
  - transfer phone → desktop → phone keeps the position within 2 s;
  - start music on the desktop while the phone plays, and the phone pauses;
  - with the screen off, the desktop can still pause the phone.
