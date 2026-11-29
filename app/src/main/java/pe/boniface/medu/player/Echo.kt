package pe.boniface.medu.player

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.Net
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A live stream playing over the music, for the banner. */
data class EchoLive(
    val stream: String,
    val from: String,
    val relayed: Boolean = false,
    /** A VPN on this phone takes local traffic too: the likely reason for the relay. */
    val vpn: Boolean = false,
    /** Our part of the delay: jitter buffer + output, in ms; null until known. */
    val latencyMs: Int? = null,
    val bluetooth: Boolean = false,
    /** Peak level 0–1 for the meter. */
    val level: Float = 0f,
    val muted: Boolean = false,
    val volume: Float = 1f,
    /** Waiting for UDP or the relay. */
    val connecting: Boolean = true,
)

/** An offer waiting for Listen / Ignore ("Ask first"). */
data class EchoAsk(val stream: String, val from: String)

/** What the UI sees of MĒDU Echo, and what it can do. The receiver lives in [PlaybackService]. */
object EchoHub {
    internal val _live = MutableStateFlow<List<EchoLive>>(emptyList())
    val live: StateFlow<List<EchoLive>> = _live
    internal val _asking = MutableStateFlow<List<EchoAsk>>(emptyList())
    val asking: StateFlow<List<EchoAsk>> = _asking
    internal var receiver: EchoReceiver? = null

    fun leave(stream: String) = receiver?.leave(stream)
    fun leaveAll() = _live.value.forEach { leave(it.stream) }
    fun listen(stream: String) = receiver?.accept(stream)
    fun ignore(stream: String) = receiver?.ignore(stream)
    fun setMuted(stream: String, muted: Boolean) = receiver?.setMuted(stream, muted)
    fun setVolume(stream: String, volume: Float) = receiver?.setVolume(stream, volume)

    internal fun update(stream: String, change: (EchoLive) -> EchoLive) {
        _live.value = _live.value.map { if (it.stream == stream) change(it) else it }
    }
}

/**
 * MĒDU Echo receiver (docs/ECHO-PLAN.md): keeps the control socket open, joins offered streams
 * and plays them on a low-latency AudioTrack mixed over the music. It never requests audio focus,
 * so ExoPlayer and the queue are left alone. Methods are called on the main thread.
 */
