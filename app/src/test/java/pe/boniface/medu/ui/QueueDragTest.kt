package pe.boniface.medu.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** How far a queue row dragged by its grip moves. */
class QueueDragTest {
    private val h = 100f

    @Test fun aRowMovesOnceItIsMostOfTheWayOverItsNeighbour() {
        assertEquals(0, dragSteps(0f, h, 2, 5))
        assertEquals(0, dragSteps(59f, h, 2, 5))
        assertEquals(1, dragSteps(61f, h, 2, 5))
        assertEquals(-1, dragSteps(-61f, h, 2, 5))
        assertEquals(2, dragSteps(170f, h, 2, 5))
    }

    @Test fun havingMovedItTakesAFifthOfARowToMoveBack() {
        // 61 down moved it one place; it is now drawn 39 above its new place.
        assertEquals(0, dragSteps(-39f, h, 3, 5))
        assertEquals(0, dragSteps(-59f, h, 3, 5))
        assertEquals(-1, dragSteps(-61f, h, 3, 5))
    }

    @Test fun itStaysInsideTheList() {
        assertEquals(0, dragSteps(-500f, h, 0, 5))
        assertEquals(-2, dragSteps(-500f, h, 2, 5))
        assertEquals(3, dragSteps(900f, h, 2, 5))
        assertEquals(0, dragSteps(900f, h, 5, 5))
        assertEquals(0, dragSteps(50f, 0f, 2, 5))
    }
}
