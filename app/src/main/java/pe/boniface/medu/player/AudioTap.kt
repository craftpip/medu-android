package pe.boniface.medu.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * The music as it is played, for the Orbits picture: the main player's samples, mixed to mono,
 * kept in a small ring. No permission is needed (it is the app's own audio, not the microphone or
 * the system's). Written on the audio thread without ever waiting; read on the picture's thread.
 * Only filled while the picture is on screen ([on]).
 */
object AudioTap {
    /** Whether anything is listening. Off, the samples only pass through. */
    @Volatile var on = false
        private set
    private val listeners = java.util.concurrent.atomic.AtomicInteger(0)

    /** A picture starts ([start] true) or stops listening; the tap is on while any listens. */
    fun listen(start: Boolean) {
        val n = if (start) listeners.incrementAndGet() else listeners.updateAndGet { maxOf(it - 1, 0) }
        on = n > 0
    }
    /** The rate of the samples in the ring. */
    @Volatile var rate = 48_000
        internal set

    /**
     * About 1.3 s at 96 kHz (2.7 s at 48 kHz): room for the newest spectrum's worth plus the time the
     * sound takes from here to the ear (the output's buffer, and Bluetooth's, can be ~0.5 s).
     */
    const val SIZE = 1 shl 17
    private val ring = FloatArray(SIZE)
    private val written = AtomicLong(0)

    // Where the music is in its own time: the sample index the newest buffer started at, and its
    // media time (µs). Set on the audio thread with each buffer.
    @Volatile private var anchorIndex = -1L
    @Volatile private var anchorUs = 0L
    /** The media time of the next buffer to come in, as the sink was handed it. */
    @Volatile internal var inputUs = C.TIME_UNSET
    // What is heard now: the output's own position (from the audio track's timestamps, which
    // include the route's latency, Bluetooth's too), and when it was read (System.nanoTime).
    @Volatile private var heardUs = C.TIME_UNSET
    @Volatile private var heardAt = 0L

    /** Audio thread: one sample in. */
    internal fun put(index: Long, v: Float) {
        ring[(index and (SIZE - 1).toLong()).toInt()] = v
    }

    internal val count: Long get() = written.get()
    internal fun publish(total: Long) = written.lazySet(total)

    /** Audio thread: the buffer starting at sample [index] is at media time [us]. */
    internal fun anchor(index: Long, us: Long) {
        anchorUs = us
        anchorIndex = index
    }

    /** Playback thread: the output is at media time [us] now. */
    internal fun heard(us: Long, nanos: Long) {
        heardAt = nanos
        heardUs = us
    }

    /** A seek or a new start: what was heard before says nothing about now. */
    internal fun flushed() {
        heardUs = C.TIME_UNSET
        anchorIndex = -1L
    }

    /**
     * The `out.size` samples being heard now into [out] (oldest first): not the newest the tap
     * has, which are still on their way through the output. Returns the index just after them,
     * so a reader can tell whether anything new came since it last looked.
     */
    fun read(out: FloatArray, nowNanos: Long = System.nanoTime()): Long {
        val total = written.get()
        val end = heardEnd(total, anchorIndex, anchorUs, rate, heardUs, nowNanos - heardAt, out.size)
        val n = out.size
        for (i in 0 until n) {
            val at = end - n + i
            out[i] = if (at < 0) 0f else ring[(at and (SIZE - 1).toLong()).toInt()]
        }
        return end
    }

    /** Until the output says where it is: about what a phone's output buffer holds. */
    const val FALLBACK_MS = 200L
    /** A heard position is carried forward by the time since it was read, but not further than this. */
    const val CARRY_MS = 250L

    /**
     * The sample index just after what is heard now. [total] samples were written; the buffer
     * starting at [anchorIndex] has media time [anchorUs]; the output was at [heardUs], [sinceNanos]
     * ago. Kept to what the ring still holds for [n] samples, and never ahead of what was written.
     * Without a heard position (just started, or a seek) it stays [FALLBACK_MS] behind the newest.
     */
    fun heardEnd(total: Long, anchorIndex: Long, anchorUs: Long, rate: Int, heardUs: Long, sinceNanos: Long, n: Int): Long {
        val oldest = maxOf(total - SIZE + n, minOf(total, n.toLong()))
        val end = if (anchorIndex < 0 || heardUs == C.TIME_UNSET || rate <= 0) {
            total - FALLBACK_MS * rate / 1000
        } else {
            val carried = heardUs + (sinceNanos.coerceIn(0L, CARRY_MS * 1_000_000L) / 1_000)
            anchorIndex + (carried - anchorUs) * rate / 1_000_000
        }
        return end.coerceIn(oldest, total)
    }
}

/**
 * A pass-through step in the main player's audio path that copies what goes by into [AudioTap]
 * while it is [AudioTap.on]. The sound itself is never changed or held up.
 */
@UnstableApi
class TapProcessor : BaseAudioProcessor() {
    private var channels = 2
    private var float = false

    override fun onConfigure(input: AudioFormat): AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) return AudioFormat.NOT_SET
        channels = input.channelCount.coerceAtLeast(1)
        float = input.encoding == C.ENCODING_PCM_FLOAT
        AudioTap.rate = input.sampleRate
        return input
    }

    override fun queueInput(input: ByteBuffer) {
        val bytes = input.remaining()
        if (bytes == 0) return
        if (AudioTap.on) copy(input)
        replaceOutputBuffer(bytes).put(input).flip()
    }

    private fun copy(input: ByteBuffer) {
        val b = input.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = channels * if (float) 4 else 2
        val frames = b.remaining() / frameBytes
        var total = AudioTap.count
        // This buffer's media time, for matching what is heard to what was copied.
        val us = AudioTap.inputUs
        if (us != C.TIME_UNSET) AudioTap.anchor(total, us)
        var at = b.position()
        repeat(frames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += if (float) b.getFloat(at) else b.getShort(at) / 32768f
                at += if (float) 4 else 2
            }
            AudioTap.put(total++, sum / channels)
        }
        AudioTap.publish(total)
    }
}

/**
 * The main player's audio output, telling [AudioTap] the media time of each buffer going in and
 * where the output is (what is heard now), so Orbits shows the sound as it is heard, not as it
 * is decoded. Only notes two numbers on the way through; nothing waits.
 */
@UnstableApi
class TapSink(sink: androidx.media3.exoplayer.audio.AudioSink) : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        AudioTap.inputUs = presentationTimeUs
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val us = super.getCurrentPositionUs(sourceEnded)
        if (AudioTap.on && us != androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET) AudioTap.heard(us, System.nanoTime())
        return us
    }

    override fun flush() {
        AudioTap.flushed()
        super.flush()
    }
}
