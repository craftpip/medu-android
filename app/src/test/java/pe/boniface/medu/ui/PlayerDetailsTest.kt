package pe.boniface.medu.ui

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pe.boniface.medu.player.describeAudio

class PlayerDetailsTest {
    @Test
    fun audioDescriptions() {
        assertEquals("FLAC · 24-bit · 96 kHz", describeAudio("audio/flac", C.ENCODING_PCM_24BIT, 96_000))
        assertEquals("FLAC · 16-bit · 44.1 kHz", describeAudio("audio/flac", C.ENCODING_PCM_16BIT, 44_100))
        assertEquals("MP3 · 44.1 kHz", describeAudio("audio/mpeg", -1, 44_100))
        assertEquals("AAC · 48 kHz", describeAudio("audio/mp4a-latm", -1, 48_000))
        assertNull(describeAudio(null, -1, 0))
    }

    @Test
    fun dominantColourPrefersTheColourfulPartOverGrey() {
        val red = 0xFFD03030.toInt()
        val grey = 0xFF777777.toInt()
        val pixels = IntArray(100) { if (it < 30) red else grey }
        assertEquals(red, dominantColor(pixels))
        assertEquals(grey, dominantColor(IntArray(100) { grey }))
    }
}
