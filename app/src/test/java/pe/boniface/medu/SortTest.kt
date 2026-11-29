package pe.boniface.medu

import org.junit.Assert.assertEquals
import org.junit.Test
import pe.boniface.medu.ui.SortOption
import pe.boniface.medu.ui.SortState
import pe.boniface.medu.ui.pick

class SortTest {
    private val added = SortOption("added", "Date added")
    private val name = SortOption("name", "Name")
    private val default = SortOption("default", "Default", directional = false)

    @Test fun pickingTheChosenOptionFlipsIt() {
        assertEquals(SortState("added", false), SortState("added", true).pick(added))
        assertEquals(SortState("added", true), SortState("added", false).pick(added))
    }

    @Test fun pickingAnotherOptionKeepsTheDirection() {
        assertEquals(SortState("name", true), SortState("added", true).pick(name))
    }

    @Test fun anOptionWithoutDirectionNeverSortsDescending() {
        assertEquals(SortState("default", false), SortState("added", true).pick(default))
        assertEquals(SortState("default", false), SortState("default", false).pick(default))
    }

    @Test fun anOptionWithAStartingDirectionUsesItWhenSwitchedTo() {
        val played = SortOption("played", "Recently played", startsDescending = true)
        val az = SortOption("name", "A–Z", startsDescending = false)
        assertEquals(SortState("played", true), SortState("name", false).pick(played))
        assertEquals(SortState("name", false), SortState("played", true).pick(az))
        assertEquals(SortState("played", false), SortState("played", true).pick(played))
    }
}
