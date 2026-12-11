package pe.boniface.medu.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioTapTest {
    @After fun off() { AudioTap.on = false }

    private fun pcm16(vararg v: Short): ByteBuffer =
        ByteBuffer.allocateDirect(v.size * 2).order(ByteOrder.nativeOrder()).apply { v.forEach { putShort(it) }; flip() }

    @Test fun theSoundPassesUnchangedAndTheTapGetsItInMono() {
        val p = TapProcessor()
        p.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        AudioTap.on = true
        val before = AudioTap.read(FloatArray(1))
        p.queueInput(pcm16(16384, 0, -16384, -16384))
        val out = p.output
        assertEquals(8, out.remaining())
        assertEquals(16384.toShort(), out.order(ByteOrder.nativeOrder()).getShort(0))
        val got = FloatArray(2)
        assertEquals(before + 2, AudioTap.read(got))
        assertEquals(0.25f, got[0], 1e-4f)
        assertEquals(-0.5f, got[1], 1e-4f)
        assertEquals(44_100, AudioTap.rate)
    }

    @Test fun offTheTapTakesNothing() {
        val p = TapProcessor()
        p.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        p.flush()
        AudioTap.on = false
        val before = AudioTap.read(FloatArray(1))
        p.queueInput(pcm16(1000, 2000))
        assertEquals(4, p.output.remaining())
        assertEquals(before, AudioTap.read(FloatArray(1)))
    }
}
