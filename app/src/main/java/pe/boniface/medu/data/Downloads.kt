package pe.boniface.medu.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import pe.boniface.medu.player.centerSquare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A track kept on the phone: its original file, and its cover when there is one. */
@Serializable
data class DownloadEntry(val track: Track, val file: String, val bytes: Long, val cover: String? = null)

/** A queued or running download. */
data class DownloadJob(val track: Track, val done: Long = 0, val total: Long = 0, val running: Boolean = false) {
    val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

enum class DownloadState { None, Queued, Done }

/**
 * Offline downloads, as on the desktop app: the untouched original files plus a small index,
 * two at a time. The queue survives a restart; [onMessage] reports failures.
 */
class Downloads(context: Context, private val backend: () -> MusicBackend?) {
    val dir: File = File(context.filesDir, "downloads").apply { mkdirs() }
    private val covers = File(dir, "covers").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val running = HashMap<String, Job>()

    private val _entries = MutableStateFlow(loadIndex())
    /** Track id -> downloaded file. */
    val entries: StateFlow<Map<String, DownloadEntry>> = _entries

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs

    /** Failures and other news for the UI (called from a background thread). */
    var onMessage: (String) -> Unit = {}
    /** Called when there is work, so the app can keep a foreground service running. */
    var onBusy: () -> Unit = {}

    // Large files on slow connections: no read timeout between chunks beyond a generous one.
    private val http = Net.client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    fun state(id: String): DownloadState = when {
        id in _entries.value -> DownloadState.Done
        _jobs.value.any { it.track.id == id } -> DownloadState.Queued
        else -> DownloadState.None
    }

    fun entry(id: String): DownloadEntry? = _entries.value[id]

    fun file(e: DownloadEntry): File = File(dir, e.file)

    /** [t] as stored offline: same details, but the cover saved on the phone. */
    fun local(t: Track, e: DownloadEntry): Track = e.cover?.let { t.copy(imageUrl = File(covers, it).toURI().toString()) } ?: t

    /** Downloaded tracks by artist, album, disc and number. */
    fun tracks(): List<Track> = sortDownloads(_entries.value.values.map { local(it.track, it) })

    fun totalBytes(): Long = _entries.value.values.sumOf { it.bytes }

    /** Queue the tracks that are not downloaded yet; returns how many were added. */
    fun download(tracks: List<Track>): Int {
        val added = synchronized(lock) {
            val known = _entries.value.keys + _jobs.value.map { it.track.id }
            val fresh = tracks.filter { it.id !in known }.distinctBy { it.id }
            if (fresh.isNotEmpty()) {
                _jobs.value = _jobs.value + fresh.map { DownloadJob(it) }
                saveJobs()
            }
            fresh.size
        }
        if (added > 0) {
            onBusy()
            pump()
        }
        return added
    }

    /** Stop a queued or running download. */
    fun cancel(id: String) {
        synchronized(lock) {
            running.remove(id)?.cancel()
            _jobs.value = _jobs.value.filter { it.track.id != id }
            saveJobs()
        }
        pump()
    }

    fun cancelAll() {
        val stopped = synchronized(lock) {
            val list = running.values.toList()
            running.clear()
            _jobs.value = emptyList()
            saveJobs()
            list
        }
        stopped.forEach { it.cancel() }
    }

    fun remove(ids: kotlin.collections.Collection<String>) {
        synchronized(lock) {
            val all = _entries.value
            val gone = ids.mapNotNull { all[it] }
            if (gone.isEmpty()) return
            val kept = all - ids.toSet()
            gone.forEach { File(dir, it.file).delete() }
            // Covers are shared by an album's tracks; drop one once nothing uses it.
            val used = kept.values.mapNotNull { it.cover }.toSet()
            gone.mapNotNull { it.cover }.filter { it !in used }.forEach { File(covers, it).delete() }
            _entries.value = kept
            saveIndex()
        }
    }

    /** Start resumed downloads after a restart. */
    fun resume() {
        if (_jobs.value.isEmpty()) {
            val saved = runCatching {
                Net.json.decodeFromString(ListSerializer(Track.serializer()), File(dir, "queue.json").readText())
            }.getOrNull().orEmpty()
            val known = _entries.value.keys
            synchronized(lock) { _jobs.value = saved.filter { it.id !in known }.map { DownloadJob(it) } }
        }
        if (_jobs.value.isNotEmpty()) {
            onBusy()
            pump()
        }
    }

    private fun pump() {
        synchronized(lock) {
            if (backend() == null) return
            while (running.size < PARALLEL) {
                val next = _jobs.value.firstOrNull { it.track.id !in running } ?: break
                val id = next.track.id
                val job = scope.launch(start = CoroutineStart.LAZY) { fetch(next.track) }
                running[id] = job
                job.invokeOnCompletion {
                    synchronized(lock) {
                        if (running[id] === job) running.remove(id)
                        _jobs.value = _jobs.value.filter { it.track.id != id }
                        saveJobs()
                    }
                    pump()
                }
                job.start()
            }
        }
    }

