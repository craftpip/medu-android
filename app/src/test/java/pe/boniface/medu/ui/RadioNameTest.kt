package pe.boniface.medu.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioNameTest {
    @Test fun addsRadioUnlessThereAlready() {
        assertEquals("Rainy evening radio", radioName("Rainy evening"))
        assertEquals("Linkin Park radio", radioName(" Linkin Park "))
        assertEquals("Lo-fi Radio", radioName("Lo-fi Radio"))
    }
}
