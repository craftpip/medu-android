package pe.boniface.medu.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Track

class RadioQueueTest {
    private fun t(id: String) = Track(id = id, title = id, artist = "")

    @Test
    fun radioOnThePlayingSongKeepsIt() {
        assertTrue(keepsCurrent("a", "a"))
    }

    @Test
    fun radioOnAnotherSongRestarts() {
        assertFalse(keepsCurrent("a", "b"))
        assertFalse("nothing playing", keepsCurrent(null, "b"))
        assertFalse("cards have no seed", keepsCurrent("a", null))
        assertFalse(keepsCurrent(null, null))
    }

    @Test
    fun upcomingDropsTheCurrentTrack() {
        assertEquals(listOf("b", "c"), upcomingAfter("a", listOf(t("a"), t("b"), t("a"), t("c"))).map { it.id })
        assertEquals(listOf("a", "b"), upcomingAfter(null, listOf(t("a"), t("b"))).map { it.id })
    }
}
