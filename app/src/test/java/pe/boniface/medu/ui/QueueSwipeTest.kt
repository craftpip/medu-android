package pe.boniface.medu.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a drag on a queue row removes it, and when it is left to the list. */
class QueueSwipeTest {
    private val slop = 18f
    private val width = 1000f
    private val fling = 2400f

    @Test fun onlyAClearlySidewaysDragMovesTheRow() {
        assertEquals(SwipeAxis.Undecided, swipeAxis(10f, 5f, slop))
        assertEquals(SwipeAxis.Horizontal, swipeAxis(30f, 5f, slop))
        assertEquals(SwipeAxis.Horizontal, swipeAxis(-30f, 14f, slop))
        // Scrolling, even a little crooked: the list's.
        assertEquals(SwipeAxis.Vertical, swipeAxis(4f, 30f, slop))
        assertEquals(SwipeAxis.Vertical, swipeAxis(20f, 19f, slop))
        // Diagonal (sideways, but not twice as much): not a removal either.
        assertEquals(SwipeAxis.Vertical, swipeAxis(30f, 16f, slop))
    }

    @Test fun itTakesAlmostHalfTheRowOrADeliberateFlick() {
        assertFalse(swipeRemoves(0f, width, 0f, fling))
        assertFalse(swipeRemoves(300f, width, 0f, fling))
        assertTrue(swipeRemoves(450f, width, 0f, fling))
        assertTrue(swipeRemoves(-600f, width, -100f, fling))
        // A fast flick the same way, from a sixth of the way.
        assertTrue(swipeRemoves(200f, width, 3000f, fling))
        // A tiny flick, however fast: springs back.
        assertFalse(swipeRemoves(60f, width, 5000f, fling))
        // Past the line but flung back: springs back.
        assertFalse(swipeRemoves(500f, width, -3000f, fling))
        // Flung the other way from where it is: no.
        assertFalse(swipeRemoves(-200f, width, 3000f, fling))
    }
}
