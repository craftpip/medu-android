package pe.boniface.medu.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioNameTest {
    @Test fun addsRadioUnlessThereAlready() {
        assertEquals("Rainy evening mix", radioName("Rainy evening"))
        assertEquals("Linkin Park mix", radioName(" Linkin Park "))
        assertEquals("Lo-fi Mix", radioName("Lo-fi Mix"))
    }
}
