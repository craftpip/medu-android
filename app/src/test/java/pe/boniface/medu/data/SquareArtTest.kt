package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Test
import pe.boniface.medu.player.centerSquareRect

class SquareArtTest {
    @Test
    fun wideAndTallImagesCropToTheirMiddle() {
        assertEquals(Triple(280, 0, 720), centerSquareRect(1280, 720))
        assertEquals(Triple(0, 100, 400), centerSquareRect(400, 600))
        assertEquals(Triple(0, 0, 500), centerSquareRect(500, 500))
    }
}
