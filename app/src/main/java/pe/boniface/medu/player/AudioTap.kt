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

    private const val SIZE = 8192
    private val ring = FloatArray(SIZE)
    private val written = AtomicLong(0)

    /** Audio thread: one sample in. */
    internal fun put(index: Long, v: Float) {
        ring[(index % SIZE).toInt()] = v
    }

    internal val count: Long get() = written.get()
    internal fun publish(total: Long) = written.lazySet(total)

    /**
     * The newest `out.size` samples into [out] (oldest first). Returns how many have ever been
     * written, so a reader can tell whether anything new came since it last looked.
     */
    fun read(out: FloatArray): Long {
        val total = written.get()
        val n = out.size
        for (i in 0 until n) {
            val at = total - n + i
            out[i] = if (at < 0) 0f else ring[(at % SIZE).toInt()]
        }
        return total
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
