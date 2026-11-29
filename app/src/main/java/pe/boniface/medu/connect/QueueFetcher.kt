package pe.boniface.medu.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceQueue

/**
 * When the followed device's queue (`GET /devices/{id}/queue`, ~140 KB for 100 entries) is
 * fetched. Only when it can have changed: the followed device or its track changed, or the
 * device list reports another `queue_length`; or the queue view opens and the copy here is older
 * than [staleMs]. Never more than once per [minGapMs] per device: a burst (skipping through
 * tracks) is coalesced into one fetch for the latest device state once the gap has passed.
 *
 * Devices pushes with no `now_playing` (a device between tracks) or no `queue_length` change
 * nothing. Runs on [scope], which must be single-threaded (Main); call everything from it.
 */
class QueueFetcher(
    private val scope: CoroutineScope,
    private val clock: ConnectClock,
    private val fetch: suspend (Device) -> DeviceQueue?,
    private val onQueue: (Device, DeviceQueue) -> Unit,
    private val log: (String) -> Unit = {},
    private val minGapMs: Long = MIN_GAP_MS,
    private val staleMs: Long = STALE_MS,
) {
    private data class Key(val deviceId: String, val trackId: String, val queueLength: Int?)

    /** What the last fetch was asked for (device, track, queue length). */
    private var key: Key? = null
    /** The latest state still to fetch, coalesced. */
    private var wanted: Device? = null
    private var job: Job? = null
    /** When the last fetch per device started, and when one last answered (elapsed ms). */
    private val startedAt = HashMap<String, Long>()
    private val fetchedAt = HashMap<String, Long>()

    /** A device list (push or poll) shows [d], the followed device. */
    fun onDevice(d: Device) {
        val k = key
        val sameDevice = k?.deviceId == d.id
        // A blank report keeps the last track (as the player does); a remembered one only counts before any.
        val p = d.playing ?: d.resume.takeIf { !sameDevice } ?: return
        val sameTrack = sameDevice && k?.trackId == p.track.id
        val length = p.queueLength ?: k?.queueLength.takeIf { sameTrack }
        val next = Key(d.id, p.track.id, length)
        if (next == k) {
            // Same queue: only the device object (position, volume) is newer.
            if (wanted?.id == d.id) wanted = d
            return
        }
        key = next
        request(d)
    }

    /** The queue view opened on [d]: fetch again if the copy here is older than [staleMs]. */
    fun opened(d: Device) {
        val at = fetchedAt[d.id]
        if (at != null && clock.elapsedMs() - at < staleMs) return
        request(d)
    }

    /** Stop following (another device, or a new session): drop what is on its way. */
    fun reset() {
        job?.cancel()
        job = null
        wanted = null
        key = null
    }

    private fun request(d: Device) {
        wanted = d
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                val w = wanted ?: break
                val wait = (startedAt[w.id] ?: Long.MIN_VALUE / 2) + minGapMs - clock.elapsedMs()
                if (wait > 0) {
                    delay(wait)
                    continue
                }
                wanted = null
                startedAt[w.id] = clock.elapsedMs()
                val q = try {
                    fetch(w)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    log("Connect: no queue for ${w.name} (${e.message})")
                    null
                }
                if (q != null) {
                    fetchedAt[w.id] = clock.elapsedMs()
                    onQueue(w, q)
                }
            }
        }
    }

    companion object {
        const val MIN_GAP_MS = 2_000L
        const val STALE_MS = 10_000L
    }
}
