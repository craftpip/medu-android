package pe.boniface.medu.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Remote commands, sent one at a time in the order they were given (a tap on pause, then next,
 * reaches the device in that order). Only the newest of a burst is worth sending for some
 * commands: one with the same [Op.key] as the last one still waiting replaces it (a dragged
 * volume slider, play/pause tapped three times), so the device never lags behind a backlog.
 * The one being sent is never replaced. Not thread-safe: call it from the [scope]'s thread.
 */
class CommandQueue(private val scope: CoroutineScope) {
    /**
     * A command: [run] sends it; [done] gets its failure, or null once sent; [dropped] runs instead
     * when it never goes out (replaced by a newer one, or [clear]ed). [key] null: never merged.
     */
    class Op(
        val key: String?, val label: String, val run: suspend () -> Unit,
        val dropped: () -> Unit = {}, val done: (Throwable?) -> Unit = {},
    )

    private val waiting = ArrayDeque<Op>()
    private var worker: Job? = null
    /** The command being sent now, if any. */
    var inFlight: Op? = null
        private set

    val size: Int get() = waiting.size + if (inFlight != null) 1 else 0

    fun submit(op: Op) {
        val last = waiting.lastOrNull()
        if (op.key != null && last != null && last.key == op.key) {
            waiting.removeLast()
            last.dropped()
        }
        waiting.addLast(op)
        if (worker?.isActive != true) worker = scope.launch { drain() }
    }

    /** Drop everything not yet sent (a new session, or the followed device changed). */
    fun clear() {
        while (waiting.isNotEmpty()) waiting.removeFirst().dropped()
    }

    private suspend fun drain() {
        while (true) {
            val op = waiting.removeFirstOrNull() ?: break
            inFlight = op
            val failure = try {
                op.run()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                inFlight = null
                throw e
            } catch (e: Throwable) {
                e
            }
            inFlight = null
            op.done(failure)
        }
    }
}
