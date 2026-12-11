package pe.boniface.medu.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputVolumeTest {
    @Test fun fullIsUnchangedAndZeroIsSilent() {
        assertEquals(1f, OutputVolume.gainFor(15, 15), 1e-6f)
        assertEquals(0f, OutputVolume.gainFor(0, 15), 0f)
    }

    @Test fun eachStepIsTheSameStepInLoudness() {
        val db = (1..15).map { 20 * kotlin.math.log10(OutputVolume.gainFor(it, 15).toDouble()) }
        val steps = db.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { kotlin.math.abs(it - 40.0 / 15) < 1e-3 })
        assertEquals(-40.0 * 14 / 15, db.first(), 1e-3)
    }
}
