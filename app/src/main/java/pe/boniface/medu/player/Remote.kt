package pe.boniface.medu.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.volumeStep
import java.util.concurrent.TimeUnit

/** A command from another device, as Jellyfin's `/socket` delivers it. */
sealed class RemoteCommand {
    /** The server wants a KeepAlive at least this often (seconds). */
    data class KeepAlive(val seconds: Int) : RemoteCommand()
    /** [mode] is PlayNow, PlayNext or PlayLast. */
    data class Play(val ids: List<String>, val startIndex: Int, val startMs: Long, val mode: String) : RemoteCommand()
    /** PlayPause, Pause, Unpause, NextTrack, PreviousTrack, Seek or Stop. */
    data class Playstate(val command: String, val seekMs: Long?) : RemoteCommand()
    data class SetVolume(val percent: Int) : RemoteCommand()
    /** Mute, Unmute, ToggleMute, VolumeUp or VolumeDown. */
    data class Volume(val name: String) : RemoteCommand()
    /** Player.REPEAT_MODE_* */
    data class SetRepeat(val mode: Int) : RemoteCommand()
    data class SetShuffle(val on: Boolean) : RemoteCommand()
    data class Message(val text: String) : RemoteCommand()
}

/** Parse one socket message; null for anything this phone doesn't act on. */
fun parseRemote(text: String): RemoteCommand? = runCatching {
    val m = Net.json.parseToJsonElement(text).jsonObject
    val data: JsonElement? = m["Data"]
    fun JsonElement?.obj(): JsonObject? = (this as? JsonObject)
    fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    when (m.str("MessageType")) {
        "ForceKeepAlive" -> RemoteCommand.KeepAlive((data as? JsonPrimitive)?.intOrNull ?: 60)
        "Play" -> {
            val d = data.obj() ?: return@runCatching null
            val ids = d["ItemIds"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            if (ids.isEmpty()) return@runCatching null
            RemoteCommand.Play(
                ids,
                (d["StartIndex"] as? JsonPrimitive)?.intOrNull ?: 0,
                ((d["StartPositionTicks"] as? JsonPrimitive)?.longOrNull ?: 0L) / 10_000,
                d.str("PlayCommand") ?: "PlayNow",
            )
        }
        "Playstate" -> {
            val d = data.obj() ?: return@runCatching null
            val cmd = d.str("Command") ?: return@runCatching null
            RemoteCommand.Playstate(cmd, (d["SeekPositionTicks"] as? JsonPrimitive)?.longOrNull?.let { it / 10_000 })
        }
        "GeneralCommand" -> {
            val d = data.obj() ?: return@runCatching null
            val args = d["Arguments"].obj() ?: JsonObject(emptyMap())
            when (val name = d.str("Name")) {
                "SetVolume" -> args.str("Volume")?.toIntOrNull()?.let { RemoteCommand.SetVolume(it.coerceIn(0, 100)) }
                "Mute", "Unmute", "ToggleMute", "VolumeUp", "VolumeDown" -> RemoteCommand.Volume(name)
                "SetRepeatMode" -> RemoteCommand.SetRepeat(
                    when (args.str("RepeatMode")) {
                        "RepeatOne" -> Player.REPEAT_MODE_ONE
                        "RepeatAll" -> Player.REPEAT_MODE_ALL
                        else -> Player.REPEAT_MODE_OFF
                    }
                )
                "SetShuffleQueue" -> RemoteCommand.SetShuffle(args.str("ShuffleMode") == "Shuffle")
                "DisplayMessage" -> listOfNotNull(args.str("Header"), args.str("Text")).filter { it.isNotBlank() }
                    .takeIf { it.isNotEmpty() }?.let { RemoteCommand.Message(it.joinToString(": ")) }
                else -> null
            }
        }
        else -> null
    }
}.getOrNull()

private const val TAG = "MEDU"

/** Seconds to wait before reconnect attempt [n] (0-based). */
fun reconnectDelay(n: Int): Long = longArrayOf(1, 2, 5, 15, 30)[n.coerceIn(0, 4)]

/**
 * Makes this phone a device other apps can control (MĒDU Party, phase 1): announces it to the
 * server and keeps Jellyfin's `/socket` open, carrying out the commands that arrive there.
 * Owned by [PlaybackService], so it lives as long as playback does. All methods run on the main thread.
 */
@UnstableApi
class RemoteLink(
    private val context: Context,
    private val app: AppContainer,
    private val player: ExoPlayer,
    private val main: CoroutineScope,
    private val onChange: () -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    // A 15 s ping notices a socket the network silently dropped (Wi-Fi handover, NAT timeout).
    private val client = Net.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(15, TimeUnit.SECONDS).build()

    private var backend: MusicBackend? = null
    private var enabled = false
    /**
     * Bumped by every Play, Pause and Stop: a Play still fetching its tracks when a later one of
     * those arrives gives way (it would otherwise start the music after the Stop that moved it on).
     */
    private var commands = 0
    /** The Play whose music is still being fetched ([commands] then), and whether it is to start paused. */
    private var loading = 0
    private var loadPaused = false

    /**
     * Play or pause ([paused] null: the other of the two) while the music sent here is still on
     * its way: it arrives as asked. What was here before it is never played instead.
     */
    private fun arriving(paused: Boolean?): Boolean {
        if (loading != 0 && loading == commands) {
            loadPaused = paused ?: !loadPaused
            if (loadPaused) player.pause()
            return true
        }
        if (!app.fm.tuningIn) return false
        val pause = paused ?: !app.fm.arrivingPaused
        app.fm.arrive(pause)
        if (pause) player.pause()
        return true
    }
    private var socket: WebSocket? = null
    private var connecting: Job? = null
    private var keepAlive: Job? = null
    private var attempt = 0
    /** Bumped on every (re)connect, so callbacks from an old socket are ignored. */
    private var generation = 0
    /** Open, with capabilities posted: the server can reach this phone. */
    private val live = MutableStateFlow(false)
    /** Last time anything arrived on the socket (elapsed ms): a quiet socket may be dead. */
    private var heardAt = 0L
    private var keepAliveMs = 30_000L
    private var network: Network? = null
    private var openingAt = 0L

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            main.launch {
                // A different network: the old socket is bound to the old one and dies silently.
                val moved = network != null && network != n
                network = n
                if (wanted() && (socket == null || moved)) fresh("network ${if (moved) "changed" else "back"}")
            }
        }
        override fun onLost(n: Network) {
            main.launch { if (n == network) { network = null; live.value = false } }
        }
    }

    // Leaving Doze or the screen coming on: the socket was likely cut while the phone slept.
    private val wake = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val idle = c.getSystemService(PowerManager::class.java)?.isDeviceIdleMode == true
            android.util.Log.d(TAG, "Party: ${i.action?.substringAfterLast('.')} idle=$idle")
            // An attempt started while asleep can't get through: start over rather than wait for it.
            if (!idle) main.launch { poke("wake: ${i.action?.substringAfterLast('.')}", restartOpening = true) }
        }
    }

    init {
        runCatching { context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networks) }
        runCatching {
            val f = IntentFilter().apply {
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(context, wake, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { android.util.Log.w(TAG, "Party: can't watch for wake-ups", it) }
    }

    /**
     * Make sure the server can reach this phone: reconnect at once if the socket is down, still
     * backing off, or has been quiet longer than its keep-alive (dead without knowing it).
     */
    fun poke(why: String, restartOpening: Boolean = false) {
        if (!wanted()) return
        val now = SystemClock.elapsedRealtime()
        if (live.value && now - heardAt <= keepAliveMs * 2 + 5_000) return
        if (!restartOpening && !live.value && socket != null && now - openingAt < 8_000) return // still opening
        fresh(why)
    }

    /** [poke], then wait up to [timeoutMs] until the server can reach this phone. */
    suspend fun ensureLive(timeoutMs: Long): Boolean {
        poke("ensure")
        if (!wanted()) return false
        return withTimeoutOrNull(timeoutMs) { live.first { it } } != null
    }

    private fun fresh(why: String) {
        android.util.Log.i(TAG, "Party: reconnect now ($why)")
        disconnect()
        attempt = 0
        reconnect(now = true)
    }

    private fun wanted() = backend != null && enabled

    /** Signed in (non-null [backend], not offline) and allowed: be controllable; otherwise close. */
    fun update(backend: MusicBackend?, enabled: Boolean) {
        val changed = backend !== this.backend || enabled != this.enabled
        val wasEnabled = this.enabled && this.backend === backend
        this.backend = backend
        this.enabled = enabled
        if (!changed) return
        disconnect()
        if (backend != null && !enabled && wasEnabled) {
            // Tell the server right away that this phone can't be controlled any more.
            main.launch { withContext(Dispatchers.IO) { runCatching { backend.postCapabilities(false) } } }
        }
        attempt = 0
        if (wanted()) reconnect(now = true)
    }

    fun close() {
        backend = null
        disconnect()
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networks) }
        runCatching { context.unregisterReceiver(wake) }
    }

    private fun disconnect() {
        generation++
        live.value = false
        connecting?.cancel()
        keepAlive?.cancel()
        socket?.close(1000, null)
        socket = null
    }

    private fun reconnect(now: Boolean) {
        connecting?.cancel()
        val gen = ++generation
        connecting = main.launch {
            if (!now) delay(reconnectDelay(attempt++) * 1000)
            val b = backend ?: return@launch
            if (!wanted() || gen != generation) return@launch
            val auth = b.authFor(b.socketUrl().replaceFirst("ws", "http")).orEmpty()
            openingAt = SystemClock.elapsedRealtime()
            socket = client.newWebSocket(Request.Builder().url(b.socketUrl()).header("Authorization", auth).build(), Listener(gen))
        }
    }

    private inner class Listener(private val gen: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            android.util.Log.i(TAG, "Party: socket open")
            main.launch {
                if (gen != generation) return@launch
                attempt = 0
                heardAt = SystemClock.elapsedRealtime()
                // Capabilities after the socket is up: Jellyfin ties them to the live session.
                val b = backend ?: return@launch
                val ok = withContext(Dispatchers.IO) { runCatching { b.postCapabilities(true) }.isSuccess }
                if (gen != generation) return@launch
                if (ok) live.value = true else android.util.Log.w(TAG, "Party: capabilities failed")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            main.launch { if (gen == generation) heardAt = SystemClock.elapsedRealtime() }
            val cmd = parseRemote(text) ?: return
            if (cmd !is RemoteCommand.KeepAlive) android.util.Log.i(TAG, "Party: $cmd")
            main.launch { if (gen == generation) handle(cmd) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost()
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            android.util.Log.w(TAG, "Party: socket failed (${response?.code})", t)
            lost()
        }

        private fun lost() {
            main.launch {
                if (gen != generation) return@launch
                socket = null
                live.value = false
                keepAlive?.cancel()
                if (wanted()) reconnect(now = false)
            }
        }
    }

    private fun handle(cmd: RemoteCommand) {
        when (cmd) {
            is RemoteCommand.KeepAlive -> {
                keepAlive?.cancel()
                val every = (cmd.seconds.coerceAtLeast(10) * 1000L) / 2
                keepAliveMs = every
                keepAlive = main.launch {
                    while (isActive) {
                        socket?.send("""{"MessageType":"KeepAlive"}""")
                        delay(every)
                    }
                }
            }
            is RemoteCommand.Play -> { app.remotePlayAt.value = SystemClock.elapsedRealtime(); play(cmd) }
            is RemoteCommand.Playstate -> playstate(cmd)
            is RemoteCommand.SetVolume -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeStep(cmd.percent, max), 0)
                onChange()
            }
            is RemoteCommand.Volume -> {
                val dir = when (cmd.name) {
                    "Mute" -> AudioManager.ADJUST_MUTE
                    "Unmute" -> AudioManager.ADJUST_UNMUTE
                    "ToggleMute" -> AudioManager.ADJUST_TOGGLE_MUTE
                    "VolumeUp" -> AudioManager.ADJUST_RAISE
                    else -> AudioManager.ADJUST_LOWER
                }
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                onChange()
            }
            is RemoteCommand.SetRepeat -> player.repeatMode = cmd.mode
            is RemoteCommand.SetShuffle -> app.player.setShuffle(cmd.on)
            is RemoteCommand.Message -> Toast.makeText(context, cmd.text, Toast.LENGTH_LONG).show()
        }
    }

    private fun playstate(cmd: RemoteCommand.Playstate) {
        when (cmd.command) {
            // Meant to play counts as playing: while it buffers, PlayPause is a pause.
            "PlayPause" -> if (arriving(null)) {} else if (player.playWhenReady) { player.pause(); app.fm.quiet() } else resume()
            "Pause" -> if (!arriving(true)) {
                player.pause()
                app.fm.quiet()
            }
            "Unpause" -> if (!arriving(false)) resume()
            // On a station, Next and Previous from another device go up and down the dial, as here.
            "NextTrack" -> if (app.fm.skipsStations()) app.fm.scan(true) else player.seekToNext()
            "PreviousTrack" -> if (app.fm.skipsStations()) app.fm.scan(false) else player.seekToPrevious()
            "Seek" -> cmd.seekMs?.let(player::seekTo)
            "Stop" -> {
                // The music moved to another device: stop here, keeping the queue to continue later.
                val id = player.currentMediaItem?.mediaId
                val pos = player.currentPosition
                commands++
                // A station moved away goes with its songs (or one still tuning in): none is left
                // here to play as an ordinary song.
                app.fm.silence()
                player.pause()
                player.stop()
                val b = backend
                if (b != null && id != null) ReportLane.send { b.reportStopped(id, pos) }
            }
        }
    }

    private fun resume() {
        // A station goes back to what is on air (or, between stations, tunes in), as Play does here.
        if (app.fm.resumes()) return
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(player.currentMediaItemIndex, 0)
        player.play()
    }

    private fun play(cmd: RemoteCommand.Play) {
        val b = backend ?: return
        val now = cmd.mode == "PlayNow" || player.mediaItemCount == 0
        if (now) {
            commands++
            app.musicSentAt = android.os.SystemClock.elapsedRealtime()
        }
        // A station still tuning in (moved here a moment ago) gives way: what was played after
        // it is what plays (2026-12-17 18:04:16 the station came in over the song).
        if (now && app.fm.tuningIn) app.fm.silence()
        val mine = commands
        if (now) {
            loading = mine
            loadPaused = false
        }
        main.launch {
            val tracks = withContext(Dispatchers.IO) { runCatching { b.tracksById(cmd.ids) }.getOrDefault(emptyList()) }
            val pairs = tracks.mapNotNull { t -> PlayerConnection.playable(app, t)?.let { t to it } }
            val startPaused = now && loading == mine && loadPaused
            if (now && loading == mine) loading = 0
            if (pairs.isEmpty()) return@launch
            if (now && mine != commands) {
                android.util.Log.i("MEDU", "Party: a Play gave way to a later command")
                return@launch
            }
            val items = pairs.map { it.second }
            if (now) {
                val wanted = cmd.ids.getOrNull(cmd.startIndex)
                val start = pairs.indexOfFirst { it.first.id == wanted }.coerceAtLeast(0)
                app.player.forgetQueueState()
                player.shuffleModeEnabled = false
                player.setMediaItems(items, start, if (pairs.getOrNull(start)?.first?.id == wanted) cmd.startMs else 0L)
                player.prepare()
                if (startPaused) player.pause() else player.play()
            } else if (cmd.mode == "PlayNext") {
                player.addMediaItems(player.currentMediaItemIndex + 1, items)
            } else {
                player.addMediaItems(items)
            }
        }
    }
}
