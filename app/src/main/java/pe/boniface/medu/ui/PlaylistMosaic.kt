package pe.boniface.medu.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.player.mosaic
import java.io.File

/**
 * Playlist covers built from the playlist's own track covers, as on the desktop app
 * (`medu-mosaic://playlist/<id>?etag=…&fallback=…`, see [pe.boniface.medu.data.mosaicUri]).
 * Jellyfin's collage squeezes non-square covers into its tiles; here each cover is centre-cropped.
 * The result is kept on disk per playlist version, so it also shows offline.
 */
class MosaicFetcher(
    private val uri: Uri,
    private val options: Options,
    private val loader: ImageLoader,
    private val backend: () -> MusicBackend?,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val id = uri.lastPathSegment ?: error("no playlist")
        val etag = uri.getQueryParameter("etag").orEmpty()
        val fallback = uri.getQueryParameter("fallback")?.ifEmpty { null }
        val dir = File(options.context.cacheDir, "mosaics")
        val file = File(dir, "${safe(id)}-${safe(etag)}.jpg")
        if (file.isFile && file.length() > 0) return result(file, DataSource.DISK)

        val backend = backend()
        val urls = if (backend == null) emptyList() else runCatching { gate.withPermit { backend.playlistCoverUrls(id) } }.getOrDefault(emptyList())
        // Grid tiles are half size; a single cover fills the whole image.
        val tile = if (urls.size >= 4) SIZE / 2 else SIZE
        val covers = coroutineScope { urls.map { async { load(it, tile) } }.awaitAll() }.filterNotNull()
        // With 1–3 covers the first one is used whole, so it needs every cover to make a grid.
        val usable = if (covers.size >= 4 || covers.size == urls.size) covers else covers.take(1)
        val bitmap = mosaic(usable, SIZE) ?: return fallback(fallback)
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val tmp = File(dir, file.name + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            tmp.renameTo(file)
            // Older versions of this playlist's cover.
            dir.listFiles { f -> f.name.startsWith("${safe(id)}-") && f.name != file.name }?.forEach { it.delete() }
        }
        return result(file, DataSource.NETWORK)
    }

    private fun result(file: File, source: DataSource) =
        SourceResult(ImageSource(file.toOkioPath(), okio.FileSystem.SYSTEM), "image/jpeg", source)

    private suspend fun load(url: String, size: Int): Bitmap? {
        val request = ImageRequest.Builder(options.context).data(url).size(size).allowHardware(false).build()
        return (loader.execute(request) as? SuccessResult)?.drawable?.toBitmap()
    }

    /** Jellyfin's own Primary image, or an error so the placeholder icon shows. */
    private suspend fun fallback(url: String?): FetchResult {
        url ?: error("no covers")
        val r = loader.execute(ImageRequest.Builder(options.context).data(url).allowHardware(false).build())
        val d = (r as? SuccessResult)?.drawable ?: error("no cover")
        return coil.fetch.DrawableResult(d, isSampled = false, dataSource = DataSource.NETWORK)
    }

    /** [backend]: the signed-in server, read when a mosaic is built. */
    class Factory(private val backend: () -> MusicBackend?) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == SCHEME) MosaicFetcher(data, options, imageLoader, backend) else null
    }

    companion object {
        const val SCHEME = "medu-mosaic"
        private const val SIZE = 500
        /** The Playlists grid asks for dozens at once; only a few listings run together. */
        private val gate = Semaphore(6)
        private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")
    }
}