class EchoReceiver(
    private val context: Context,
    private val app: AppContainer,
    private val main: CoroutineScope,
    /** Ask-first: show the Listen / Ignore notification. */
    private val onAsk: (EchoAsk?) -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val client = Net.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(25, TimeUnit.SECONDS).build()

    private var backend: MusicBackend? = null
    private var socket: WebSocket? = null
    private var job: Job? = null
    private var attempt = 0
    private var generation = 0
    private val streams = HashMap<String, Stream>()
    private val pending = HashMap<String, EchoOffer>()

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            main.launch { if (backend != null && socket == null) connect(now = true) }
        }

        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
            // Wi-Fi ↔ mobile data changes the preferred codec.
            main.launch { sendHello() }
        }
    }

    init {
        runCatching { context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network) }
        EchoHub.receiver = this
    }

    /** On a MĒDU Server with Echo and online: connect; otherwise close everything. */
    fun update(backend: MusicBackend?) {
        if (backend === this.backend) return
        close(keepCallback = true)
        this.backend = backend
        attempt = 0
        if (backend != null) connect(now = true)
    }

    fun close(keepCallback: Boolean = false) {
        backend = null
        generation++
        job?.cancel()
        socket?.close(1000, null)
        socket = null
        streams.values.toList().forEach { it.end(sendBye = true) }
        streams.clear()
        pending.clear()
        EchoHub._asking.value = emptyList()
        onAsk(null)
        if (!keepCallback) {
            runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
            if (EchoHub.receiver === this) EchoHub.receiver = null
        }
    }

    private fun connect(now: Boolean) {
        job?.cancel()
        val gen = ++generation
        job = main.launch {
            if (!now) delay(reconnectDelay(attempt++) * 1000)
            val b = backend ?: return@launch
            // Servers without Echo: stay quiet instead of retrying a socket that can't exist.
            val supported = withContext(Dispatchers.IO) { b.liveAudio() }
            if (gen != generation) return@launch
            if (!supported) {
                // "No" can also mean the question failed (a network blip, the server
                // restarting): never give up, ask again with the usual backoff (≤ 30 s).
                Log.i(TAG, "Echo: not available right now; asking again later")
                if (backend != null) connect(now = false)
                return@launch
            }
            val url = b.backendSocketUrl("echo/socket")
            val auth = b.authFor(url.replaceFirst("ws", "http")).orEmpty()
            socket = client.newWebSocket(Request.Builder().url(url).header("Authorization", auth).build(), Control(gen))
        }
    }

    private fun onMobileData(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun nativeRate(): Int = audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000

    private fun sendHello() {
        val s = socket ?: return
        val settings = app.store.settings.value
        val opusFirst = settings.echoSaveData || onMobileData()
        val codecs = if (opusFirst) listOf("opus", "pcm_s16le") else listOf("pcm_s16le", "opus")
        val lowLatency = nativeRate() == 48_000 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY)
        val hello = JsonObject(
            mapOf(
                "type" to JsonPrimitive("hello"),
                "udp" to JsonPrimitive(true),
                "codecs" to JsonArray(codecs.map(::JsonPrimitive)),
                "rates" to JsonArray(listOf(JsonPrimitive(48_000))),
                "low_latency" to JsonPrimitive(lowLatency),
                // Android receives only, for now.
                "send" to JsonPrimitive(false),
                "accept" to JsonPrimitive(listOf("auto", "ask", "off")[settings.echoMode.coerceIn(0, 2)]),
            )
        )
        s.send(hello.toString())
    }

    private inner class Control(private val gen: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.launch {
                if (gen != generation) return@launch
                attempt = 0
                sendHello()
                // Keep-alive: the server drops sockets silent for 60 s.
                launch {
                    while (isActive && gen == generation) {
                        delay(25_000)
                        socket?.send("""{"type":"ping"}""")
                    }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = runCatching { Net.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            main.launch { if (gen == generation) handle(m) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost()
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "Echo: control socket failed (${response?.code})", t)
            lost()
        }

        private fun lost() {
            main.launch {
                if (gen != generation) return@launch
                socket = null
                if (backend != null) connect(now = false)
            }
        }
    }

    private fun handle(m: JsonObject) {
        when ((m["type"] as? JsonPrimitive)?.content) {
            "echo.offer" -> {
                val offer = parseOffer(m) ?: return
                when (app.store.settings.value.echoMode) {
                    2 -> return
                    1 -> {
                        pending[offer.stream] = offer
                        val ask = EchoAsk(offer.stream, offer.from)
                        EchoHub._asking.value = EchoHub._asking.value.filter { it.stream != offer.stream } + ask
                        onAsk(ask)
                    }
                    else -> join(offer)
                }
            }
            "echo.end" -> {
                val id = (m["stream"] as? JsonPrimitive)?.content ?: return
                dropAsk(id)
                streams.remove(id)?.end(sendBye = false)
            }
        }
    }

    private fun dropAsk(stream: String) {
        pending.remove(stream)
        EchoHub._asking.value = EchoHub._asking.value.filter { it.stream != stream }
        onAsk(EchoHub._asking.value.lastOrNull())
    }

    fun accept(stream: String) {
        val offer = pending[stream] ?: return dropAsk(stream)
        dropAsk(stream)
        join(offer)
    }

    fun ignore(stream: String) = dropAsk(stream)

    fun leave(stream: String) {
        streams.remove(stream)?.end(sendBye = true)
    }

    fun setMuted(stream: String, muted: Boolean) {
        streams[stream]?.muted = muted
        EchoHub.update(stream) { it.copy(muted = muted) }
    }

    fun setVolume(stream: String, volume: Float) {
        streams[stream]?.volume = volume.coerceIn(0f, 1f)
        EchoHub.update(stream) { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }

    private fun join(offer: EchoOffer) {
        if (streams.containsKey(offer.stream)) return
        // The server allows two streams per user; so do we.
        if (streams.size >= 2) return
        val b = backend ?: return
        val st = runCatching { Stream(offer, b) }.onFailure { Log.w(TAG, "Echo: couldn't join", it) }.getOrNull() ?: return
        streams[offer.stream] = st
        EchoHub._live.value = EchoHub._live.value.filter { it.stream != offer.stream } +
            EchoLive(offer.stream, offer.from, volume = app.store.settings.value.echoVolume)
        st.start()
    }

    private fun answer(stream: String, port: Int) {
        val cands = localAddresses().map { ip -> JsonObject(mapOf("ip" to JsonPrimitive(ip), "port" to JsonPrimitive(port))) }
        socket?.send(JsonObject(mapOf("type" to JsonPrimitive("echo.answer"), "stream" to JsonPrimitive(stream), "candidates" to JsonArray(cands))).toString())
    }

    /** One joined stream: UDP (or the relay), decryption, the jitter buffer and its own AudioTrack. */
    private inner class Stream(val offer: EchoOffer, val backend: MusicBackend) {
        private val cipher = EchoCipher(offer.key, offer.tag, fromSender = false)
        private val replay = ReplayWindow()
        private val samplesPerFrame = offer.rate * offer.frameMs / 1000
        private val jitter = JitterBuffer(offer.frameMs, jitterRange(app.store.settings.value.echoDelay))
        private val udp = DatagramSocket(0).apply {
            runCatching { trafficClass = 0xB8 } // DSCP EF: Wi-Fi's voice queue
            // Wi-Fi hands over everything that queued while it slept in one go; a small buffer drops most of it.
            runCatching { receiveBufferSize = 4 shl 20 }
            soTimeout = 500
        }
        /** Which path each in-flight Opus frame came by (slot = index % 512), for the path stats. */
        private val opusFrom = arrayOfNulls<InetSocketAddress>(512)
        /** Opus packets already handed to the decoder (slot = index % 512; receive thread only). */
        private val opusSeen = LongArray(512) { -1L }
        /** Decodes on its own thread and delivers each frame from there: the receive loop never waits on MediaCodec. */
        private val opus = if (offer.codec == "opus") OpusDecoder(offer.rate, offer.channels, offer.frameMs) { i, pcm ->
            deliver(i, pcm, false, opusFrom[(i and 511).toInt()])
        } else null
        private val outRate = nativeRate()
        @Volatile private var running = true
        @Volatile private var sender: InetSocketAddress? = null
        @Volatile private var relay: WebSocket? = null
        @Volatile private var lastPacket = 0L
        /** When the last AUDIO frame arrived; probes alone don't count as a working path. */
        @Volatile private var lastAudio = 0L
        @Volatile private var lastProbeReply = 0L
        /** Direct (UDP) audio: when the current unbroken run of it started, and its latest frame. */
        @Volatile private var udpSince = 0L
        @Volatile private var udpAudioAt = 0L
        @Volatile var muted = false
        @Volatile var volume = app.store.settings.value.echoVolume
        @Volatile private var level = 0f
        @Volatile private var outputMs = 0
        private val wifi = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(
            if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            "medu-echo",
        ).apply { setReferenceCounted(false) }
        /** The low-latency lock only counts while the app is on screen; this one keeps Wi-Fi power saving off with the screen off too. */
        @Suppress("DEPRECATION")
        private val wifiAwake = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "medu-echo-awake").apply { setReferenceCounted(false) }
        private var watch: Job? = null
        private var statsJob: Job? = null

        // Receiver stats for `EchoStats` log lines (scripts/echo-e2e.sh on the desktop): counters only.
        private val rxPackets = AtomicLong()
        private val audioFrames = AtomicLong()
        private val silenceFrames = AtomicLong()
        private val dupFrames = AtomicLong()
        /** Sound frames that arrived after their turn to play: received, but not played. */
        private val lateFrames = AtomicLong()
        /** Frame indices received lately (slot = index % 512), so a frame counts once: no allocation. */
        private val seenFrames = LongArray(512) { -1L }
        private val udpAudio = AtomicLong()
        private val relayAudio = AtomicLong()
        @Volatile private var playedFrames = 0L
        @Volatile private var underruns = 0L
        /** Peak of the PCM written since the last stats line, before the user volume (written by echo-out). */
        @Volatile private var peakWindow = 0f
        private var lastUdpAudio = 0L
        private var lastRelayAudio = 0L
        private val zeros = ByteArray(samplesPerFrame * 4)

        private fun statsLine(prefix: String): String {
            val u = udpAudio.get()
            val r = relayAudio.get()
            val path = when {
                r > lastRelayAudio -> "relay"
                u > lastUdpAudio -> "udp"
                relay != null -> "relay"
                sender != null -> "udp"
                else -> "none"
            }
            lastUdpAudio = u
            lastRelayAudio = r
            val peak = peakWindow
            peakWindow = 0f
            return "EchoStats ${prefix}stream=${offer.stream} path=$path rx=${rxPackets.get()} audio=${audioFrames.get()} late=${lateFrames.get()} " +
                "silence=${silenceFrames.get()} dup=${dupFrames.get()} played=$playedFrames underruns=$underruns " +
                "peak=${"%.3f".format(java.util.Locale.ROOT, peak)} depthMs=${jitter.depthMs} targetMs=${jitter.target * offer.frameMs} stallMs=${jitter.stallFloor * offer.frameMs} outMs=$outputMs udpAudio=$u relayAudio=$r"
        }

        fun start() {
            wifi.acquire()
            runCatching { wifiAwake.acquire() }
            Thread(::receive, "echo-rx").start()
            Thread(::write, "echo-out").start()
            answer(offer.stream, udp.localPort)
            statsJob = main.launch {
                while (isActive && running) {
                    delay(1_000)
                    if (running) Log.i(TAG, statsLine(""))
                }
            }
            val probe = cipher.seal(EchoType.PROBE, app.store.deviceId.toByteArray())
            watch = main.launch {
                // Probe every 20 ms for up to 1 s; both sides send first so firewalls let replies in.
                val until = System.currentTimeMillis() + 1_000
                while (isActive && running && sender == null && System.currentTimeMillis() < until) {
                    withContext(Dispatchers.IO) {
                        for ((ip, port) in offer.candidates) runCatching { udp.send(DatagramPacket(probe, probe.size, InetSocketAddress(ip, port))) }
                    }
                    delay(20)
                }
                if (running && sender == null && relay == null) openRelay()
                // Packets may come in while ours can't get out (a firewall on the sender's side):
                // then the sender never learns our address and sends no audio. Don't wait in silence.
                delay(500)
                if (running && lastAudio == 0L && relay == null) {
                    Log.i(TAG, "Echo: no audio over UDP from ${offer.from}; using the relay")
                    openRelay()
                }
                // Ended by the sender's silence: 2 s without a packet.
                while (isActive && running) {
                    delay(500)
                    // The network can change (a VPN switched off, another Wi-Fi): keep looking for the
                    // direct path, and leave the relay once direct audio has flowed steadily for 3 s.
                    if (sender == null || System.currentTimeMillis() - udpAudioAt > 1_000) {
                        withContext(Dispatchers.IO) {
                            for ((ip, port) in offer.candidates) runCatching { udp.send(DatagramPacket(probe, probe.size, InetSocketAddress(ip, port))) }
                        }
                    }
                    val now = System.currentTimeMillis()
                    // Direct audio stopped mid-stream (the network changed): carry on over the relay.
                    if (relay == null && udpAudioAt > 0 && now - udpAudioAt > 1_500) {
                        Log.i(TAG, "Echo: direct audio from ${offer.from} stopped; switching to the relay")
                        openRelay()
                    }
                    relay?.let { ws ->
                        // Ten steady seconds, so a Wi-Fi that pauses now and then doesn't flip paths back and forth.
                        if (now - udpAudioAt < 500 && now - udpSince > 10_000) {
                            Log.i(TAG, "Echo: direct path to ${offer.from} works now; leaving the relay")
                            relay = null
                            ws.close(1000, null)
                            EchoHub.update(offer.stream) { it.copy(relayed = false, vpn = false) }
                        }
                    }
                    val l = level
                    EchoHub.update(offer.stream) {
                        it.copy(level = if (muted) 0f else l, latencyMs = if (lastPacket > 0) jitter.depthMs + outputMs else null, connecting = lastPacket == 0L, bluetooth = bluetooth)
                    }
                    if (lastPacket > 0 && System.currentTimeMillis() - lastPacket > 2_000) {
                        streams.remove(offer.stream)
                        end(sendBye = false)
                    }
                }
            }
        }

        private fun openRelay() {
            Log.i(TAG, "Echo: no UDP path to ${offer.from}; using the relay")
            val url = backend.backendSocketUrl("echo/${offer.stream}/listen")
            val auth = backend.authFor(url.replaceFirst("ws", "http")).orEmpty()
            relay = client.newWebSocket(Request.Builder().url(url).header("Authorization", auth).build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val data = bytes.toByteArray()
                    packet(data, data.size, null)
                }
            })
            val vpn = runCatching {
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            }.getOrDefault(false)
            if (vpn) Log.i(TAG, "Echo: a VPN is on; it carries local traffic too, so UDP can't reach this phone")
            EchoHub.update(offer.stream) { it.copy(relayed = true, vpn = vpn) }
        }

        private fun receive() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ByteArray(2048)
            val dp = DatagramPacket(buf, buf.size)
            while (running) {
                try {
                    udp.receive(dp)
                } catch (e: java.net.SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    break
                }
                packet(buf, dp.length, dp.socketAddress as? InetSocketAddress)
            }
        }

        private fun packet(data: ByteArray, length: Int, from: InetSocketAddress?) {
            val p = cipher.open(data, length) ?: return
            if (!replay.accept(p.type, p.seq)) return
            if (from != null && sender == null) sender = from
            lastPacket = System.currentTimeMillis()
            rxPackets.incrementAndGet()
            when (p.type) {
                // Answer the sender's probe on the path it opened, so it learns where we are
                // even when our own probes were dropped. At most every 100 ms: no ping-pong.
                EchoType.PROBE -> if (from != null && lastPacket - lastProbeReply > 100) {
                    lastProbeReply = lastPacket
                    val reply = cipher.seal(EchoType.PROBE, app.store.deviceId.toByteArray())
                    runCatching { udp.send(DatagramPacket(reply, reply.size, from)) }
                }
                EchoType.AUDIO, EchoType.AUDIO_REPEAT -> {
                    lastAudio = lastPacket
                    if (from != null) {
                        if (lastPacket - udpAudioAt > 1_000) udpSince = lastPacket
                        udpAudioAt = lastPacket
                    }
                    val (ts, payload) = audioBody(p) ?: return
                    val index = ts / samplesPerFrame.coerceAtLeast(1)
                    if (opus == null || p.silence) {
                        deliver(index, if (p.silence) zeros else payload, p.silence, from)
                        return
                    }
                    // Decode each packet once (its repeat is a duplicate), in arrival order.
                    val slot = (index and 511).toInt()
                    if (opusSeen[slot] == index) {
                        dupFrames.incrementAndGet()
                        return
                    }
                    opusSeen[slot] = index
                    opusFrom[slot] = from
                    opus.submit(index, payload)
                }
                EchoType.PING -> send(cipher.seal(EchoType.PONG, pongBody(p.body, jitter.depthMs, outputMs)))
                EchoType.BYE -> main.launch {
                    streams.remove(offer.stream)
                    end(sendBye = false)
                }
            }
        }

        /** One frame into the jitter buffer, with the stats; [pcm] is in the stream's channels. */
        private fun deliver(index: Long, pcm: ByteArray, silence: Boolean, from: InetSocketAddress?) {
            val stereo = if (offer.channels == 1 && !silence) monoToStereo(pcm) else pcm
            var late = false
            val fresh = synchronized(jitter) {
                late = jitter.isLate(index)
                jitter.push(index, stereo, lastPacket)
            }
            val slot = (index and 511).toInt()
            val first = synchronized(seenFrames) { (seenFrames[slot] != index).also { seenFrames[slot] = index } }
            when {
                // Late: received, but after its turn to play; once per frame (its repeat is usually late too).
                late && first && !silence -> lateFrames.incrementAndGet()
                !fresh -> dupFrames.incrementAndGet()
                silence -> silenceFrames.incrementAndGet()
                else -> {
                    audioFrames.incrementAndGet()
                    (if (from != null) udpAudio else relayAudio).incrementAndGet()
                }
            }
        }

        private fun send(bytes: ByteArray) {
            val to = sender
            if (to != null) runCatching { udp.send(DatagramPacket(bytes, bytes.size, to)) }
            else relay?.send(bytes.toByteString())
        }

        private val bluetooth: Boolean
            get() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            } && audio.isBluetoothA2dpOn

        private fun buildTrack(): AudioTrack {
            val frames = audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 240
            val min = AudioTrack.getMinBufferSize(outRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            return AudioTrack.Builder()
                // Media usage, but no audio focus request: Android mixes it over the music.
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(outRate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(maxOf(min, frames * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
                .also {
                    if (it.performanceMode != AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) Log.i(TAG, "Echo: no low-latency output on this phone")
                }
        }

        private fun write() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var track = buildTrack()
            track.play()
            val silence = ByteArray(samplesPerFrame * 4)
            var written = 0L
            val ts = AudioTimestamp()
            var lastMeasure = 0L
            var playing = false
            while (running) {
                // A phone call: hold the overlay until it ends.
                val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
                val frame = synchronized(jitter) { jitter.pop() }
                val pcm = if (inCall || frame == null) silence else frame
                level = if (frame == null) 0f else peakLevel(frame)
                if (frame != null) {
                    playing = true
                    if (level > 0f) playedFrames++
                    if (level > peakWindow) peakWindow = level
                } else if (playing) {
                    underruns++
                }
                val out = resampleStereo(pcm, offer.rate, outRate)
                track.setVolume(if (muted || inCall) 0f else volume)
                val n = track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
                if (n < 0) {
                    // The route changed (headphones, Bluetooth) and the track died: build a new one.
                    runCatching { track.release() }
                    track = buildTrack()
                    track.play()
                    written = 0
                    continue
                }
                written += n / 4
                val now = System.nanoTime()
                if (now - lastMeasure > 500_000_000L && track.getTimestamp(ts)) {
                    lastMeasure = now
                    val pending = written - ts.framePosition
                    outputMs = ((pending * 1000 / outRate) + (now - ts.nanoTime) / 1_000_000).toInt().coerceAtLeast(0)
                }
            }
            // Fade out over ~5 ms, then stop.
            runCatching {
                track.setVolume(0f)
                track.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
                track.stop()
                track.release()
            }
        }

        fun end(sendBye: Boolean) {
            if (!running) return
            if (sendBye) {
                val bye = cipher.seal(EchoType.BYE, ByteArray(0))
                Thread { repeat(3) { send(bye) } }.start()
            }
            running = false
            watch?.cancel()
            statsJob?.cancel()
            Log.i(TAG, statsLine("end "))
            relay?.close(1000, null)
            runCatching { if (wifi.isHeld) wifi.release() }
            runCatching { if (wifiAwake.isHeld) wifiAwake.release() }
            Thread { Thread.sleep(50); runCatching { udp.close() } }.start()
            opus?.release()
            EchoHub._live.value = EchoHub._live.value.filter { it.stream != offer.stream }
        }
    }

    companion object {
        private const val TAG = "MEDU"

        /** This phone's LAN IPv4 addresses, for the sender to probe. */
        fun localAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
                .map { it.hostAddress.orEmpty() }
                .filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }
}

/**
 * Opus → s16le with Android's built-in decoder (works on every supported version; only encoding
 * needs Android 10). MediaCodec runs asynchronously, on a thread of its own: a queue/dequeue round
 * trip can take several ms (Codec2 is out of process), far too long for the receive loop at 200
 * packets/s. Each output is matched back to its frame by its timestamp and handed to [onFrame].
 */
class OpusDecoder(rate: Int, channels: Int, private val frameMs: Int = 5, private val onFrame: (Long, ByteArray) -> Unit) {
    private val thread = android.os.HandlerThread("echo-opus", Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
    /** Packets waiting for an input buffer, and input buffers waiting for a packet. */
    private val pending = ArrayDeque<Pair<Long, ByteArray>>()
    private val free = ArrayDeque<Int>()
    @Volatile private var running = true
    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)

    init {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, channels)
        // OpusHead (RFC 7845) plus the pre-skip and seek pre-roll Android wants, in nanoseconds.
        val head = ByteBuffer.allocate(19).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray()).put(1).put(channels.toByte()).putShort(0).putInt(rate).putShort(0).put(0)
        head.flip()
        f.setByteBuffer("csd-0", head)
        f.setByteBuffer("csd-1", ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder()).putLong(0).flip() as ByteBuffer)
        f.setByteBuffer("csd-2", ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder()).putLong(80_000_000).flip() as ByteBuffer)
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, i: Int) {
                val next = synchronized(pending) { pending.removeFirstOrNull() ?: run { free.addLast(i); null } }
                if (next != null) queue(i, next.first, next.second)
            }

            override fun onOutputBufferAvailable(c: MediaCodec, o: Int, info: MediaCodec.BufferInfo) {
                if (!running) return
                runCatching {
                    if (info.size > 0) {
                        val b = c.getOutputBuffer(o)!!
                        val chunk = ByteArray(info.size)
                        b.position(info.offset)
                        b.get(chunk)
                        c.releaseOutputBuffer(o, false)
                        onFrame(opusFrameIndex(info.presentationTimeUs, frameMs), chunk)
                    } else {
                        c.releaseOutputBuffer(o, false)
                    }
                }
            }

            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
                Log.i("MEDU", "Echo: Opus output $format")
            }

            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                Log.w("MEDU", "Echo: Opus decoder", e)
            }
        }, android.os.Handler(thread.looper))
        codec.configure(f, null, null, 0)
        codec.start()
    }

    private fun queue(i: Int, index: Long, packet: ByteArray) {
        if (!running) return
        runCatching {
            codec.getInputBuffer(i)!!.apply { clear(); put(packet) }
            codec.queueInputBuffer(i, 0, packet.size, opusPtsUs(index, frameMs), 0)
        }
    }

    /** Decode frame [index]'s packet; its PCM comes to `onFrame` shortly, on the decoder's thread. */
    fun submit(index: Long, packet: ByteArray) {
        val i = synchronized(pending) {
            free.removeFirstOrNull() ?: run {
                // The decoder fell far behind: drop the oldest rather than add delay.
                if (pending.size >= 32) pending.removeFirst()
                pending.addLast(index to packet)
                null
            }
        }
        if (i != null) queue(i, index, packet)
    }

    fun release() {
        running = false
        runCatching { codec.stop() }
        runCatching { codec.release() }
        thread.quitSafely()
    }
}
