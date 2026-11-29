package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Test

class GrayDefaultTest {
    private fun saved(json: String) = gray(Net.json.decodeFromString<Settings>(json))

    @Test
    fun oldDefaultYellowBecomesGray() = assertEquals(10, saved("""{"accent":0}""").accent)

    @Test
    fun anotherOldPickStays() = assertEquals(6, saved("""{"accent":6}""").accent)

    @Test
    fun yellowPickedAfterTheMoveStays() = assertEquals(0, saved("""{"accent":0,"grayDefault":true}""").accent)

    @Test
    fun movedOnlyOnce() {
        val once = saved("""{"accent":0}""")
        assertEquals(once, gray(once.copy(accent = 0)).copy(accent = 10))
        assertEquals(0, gray(once.copy(accent = 0)).accent)
    }
}
