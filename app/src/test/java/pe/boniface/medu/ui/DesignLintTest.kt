package pe.boniface.medu.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.IconButtonEdge
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.ui.design.gridCard
import pe.boniface.medu.ui.design.gridColumns
import java.io.File

/** The design system's rules (docs/REBUILD-PLAN.md §3.8), checked over the sources. */
class DesignLintTest {
    private val ui = listOf("src/main/java/pe/boniface/medu/ui", "app/src/main/java/pe/boniface/medu/ui")
        .map(::File).first { it.isDirectory }

    @Test
    fun noRawFontSizesOutsideTheDesignPackage() {
        val offenders = ui.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "design" !in it.relativeTo(ui).invariantSeparatorsPath.split('/') }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, line -> if ("fontSize =" in line) "${f.name}:${i + 1}: ${line.trim()}" else null } }
            .toList()
        assertTrue("Use a Typo role instead:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun anIconButtonAtTheRowEndLinesUpWithTheGutter() {
        // 48 dp button, 24 dp icon: 12 dp of the button is empty, so the icon ends on the gutter.
        assertEquals(Gutter, IconButtonEdge + 12.dp)
    }

    @Test
    fun gridCardsFillTheWidthBetweenTheGutters() {
        val width = 411.dp
        val cols = gridColumns(width)
        assertEquals(2, cols)
        val card = gridCard(width, cols)
        assertEquals(width.value, (Gutter * 2 + card * cols + Space.m * (cols - 1)).value, 0.01f)
        // A tablet gets more columns, never narrower than the minimum.
        assertTrue(gridColumns(800.dp) >= 4)
        assertTrue(gridCard(800.dp) >= 156.dp)
    }
}
