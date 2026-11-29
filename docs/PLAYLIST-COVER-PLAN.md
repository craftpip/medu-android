# Playlist covers: build our own 2×2 mosaic

Status: planned. Desktop fixed this on 2026-11-19 (`~/space/medu`, see
`src/artwork.rs` `mosaic()` and `App::need_mosaic` in `src/app.rs`). This plan
ports the same fix to Android. It is independent of `RADIO-MENU-PLAN.md`.

All paths are under `app/src/main/java/pe/boniface/medu/`.

## The problem

Jellyfin generates a playlist's Primary image itself, as a 2×2 collage of its
tracks' covers. It **squeezes every non-square cover into its tile**: a square
album cover becomes a narrow portrait strip with coloured bars on the sides.
Android shows that image as-is (`Media.imageUrl` → `Cover()` with `SquareCrop`,
`ui/Common.kt:173-193`). `SquareCrop` only centre-crops the whole 600×600
collage, which is already square, so the squeezed tiles stay squeezed.

You can't repair this after the fact, because the squeeze has already thrown
away the aspect ratio. Desktop tried stripping the bars, and it made the squeeze
more obvious. **The fix is to stop using Jellyfin's collage for playlists and
compose our own from the playlist's track covers.**

## Behaviour (same as desktop)

- Take the playlist's first tracks (`GET Playlists/{id}/Items?userId=…&Limit=60`,
  in server order) and their cover ids, using the same rule as `track()`
  (`data/Jellyfin.kt:175`): the track's own Primary image, else its album's.
  De-duplicate, and keep the first **4 different** covers.
- With 4 covers, draw a 2×2 grid. Each tile is that cover **centre-cropped to
  a square** (`centerSquare`, `player/SquareArt.kt:12`), then scaled to half the
  output size. Never stretch.
- With 1–3 covers, use the first cover, centre-cropped, full size.
- With 0 covers or on failure, fall back to Jellyfin's Primary image, as today.
  If there's none, show the placeholder icon.
- Playlists without a server Primary image should get a mosaic too. Today
  `media()` (`Jellyfin.kt:198`) sets `imageUrl = null` for them.
- **Cache it per playlist version** so an edited playlist gets a new cover. Key
  the cache on `playlistId + etag`; `Media.etag` is already fetched for
  playlists (`Jellyfin.kt:259`).
- Output size: 500 px, which matches `image(..., size = 500)`, so 250 px tiles.

## Implementation: a Coil fetcher behind a custom URI

Keep `Media.imageUrl: String?` and every `Cover(url)` call site unchanged by
giving playlists a special URI that Coil knows how to build:

1. **URI.** In `media()` (`Jellyfin.kt:183-208`), when `kind ==
   MediaKind.Playlist`, set `imageUrl = "medu-mosaic://playlist/${i.id}?etag=${i.etag
   ?: ""}&fallback=${urlEncode(image(i.id, i.imageTags["Primary"]) ?: "")}"`.
   Keep the fallback inside the URI so the fetcher can use it.
