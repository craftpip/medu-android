package pe.boniface.medu.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import pe.boniface.medu.api.ConnectApi
import pe.boniface.medu.app.Session
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.player.reconnectDelay
import java.util.concurrent.TimeUnit

/** The devices socket, behind an interface so the feed can be tested without a server. */
fun interface DeviceSockets {
    /** Open [url] signed in with [auth]; [events] hears it from any thread. */
    fun open(url: String, auth: String, events: SocketEvents): SocketHandle
}

interface SocketEvents {
    fun onOpen() {}
    fun onMessage(text: String)
    /** Closed or failed: [closeCode] from a close frame, [httpCode] from a refused handshake. */
    fun onClosed(closeCode: Int?, httpCode: Int?, error: Throwable?)
}

fun interface SocketHandle {
    fun close()
}

/** The real socket, over OkHttp. */
class OkHttpDeviceSockets(base: OkHttpClient) : DeviceSockets {
    private val client = base.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(30, TimeUnit.SECONDS).build()

    override fun open(url: String, auth: String, events: SocketEvents): SocketHandle {
        // The Authorization header signs in; ?api_key= gets a 403 through the gateway.
        val ws = client.newWebSocket(Request.Builder().url(url).header("Authorization", auth).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = events.onOpen()
            override fun onMessage(webSocket: WebSocket, text: String) = events.onMessage(text)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = events.onClosed(code, null, null)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = events.onClosed(null, response?.code, t)
        })
        return SocketHandle { ws.close(1000, null) }
    }
}

/**
 * Keeps the account's device list fresh (plans/one-player.md): on a MĒDU Server it listens on
 * `WS /backend/v1/devices/socket` ([ConnectApi.devicesSocketUrl]) and polls `GET /devices` every
 * [pollMs] only until the socket's first message (an older server accepts the socket and never
 * sends one) and while it is down, reconnecting after 1, 2, 5, 15, then 30 s. Plain Jellyfin
 * (no socket URL) polls. Every accepted list goes to [onList] with its source and feed sequence
 * number; a poll that started before a newer push is dropped ([FeedOrder]). A refused sign-in
 * (close 1008/4401, HTTP 401/403) goes to [onAuthFailure] once per run. Runs on [scope], which
 * must be single-threaded (Main); call everything from it.
 */
class DeviceRepository(
    private val scope: CoroutineScope,
    private val sockets: DeviceSockets,
    private val onList: (DeviceList, source: String, seq: Long) -> Unit,
    private val onAuthFailure: (Session) -> Unit,
    private val log: (String) -> Unit = {},
    private val pollMs: Long = POLL_MS,
    private val reconnectMs: (Int) -> Long = { reconnectDelay(it) * 1000 },
) {
    private class Run(val session: Session, val api: ConnectApi)

    private var run: Run? = null
    private var socket: SocketHandle? = null
    /** The socket is open and has delivered a list. */
    var live = false
        private set
    private var reconnecting: Job? = null
    private var polling: Job? = null
    private var attempt = 0
    /** Bumped on every (re)connect and stop, so callbacks from an old socket are ignored. */
    private var generation = 0
    private val order = FeedOrder()
    private var authReported = false

    val running: Boolean get() = run != null

    /** Follow [session]'s devices through [api] (no-op when already on the same session); null stops. */
    fun run(session: Session?, api: ConnectApi?) {
        val r = run
        if (r != null && session != null && r.session == session) return
        stop()
        if (session == null || api == null) return
        run = Run(session, api)
        attempt = 0
        authReported = false
        if (api.devicesSocketUrl() != null) connect()
        poll()
    }

    fun stop() {
        generation++
        run = null
        live = false
        reconnecting?.cancel()
        polling?.cancel()
        socket?.close()
        socket = null
    }

    /** Fetch the list once now, unless the socket will push the change anyway. */
    fun refresh() {
        val r = run ?: return
        if (live) return
        scope.launch { fetch(r) }
    }

    /** Fetch the list now, even while the socket is live (a sheet opening); returns the failure, if any. */
    suspend fun fetchNow(): Throwable? = run?.let { fetch(it, "fetch") }

    private suspend fun fetch(r: Run, source: String = "poll"): Throwable? {
        val token = order.pollStarted()
        val result = runCatching { r.api.deviceList() }
        val list = result.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            log("Devices: list failed (${it.message})")
            return it
        }
        if (run !== r) return null
        val seq = order.acceptPoll(token)
        if (seq == null) {
            log("Devices: dropped a $source result older than the last push")
            return null
        }
        onList(list, source, seq)
        return null
    }

    private fun poll() {
        if (polling?.isActive == true) return
        val r = run ?: return
        polling = scope.launch {
            while (isActive && run === r && !live) {
                fetch(r)
                delay(pollMs)
            }
        }
    }

    private fun connect() {
        val r = run ?: return
        val url = r.api.devicesSocketUrl() ?: return
        val gen = ++generation
        socket = sockets.open(url, r.session.authHeader, Events(gen, r))
    }

    private inner class Events(private val gen: Int, private val r: Run) : SocketEvents {
        override fun onOpen() = log("Devices: socket open")

        override fun onMessage(text: String) {
            val list = r.api.parseDeviceMessage(text) ?: return
            scope.launch {
                if (gen != generation) return@launch
                attempt = 0
                live = true
                polling?.cancel()
                onList(list, "socket", order.acceptPush())
            }
        }

        override fun onClosed(closeCode: Int?, httpCode: Int?, error: Throwable?) {
            scope.launch {
                if (gen != generation) return@launch
                log("Devices: socket closed (${closeCode ?: "-"} / http ${httpCode ?: "-"} ${error?.message.orEmpty()})")
                val rejected = authRejected(closeCode, httpCode)
                socket = null
                live = false
                if (rejected && !authReported) {
                    authReported = true
                    onAuthFailure(r.session)
                }
                // Until it is back, poll so the phone still follows.
                poll()
                reconnecting?.cancel()
                reconnecting = scope.launch {
                    // The server refused the token: retry only at the slowest pace.
                    if (rejected) attempt = 4
                    delay(reconnectMs(attempt++))
                    if (gen == generation && run === r) connect()
                }
            }
        }
    }

    companion object {
        const val POLL_MS = 3_000L
    }
}

/**
 * The server refused the devices socket's sign-in: it closes with 1008 (policy violation) before
 * accepting (`medu_server/api.py` devices_socket), which can also reach us as a 401/403 handshake.
 */
fun authRejected(closeCode: Int?, httpCode: Int?): Boolean =
    closeCode == 1008 || closeCode == 4401 || httpCode == 401 || httpCode == 403

/**
 * Orders device lists from the socket and from polls. Every accepted list gets the next sequence
 * number; a poll whose request started before the latest socket push is stale and is dropped.
 */
class FeedOrder {
    /** The last accepted list's sequence number (0 before any). */
    var seq = 0L
        private set
    private var pushes = 0L

    /** A poll is about to ask; pass the token to [acceptPoll] with its result. */
    fun pollStarted(): Long = pushes

    /** The poll's sequence number, or null when a push arrived after it started. */
    fun acceptPoll(token: Long): Long? = if (token != pushes) null else ++seq

    /** A socket push: always the newest. */
    fun acceptPush(): Long {
        pushes++
        return ++seq
    }
}
