package pe.boniface.medu.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The same accents as the desktop app. Gray, the default, was added last so saved
 * choices keep their index; the picker shows it first ([AccentOrder]).
 */
val Accents = listOf(
    Color(0xFFF5BD41), Color(0xFFF59A3C), Color(0xFFF0655D), Color(0xFFEE6AA7), Color(0xFFB47EE8),
    Color(0xFF7F86F0), Color(0xFF4F9EF2), Color(0xFF45C1D6), Color(0xFF4FD0A8), Color(0xFF62C96A),
    Color(0xFFA3A3A6),
)
const val DefaultAccent = 10
val AccentOrder = listOf(DefaultAccent) + (0 until DefaultAccent)

@Immutable
data class Palette(
    val dark: Boolean,
    val accent: Color,
    /** Accent for text and icons; darkened on light backgrounds so it stays readable. */
    val accentInk: Color,
    val onAccent: Color,
    val bg: Color,
    val panel: Color,
    val raised: Color,
    val menu: Color,
    /** Outline that lifts menus and sheets off the page. */
    val menuBorder: Color,
    val menuLine: Color,
    val border: Color,
    val track: Color,
    val text: Color,
    val textDim: Color,
    val textFaint: Color,
    val danger: Color,
)

fun palette(dark: Boolean, accent: Color) = if (dark) Palette(
    dark = true,
    accent = accent,
    accentInk = accent,
    onAccent = Color(0xFF2A2112),
    bg = Color(0xFF2A2827),
    panel = Color(0xFF2E2C2B),
    raised = Color(0xFF3B3937),
    menu = Color(0xFF45413F),
    menuBorder = Color(0x45FFFFFF),
    menuLine = Color(0x26FFFFFF),
    border = Color(0x14FFFFFF),
    track = Color(0x24FFFFFF),
    text = Color(0xFFF2F0EE),
    textDim = Color(0xFFAAA6A2),
    textFaint = Color(0xFF7A7672),
    danger = Color(0xFFF0655D),
) else Palette(
    dark = false,
    accent = accent,
    accentInk = lerp(accent, Color.Black, 0.42f),
    onAccent = Color(0xFF2A2112),
    bg = Color(0xFFF6F5F3),
    panel = Color(0xFFF0EEEB),
    raised = Color(0xFFE3E0DC),
    menu = Color(0xFFFFFFFF),
    menuBorder = Color(0x38000000),
    menuLine = Color(0x20000000),
    border = Color(0x14000000),
    track = Color(0x20000000),
    text = Color(0xFF1D1B1A),
    textDim = Color(0xFF6B6763),
    textFaint = Color(0xFF9D9994),
    danger = Color(0xFFD9483F),
)

val LocalPalette = staticCompositionLocalOf { palette(true, Accents[DefaultAccent]) }

object C {
    val p: Palette @Composable get() = LocalPalette.current
}

@Composable
fun MeduTheme(theme: Int, accent: Int, content: @Composable () -> Unit) {
    val dark = when (theme) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val p = palette(dark, Accents[accent.mod(Accents.size)])
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.accent,
        onPrimary = p.onAccent,
        secondary = p.accent,
        background = p.bg,
        onBackground = p.text,
        surface = p.bg,
        onSurface = p.text,
        surfaceVariant = p.raised,
        onSurfaceVariant = p.textDim,
        surfaceContainer = p.panel,
        surfaceContainerLow = p.panel,
        surfaceContainerHigh = p.menu,
        surfaceContainerHighest = p.raised,
        outline = p.border,
        outlineVariant = p.border,
        error = p.danger,
    )
    val type = pe.boniface.medu.ui.design.meduTypography()
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}