2. **Fetcher.** Add `ui/PlaylistMosaic.kt` with a
   `class MosaicFetcher(...) : coil.fetch.Fetcher` and its `Factory` for
   `Uri` data with scheme `medu-mosaic`. In `fetch()`:
   - Get the backend from `MeduApp.instance.backend.value`. Check the actual
     StateFlow name in `MeduApp.kt`. If it's null (signed out), use the fallback.
   - Call the new `MusicBackend.playlistCoverUrls(playlistId): List<String>`,
     implemented in `JellyfinBackend` with the query above. Add it to
     `data/Backend.kt` and to any fake/test implementation of the interface.
   - Load each cover with the app's Coil `ImageLoader`
     (`MeduApp.instance.imageLoader`, or `options.context.imageLoader`) as
     `ImageRequest(data = url).size(250).allowHardware(false)`, so the
     individual covers reuse Coil's disk cache. Take the result as a `Bitmap`.
   - Compose with `fun mosaic(covers: List<Bitmap>, size: Int): Bitmap?`. Put it
     next to `centerSquare` in `player/SquareArt.kt` so it stays pure and
     unit-testable: `Bitmap.createBitmap(size, size, ARGB_8888)`, a `Canvas`, and
     `drawBitmap(centerSquare(c), null, Rect(tile), paint)` with
     `isFilterBitmap = true`.
   - Return `DrawableResult(BitmapDrawable(res, bitmap), isSampled = false,
     dataSource = DataSource.NETWORK)`. If no covers, return the result of
     loading `fallback` (or throw so `Cover`'s `error` slot shows the placeholder).
3. **Register it** in `MeduApp.newImageLoader()` (`MeduApp.kt:141-146`):
   `.components { add(MosaicFetcher.Factory()) }`.
4. **Caching.** Coil only caches network results on disk by itself. For a
   custom fetcher, either:
   - write the composed JPEG yourself to
     `cacheDir/mosaics/<playlistId>-<etag>.jpg` and read it first, or
   - return a `SourceResult` from that file so Coil's disk cache stores it.

   The simplest option is the file. Set the request's `memoryCacheKey` to the
   URI string, which already includes the etag. Delete older files for the same
   playlist id after writing a new one.
5. **`SquareCrop`** still runs on the mosaic. It's a no-op on a square bitmap,
   so it's harmless.
6. **Other uses of `Media.imageUrl` for playlists:**
   - Sheet headers (`ui/Sheets.kt:333`) and the collection header
     (`ui/Screens.kt:408`) go through `Cover()`, so they work automatically.
   - Check `artworkColor()` (`ui/ArtworkColor.kt:27`), which also uses Coil. It
     should work through the same loader; verify it.
   - **Media3 artwork** (`player/PlayerConnection.kt:361` `setArtworkUri`) takes
     *track* image URLs, never playlist ones, so the custom scheme never reaches
     the notification. Grep to make sure nothing passes a playlist `imageUrl`
     into a `MediaItem` or the downloads code (`data/Downloads.kt`). If
     something does, pass the fallback URL there.
7. **Concurrency.** The Playlists grid can request about 90 mosaics at once. Each
   one makes 1 listing call plus up to 4 image loads. Gate the listing calls with
   a `Semaphore(6)` in the fetcher's companion object, and rely on the cache
   after the first run.

## Tests (`app/src/test/java/pe/boniface/medu/data/SquareArtTest.kt` or a new file)

`Bitmap` needs Robolectric, or isolate the geometry. If the project has no
Robolectric, extract the layout as pure functions and test those:
- `mosaicTiles(size, count): List<Rect-like>` returns 4 equal tiles for count ≥ 4,
  and 1 full tile for 1–3.
- For each source (w, h), the source rect is `centerSquareRect(w, h)`. Desktop's
  test: a 3:1 image in red | green | blue bands must give an all-green tile.
  Express it as "the source rect for 300×100 is x=100, y=0, side=100".
- Cover-id selection, given a list of tracks: it de-duplicates, keeps order,
  stops at 4, skips null image URLs, and falls back to the album image. Test it
  against a canned `Playlists/{id}/Items` JSON with `MockWebServer`, as
  `MeduServerTest` does.
- Run with `./gradlew :app:testDebugUnitTest`; build with `./gradlew :app:assembleDebug`.

## Manual check

1. On the Playlists tab, playlists whose tracks have non-square covers (on this
   server, e.g. "#16 Popular", "#02 PostTrip ll", "#05 …" with FUN. / Foster the
   People / Daft Punk) show 4 square covers with no side bars and nothing
   squeezed.
2. A playlist whose tracks all share one album shows that single cover full size.
3. Add a track to a playlist (which changes its etag), then pull to refresh: the
   cover updates.
4. Album covers and track rows are unchanged.
5. Airplane mode after a first load: mosaics still show from the cache.
