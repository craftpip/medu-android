package pe.boniface.medu.ui.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * MĒDU's type scale, as Material 3 roles. Screens use these roles only (no raw font sizes
 * outside `ui/design/`; DesignLintTest checks):
 * - headlineSmall: album, artist and Now Playing titles, the sign-in welcome
 * - titleLarge: page titles (TopBar)
 * - titleMedium: section headers
 * - titleSmall: sheet and card headings
 * - bodyLarge: row titles
 * - bodyMedium: row subtitles, body text, captions under headers
 * - bodySmall: compact subtitles (mini player, queue), footnotes
 * - labelLarge: buttons, chips, sub-headers
 * - labelMedium: metadata, durations, times
 * - labelSmall: badges
 */
fun meduTypography(): Typography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
)

/** Short for `MaterialTheme.typography`: `style = Typo.bodyLarge`. */
val Typo: Typography
    @Composable @ReadOnlyComposable get() = MaterialTheme.typography

/** The FM meter's scale numbers (88, 92 … 108): small, under the ticks. */
val DialNumbers = TextStyle(fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold)

/** The mini player's meter numbers: small, standing on the scale's line beside their ticks (the meter there is no taller than the seek bar's strip). */
val CompactDialNumbers = TextStyle(
    fontSize = 7.sp, lineHeight = 8.sp, fontWeight = FontWeight.SemiBold,
    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Bottom, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
    ),
)

/** "98.3 · LIVE" at the end of the mini player's bar: small enough to sit on the bar's line without making the strip taller. */
val MiniLiveLabel = TextStyle(
    fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.SemiBold,
    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
    ),
)
