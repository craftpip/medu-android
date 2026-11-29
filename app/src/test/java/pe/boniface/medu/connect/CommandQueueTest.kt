package pe.boniface.medu.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandQueueTest {
    /** Commands that wait for the test to let each one finish. */
    private class Device {
        val sent = ArrayList<String>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        fun op(label: String, key: String? = null, fail: Boolean = false, log: MutableList<String>? = null) = CommandQueue.Op(
            key, label,
            run = {
                sent += label
                val g = CompletableDeferred<Unit>()
                gates.addLast(g)
                g.await()
                if (fail) error("$label failed")
            },
            dropped = { log?.add("dropped $label") },
            done = { e -> log?.add(if (e == null) "done $label" else "failed $label") },
        )
        fun finish() = gates.removeFirst().complete(Unit)
    }

    @Test
    fun commandsGoOutOneAtATimeInOrder() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        q.submit(d.op("pause"))
        q.submit(d.op("next"))
        q.submit(d.op("seek"))
        runCurrent()
        // Only the first is in flight.
        assertEquals(listOf("pause"), d.sent)
        assertEquals(3, q.size)
        d.finish(); runCurrent()
        assertEquals(listOf("pause", "next"), d.sent)
        d.finish(); runCurrent()
        d.finish(); runCurrent()
        assertEquals(listOf("pause", "next", "seek"), d.sent)
        assertEquals(0, q.size)
        assertNull(q.inFlight)
    }

    @Test
    fun aVolumeBurstSendsTheFirstAndTheLast() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        val log = ArrayList<String>()
        q.submit(d.op("volume 10", key = "pc/volume", log = log))
        runCurrent()
        // A dragged slider: each new value replaces the one still waiting.
        for (v in listOf(20, 30, 40, 50)) q.submit(d.op("volume $v", key = "pc/volume", log = log))
        assertEquals(listOf("volume 10"), d.sent)
        assertEquals(2, q.size)
        d.finish(); runCurrent()
        d.finish(); runCurrent()
        assertEquals(listOf("volume 10", "volume 50"), d.sent)
        assertEquals(listOf("dropped volume 20", "dropped volume 30", "dropped volume 40", "done volume 10", "done volume 50"), log)
    }

    @Test
    fun onlyTheLastWaitingCommandIsMerged() = runTest {
        // volume, next, volume: the second volume is for after the skip, so all three go out.
        val q = CommandQueue(this)
        val d = Device()
        q.submit(d.op("pause"))
        q.submit(d.op("volume 10", key = "pc/volume"))
        q.submit(d.op("next"))
        q.submit(d.op("volume 20", key = "pc/volume"))
        repeat(4) { runCurrent(); d.finish() }
        runCurrent()
        assertEquals(listOf("pause", "volume 10", "next", "volume 20"), d.sent)
    }

    @Test
    fun threeFastTapsEndOnTheLast() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        q.submit(d.op("pause", key = "pc/playstate"))
        runCurrent()
        q.submit(d.op("resume", key = "pc/playstate"))
        q.submit(d.op("pause", key = "pc/playstate"))
        repeat(2) { runCurrent(); d.finish() }
        runCurrent()
        // The one in flight is never replaced; the waiting resume became the final pause.
        assertEquals(listOf("pause", "pause"), d.sent)
    }

    @Test
    fun differentKeysAreNotMerged() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        q.submit(d.op("pause"))
        q.submit(d.op("pc volume", key = "pc/volume"))
        q.submit(d.op("laptop volume", key = "laptop/volume"))
        repeat(3) { runCurrent(); d.finish() }
        runCurrent()
        assertEquals(listOf("pause", "pc volume", "laptop volume"), d.sent)
    }

    @Test
    fun aFailureIsReportedAndTheRestStillGoOut() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        val log = ArrayList<String>()
        q.submit(d.op("shuffle", fail = true, log = log))
        q.submit(d.op("next", log = log))
        repeat(2) { runCurrent(); d.finish() }
        runCurrent()
        assertEquals(listOf("failed shuffle", "done next"), log)
    }

    @Test
    fun clearDropsWhatIsWaiting() = runTest {
        val q = CommandQueue(this)
        val d = Device()
        val log = ArrayList<String>()
        q.submit(d.op("a", log = log))
        q.submit(d.op("b", log = log))
        q.submit(d.op("c", log = log))
        runCurrent()
        q.clear()
        d.finish(); runCurrent()
        assertEquals(listOf("a"), d.sent)
        assertEquals(listOf("dropped b", "dropped c", "done a"), log)
        // It keeps working afterwards.
        q.submit(d.op("d", log = log))
        runCurrent(); d.finish(); runCurrent()
        assertEquals(listOf("a", "d"), d.sent)
    }
}
