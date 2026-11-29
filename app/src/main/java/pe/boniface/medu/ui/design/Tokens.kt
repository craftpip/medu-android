package pe.boniface.medu.ui.design

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * MĒDU's spacing scale. Every padding, gap and inset in the UI comes from here, so screens line
 * up with each other (docs/REBUILD-PLAN.md §3.8).
 */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/** The content edge of every screen, sheet and header: text, art and cards start here. */
val Gutter = Space.l

/**
 * An IconButton is 48 dp with its 24 dp icon centred, so 12 dp of it is empty. A row that ends
 * with one uses this end padding, which puts the icon's edge on the [Gutter].
 */
val IconButtonEdge = Gutter - Space.m

/** Standard row heights. */
object RowHeight {
    /** One line: Library links, settings, sheet actions. */
    val single = 56.dp
    /** Art or an icon tile with two lines: tracks, devices, playlists. */
    val media = 64.dp
    /** Numbered album tracks (no art). */
    val compact = 52.dp
}

/** Sizes of the things a row or card starts with. */
object Leading {
    /** A plain icon (Library links, sheet actions). */
    val icon = 24.dp
    /** Track or playlist art in a [RowHeight.media] row. */
    val art = 48.dp
    /** The track number column of an album. */
    val number = 28.dp
}

/** Card sizes for horizontal shelves. */
object Card {
    val shelf = 148.dp
    val artist = 120.dp
    val small = 128.dp
    val smallArtist = 104.dp
    /** Grid cards are at least this wide; the columns share what is left. */
    val minGrid = 156.dp
}

/** Corner radii. */
object Radius {
    val s = 6.dp
    val m = 10.dp
    val l = 14.dp
}

/**
 * The width of a grid card: [columns] cards with [Space.m] between them, inside the [Gutter]s.
 * Pure, so it can be tested.
 */
fun gridCard(maxWidth: Dp, columns: Int = gridColumns(maxWidth)): Dp =
    (maxWidth - Gutter * 2 - Space.m * (columns - 1)) / columns

/** How many grid columns fit [maxWidth], at least two. */
fun gridColumns(maxWidth: Dp): Int =
    ((maxWidth - Gutter * 2 + Space.m) / (Card.minGrid + Space.m)).toInt().coerceAtLeast(2)
