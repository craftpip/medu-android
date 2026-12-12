package pe.boniface.medu.ui.design

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import pe.boniface.medu.ui.C

/**
 * The one list row. Leading content (an icon, art or a number) sits on the [Gutter]; the title
 * and optional subtitle follow after [Space.l] (or [leadingGap]); trailing content ends on the
 * gutter too (pass [endPadding] = [IconButtonEdge] when it ends with an IconButton).
 *
 * The row is exactly [height] tall with or without a one-line subtitle, and grows only for a
 * multi-line one.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    height: Dp = if (subtitle.isNullOrEmpty()) RowHeight.single else RowHeight.media,
    leading: (@Composable () -> Unit)? = null,
    leadingGap: Dp = Space.l,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    endPadding: Dp = Gutter,
    titleColor: Color = C.p.text,
    titleStyle: TextStyle = Typo.bodyLarge,
    subtitleColor: Color = C.p.textDim,
    subtitleLines: Int = 1,
    /** Small marks right after the title (a heart, a download tick). */
    titleMarks: (@Composable RowScope.() -> Unit)? = null,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    /** What a long press does, for TalkBack ("More options"). */
    onLongClickLabel: String? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val click = when {
        onClick == null && onLongClick == null -> Modifier
        onLongClick != null -> Modifier.combinedClickable(
            enabled = enabled, onClick = onClick ?: {}, onLongClickLabel = onLongClickLabel,
            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick() },
        )
        else -> Modifier.clickable(enabled = enabled, onClick = onClick!!)
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .then(click)
            .padding(start = Gutter, end = endPadding, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(leadingGap))
        }
        // Title + one subtitle line (41 dp) fit every row height, so rows in a list are one height
        // whether or not they have a subtitle (UI-SPEC V8). Multi-line notes get breathing room.
        Column(Modifier.weight(1f).then(if (subtitleLines > 1) Modifier.padding(vertical = Space.xs) else Modifier)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, color = titleColor, style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                titleMarks?.invoke(this)
            }
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, color = subtitleColor, style = Typo.bodyMedium, maxLines = subtitleLines, overflow = TextOverflow.Ellipsis)
            }
            supportingContent?.invoke()
        }
        if (trailing != null) {
            Spacer(Modifier.width(Space.s))
            trailing()
        }
    }
}

/** A plain 24 dp icon in a row's leading slot. */
@Composable
fun RowIcon(icon: ImageVector, tint: Color = C.p.textDim) {
    Icon(icon, null, tint = tint, modifier = Modifier.size(Leading.icon))
}

/** The chevron at the end of a row that opens a page. */
@Composable
fun RowChevron() {
    Icon(Icons.Rounded.ChevronRight, null, tint = C.p.textFaint, modifier = Modifier.size(Leading.icon))
}

/**
 * A section header: [Typo.titleMedium] on the [Gutter], [Space.xl] above (pass [first] for the
 * first section under a TopBar) and [Space.s] below. With [onMore] it gets a chevron and opens more.
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, first: Boolean = false, onMore: (() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = if (first) Space.s else Space.xl - Space.xs)
            .then(if (onMore != null) Modifier.clickable(onClick = onMore) else Modifier)
            .heightIn(min = Leading.art)
            .padding(start = Gutter, end = if (trailing != null) IconButtonEdge else Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = C.p.text, style = Typo.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (onMore != null) Icon(Icons.Rounded.ChevronRight, null, tint = C.p.textFaint)
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            trailing()
        }
    }
}

/** A quieter heading inside a section or sheet ("Current device", "Disc 2", "Next Up"). */
@Composable
fun SubHeader(text: String, modifier: Modifier = Modifier, inset: Dp = Gutter) {
    Text(
        text, color = C.p.textDim, style = Typo.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = inset, end = inset, top = Space.m, bottom = Space.xs),
    )
}

/** Explanatory text under a group of rows, on the gutter. */
@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) {
    Text(text, color = C.p.textDim, style = Typo.bodySmall, modifier = modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = Space.xs))
}

/**
 * A page's top bar: 56 dp, the back button's icon (or the title, without one) on the [Gutter],
 * actions ending on the gutter.
 */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(RowHeight.single).padding(end = IconButtonEdge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Box(Modifier.padding(start = IconButtonEdge)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = C.p.text) }
            }
            Spacer(Modifier.width(Space.xs))
        } else Spacer(Modifier.width(Gutter))
        Text(title, color = C.p.text, style = Typo.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

/**
 * Fades what this draws out to transparent at its bottom: fully shown down to [fade] above
 * [inset], gone by [inset] above the bottom edge. An alpha mask rather than a colour laid on top,
 * so it works over any background (the player's art-tinted one). [strength] (0–1) eases it in and
 * out, for a fade only while there is more below.
 */
fun Modifier.fadeBottom(fade: Dp, inset: Dp = Dp(0f), strength: () -> Float = { 1f }): Modifier =
    graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithCache {
            val end = size.height - inset.toPx()
            val start = end - fade.toPx()
            val full = Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = start, endY = end)
            onDrawWithContent {
                drawContent()
                val s = strength().coerceIn(0f, 1f)
                if (s <= 0f) return@onDrawWithContent
                val brush = if (s >= 1f) full else Brush.verticalGradient(0f to Color.Black, 1f to Color.Black.copy(alpha = 1f - s), startY = start, endY = end)
                drawRect(brush, blendMode = BlendMode.DstIn)
            }
        }
        // What is masked gets a layer of its own: scrolling re-records that layer, not the mask's.
        .graphicsLayer()
