# MĒDU for Android

Jellyfin music player for Android, the phone companion of the
[MĒDU desktop app](https://github.com/craftpip/medu). Package `pe.boniface.medu`. Kotlin + Jetpack Compose, Media3 (ExoPlayer) for playback.

## Features

- Sign in to a Jellyfin server (address, username, password)
- Home: Suggestions, Recently Played Playlists, Recently Updated / Added Playlists, New Releases,
  Recently Added, Try This Out, New Artists; order and visibility set in Settings → Home
- Library: Playlists, Albums, Artists, Tracks (whole library, paged), Favorites, History
- Album, playlist and artist pages; Similar Tracks and Play Station (Jellyfin Instant Mix)
- Playlists open newest-first (Desc); the Asc / Desc button switches each playlist, and is remembered
- Search across tracks, albums, artists and playlists, with recent searches
- Track menu: album, artist, Favorite, Add to Playlist (searchable) / New Playlist, Similar Tracks,
  Play Next, Add to Queue, Play Now, Play Station, Remove from Playlist / Queue, Delete from Jellyfin
  (asks first)
- Player: mini player, full-screen player, seek, shuffle (reorders the visible queue), repeat
  off → one → all, sleep timer, queue with History / Now Playing / Next Up, swipe to remove
- Background playback with notification, lock screen and headset controls
- Queue and position restored after the app is closed
- Slow networks: 3-minute read-ahead buffer, 1 GB on-disk audio cache, streaming quality setting
- Music library picker, gain normalisation, Auto / Light / Dark theme and the desktop's ten accents
- Playback reported to Jellyfin (play counts, Recently Played)
- Offline downloads (original files) with a Force Offline mode

Not yet: Android Auto, Quick Connect, multiple accounts.

## Download

Get the APK from [Releases](https://github.com/craftpip/medu-android/releases/latest) (Android 8.0
or later). Also part of MĒDU: the [desktop app](https://github.com/craftpip/medu) for Linux, Windows
and macOS, and [MĒDU Server](https://github.com/craftpip/medu-server) (optional).

## Build

Toolchain lives in `$HOME`: JDK 17 at `~/.local/jdk/jdk-17.0.21+9`, Gradle 8.10.2 at
`~/.local/gradle`, Android SDK at `~/Android/sdk`.

```sh
export JAVA_HOME=~/.local/jdk/jdk-17.0.21+9
~/.local/gradle/gradle-8.10.2/bin/gradle assembleRelease
# → app/build/outputs/apk/release/app-release.apk (also copied to dist/MEDU.apk)
```

Releases are built and signed by GitHub Actions from a version tag; see [RELEASING.md](RELEASING.md).

## Code layout

- `data/Backend.kt`: `MusicBackend`, everything the app needs from a server. The UI and the player
  only use this interface.
- `data/Jellyfin.kt`: the Jellyfin implementation (sign-in, browsing, playlists, favourites, streaming, reporting).
- `data/Models.kt`: server-independent `Track`, `Media`, `Account` (with `ServerKind`).
- `player/`: `PlaybackService` (ExoPlayer + MediaSession) and `PlayerConnection` (UI-side controller).
- `ui/`: Compose screens.

### Planned MĒDU server

The plan is a MĒDU server installed on a PC that signs in to Jellyfin once and
manages its own user accounts; the desktop and Android apps then connect to it. On this side that
means adding a `MeduBackend : MusicBackend` and a server-type choice on the sign-in screen;
`Account.kind` (`ServerKind.Medu`) is already stored for it.

## Licence

MĒDU is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License, version 3 or (at your option) any later version. See `LICENSE`.
