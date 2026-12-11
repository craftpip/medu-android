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
    @After fun off() { while (AudioTap.on) AudioTap.listen(false) }

    private fun pcm16(vararg v: Short): ByteBuffer =
        ByteBuffer.allocateDirect(v.size * 2).order(ByteOrder.nativeOrder()).apply { v.forEach { putShort(it) }; flip() }

    @Test fun theSoundPassesUnchangedAndTheTapGetsItInMono() {
        val p = TapProcessor()
        p.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        AudioTap.listen(true)
        val before = AudioTap.count
        AudioTap.inputUs = 5_000_000
        p.queueInput(pcm16(16384, 0, -16384, -16384))
        assertEquals(before + 2, AudioTap.count)
        // Heard right up to the end of it (the output says so): the reader gets those two.
        AudioTap.heard(5_000_000 + 2 * 1_000_000L / 44_100 + 1, System.nanoTime())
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
        val before = AudioTap.count
        p.queueInput(pcm16(1000, 2000))
        assertEquals(4, p.output.remaining())
        assertEquals(before, AudioTap.count)
    }

    // ------------------------------------------------------------ what is heard now

    private val n = 2048

    @Test fun thePictureReadsWhatIsHeardNotWhatWasJustDecoded() {
        // 48 kHz; the newest buffer started at sample 100 000, media time 10 s; 4 800 samples since.
        val total = 104_800L
        // The output is at 9.9 s: 0.1 s of sound (4 800 samples) is still on its way.
        val end = AudioTap.heardEnd(total, 100_000, 10_000_000, 48_000, 9_900_000, 0, n)
        assertEquals(95_200L, end)
        // Bluetooth, 0.3 s further behind.
        assertEquals(80_800L, AudioTap.heardEnd(total, 100_000, 10_000_000, 48_000, 9_600_000, 0, n))
    }

    @Test fun theHeardPositionIsCarriedForwardALittle() {
        val total = 200_000L
        // Read 20 ms ago: 960 samples on.
        assertEquals(100_960L, AudioTap.heardEnd(total, 100_000, 10_000_000, 48_000, 10_000_000, 20_000_000, n))
        // Never more than CARRY_MS, however old (paused, or the output stopped saying).
        val most = 100_000L + AudioTap.CARRY_MS * 48
        assertEquals(most, AudioTap.heardEnd(total, 100_000, 10_000_000, 48_000, 10_000_000, 9_000_000_000, n))
    }

    @Test fun neverAheadOfWhatWasWrittenNorOlderThanTheRingHolds() {
        // The output claims to be ahead (just after a seek): the newest samples, no further.
        assertEquals(50_000L, AudioTap.heardEnd(50_000, 40_000, 5_000_000, 48_000, 9_000_000, 0, n))
        // Far behind: the oldest full window the ring still has.
        val total = 1_000_000L
        assertEquals(total - AudioTap.SIZE + n, AudioTap.heardEnd(total, 990_000, 60_000_000, 48_000, 1_000_000, 0, n))
    }

    @Test fun withoutAHeardPositionItStaysAnEstimateBehind() {
        val total = 500_000L
        val back = AudioTap.FALLBACK_MS * 44_100 / 1000
        assertEquals(total - back, AudioTap.heardEnd(total, -1, 0, 44_100, androidx.media3.common.C.TIME_UNSET, 0, n))
        assertEquals(total - back, AudioTap.heardEnd(total, 400_000, 9_000_000, 44_100, androidx.media3.common.C.TIME_UNSET, 0, n))
        // Hardly anything written yet: what there is.
        assertEquals(100L, AudioTap.heardEnd(100, -1, 0, 48_000, androidx.media3.common.C.TIME_UNSET, 0, n))
    }
}
