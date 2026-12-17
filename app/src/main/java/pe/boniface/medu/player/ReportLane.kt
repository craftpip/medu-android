package pe.boniface.medu.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Playback reports go to the server one at a time, in the order they were made. Sent side by
 * side, a "playing" report made just before a Stop could land after it: Jellyfin then showed
 * this phone playing again, the server took that for a new start and paused the device the
 * music had just moved to.
 */
object ReportLane {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (report in queue) runCatching { report() }
        }
    }

    fun send(report: suspend () -> Unit) {
        queue.trySend(report)
    }
}