    private fun progress(id: String, change: (DownloadJob) -> DownloadJob) {
        synchronized(lock) { _jobs.value = _jobs.value.map { if (it.track.id == id) change(it) else it } }
    }

    private suspend fun fetch(track: Track) {
        val b = backend() ?: return
        val url = b.downloadUrl(track.id)
        val part = File(dir, "${track.id}.part")
        try {
            progress(track.id) { it.copy(running = true) }
            val req = Request.Builder().url(url).apply { b.authFor(url)?.let { header("Authorization", it) } }.build()
            val call = http.newCall(req)
            currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
            val (name, bytes) = call.execute().use { r ->
                if (!r.isSuccessful) throw ApiException(Net.errorText(r.code, r.body?.string().orEmpty()), r.code)
                val body = r.body ?: throw ApiException("The server sent no file")
                val total = body.contentLength().coerceAtLeast(0)
                progress(track.id) { it.copy(total = total) }
                var done = 0L
                var shown = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - shown >= 256 * 1024) {
                                shown = done
                                val d = done
                                progress(track.id) { it.copy(done = d) }
                            }
                        }
                    }
                }
                if (total > 0 && done < total) throw IOException("The connection dropped")
                "${track.id}.${extensionFor(r.header("Content-Type"), r.header("Content-Disposition"))}" to done
            }
            val target = File(dir, name)
            if (!part.renameTo(target)) throw IOException("Could not save the file")
            val cover = saveCover(b, track.imageUrl)
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                _entries.value = _entries.value + (track.id to DownloadEntry(track, name, bytes, cover))
                saveIndex()
            }
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            val why = when (e) {
                is ApiException -> e.message
                is IOException -> Net.friendly(e)
                else -> e.message
            }
            onMessage("Couldn't download ${track.title}: ${why ?: "unknown error"}")
        }
    }

    /** Covers are stored once per image URL and shared by the tracks that use it. */
    private fun saveCover(b: MusicBackend, url: String?): String? {
        if (url.isNullOrEmpty()) return null
        val name = sha1(url) + ".img"
        val file = File(covers, name)
        if (file.exists()) return name
        return runCatching {
            val req = Request.Builder().url(url).apply { b.authFor(url)?.let { header("Authorization", it) } }.build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                val bytes = r.body?.bytes() ?: return null
                val tmp = File(covers, "$name.part")
                // Stored as the centre square, as covers are shown everywhere.
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bitmap != null && bitmap.width != bitmap.height) {
                    tmp.outputStream().use { centerSquare(bitmap).compress(Bitmap.CompressFormat.JPEG, 92, it) }
                } else tmp.writeBytes(bytes)
                if (tmp.renameTo(file)) name else null
            }
        }.getOrNull()
    }

    private fun loadIndex(): Map<String, DownloadEntry> {
        val list = runCatching {
            Net.json.decodeFromString(ListSerializer(DownloadEntry.serializer()), File(dir, "index.json").readText())
        }.getOrNull().orEmpty()
        // Leftover partial files from an interrupted run.
        dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        return list.filter { File(dir, it.file).exists() }.associateBy { it.track.id }
    }

    private fun saveIndex() = writeAtomically("index.json", Net.json.encodeToString(ListSerializer(DownloadEntry.serializer()), _entries.value.values.toList()))

    private fun saveJobs() = writeAtomically("queue.json", Net.json.encodeToString(ListSerializer(Track.serializer()), _jobs.value.map { it.track }))

    private fun writeAtomically(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        runCatching {
            tmp.writeText(text)
            tmp.renameTo(File(dir, name))
        }
    }

    companion object {
        const val PARALLEL = 2
    }
}

/** By artist, album, disc and number, as in the desktop app's Downloaded page. */
fun sortDownloads(tracks: List<Track>): List<Track> = tracks.sortedWith(
    compareBy<Track>({ it.artist.lowercase() }, { it.album.lowercase() }, { it.disc ?: 0 }, { it.number ?: 0 }, { it.title })
)

/** A file extension for a downloaded original, from the response headers. */
fun extensionFor(contentType: String?, disposition: String?): String {
    val fromName = disposition?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        ?.substringAfterLast('.', "")?.lowercase()
        ?.takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
    if (fromName != null) return fromName
    return when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/aac" -> "m4a"
        "audio/ogg", "audio/vorbis" -> "ogg"
        "audio/opus" -> "opus"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        "audio/webm" -> "webm"
        else -> "audio"
    }
}

/** "12.3 MB" style sizes. */
fun humanSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(java.util.Locale.US, bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(java.util.Locale.US, bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(java.util.Locale.US, bytes / 1024.0)
    else -> "$bytes B"
}

private fun sha1(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
