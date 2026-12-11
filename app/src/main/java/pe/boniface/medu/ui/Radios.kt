package pe.boniface.medu.ui

import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pe.boniface.medu.data.SavedStation
import pe.boniface.medu.data.stationColors
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.ListRow
import pe.boniface.medu.ui.design.Radius
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.ui.design.Typo

/* Radios, as on the desktop app: coloured blocks (Radio page, Search) and rows (Home). */

private fun gradient(key: String): Brush {
    val (tint, deep) = stationColors(key)
    return Brush.linearGradient(listOf(Color(tint), Color(deep)))
}

/**
 * A radio as a square block: the cover of its first song fills it under a wash of the radio's
 * colours that darkens towards the bottom (just the colours when there is no cover). Radio icon
 * top-left, Play (and × on one you made) top-right, name, kind and tags at the bottom.
 */
@Composable
fun RadioBlock(station: SavedStation, onPlay: () -> Unit, modifier: Modifier = Modifier, onForget: (() -> Unit)? = null) {
    val (tint, deep) = stationColors(station.key)
    Box(
        modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(Radius.l))
            .background(gradient(station.key))
            .clickable(onClick = onPlay)
            .testTag("radio-${station.key}"),
    ) {
        if (station.imageUrl != null) {
            Cover(station.imageUrl, Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), placeholder = MixIcon, background = Color.Transparent)
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color(tint).copy(alpha = 0.25f), Color(deep).copy(alpha = 0.55f), Color(deep).copy(alpha = 0.95f)))
                )
            )
        }
        Icon(MixIcon, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.align(Alignment.TopStart).padding(Space.m).size(16.dp))
        Row(Modifier.align(Alignment.TopEnd).padding(Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
            RoundAction(Icons.Rounded.PlayArrow, "Play", onPlay)
            if (onForget != null) RoundAction(Icons.Rounded.Close, "Remove", onForget)
        }
        Column(Modifier.align(Alignment.BottomStart).padding(Space.m)) {
            Text(station.title, color = Color.White, style = Typo.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(station.subtitle, color = Color.White.copy(alpha = 0.75f), style = Typo.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (station.tags.isNotEmpty()) {
                Spacer(Modifier.height(Space.xs + Space.xxs))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    for (tag in station.tags.take(2)) {
                        Text(
                            tag, color = Color.White, style = Typo.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))
                                .padding(horizontal = Space.s, vertical = Space.xxs),
                        )
                    }
                }
            }
        }
    }
}

/** A small dark round button on a radio block; a 32 dp touch area around a 24 dp circle. */
@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(15.dp))
        }
    }
}

/** Radio blocks side by side, scrolling sideways (Search's Radios). */
@Composable
fun RadioStrip(stations: List<SavedStation>, onPlay: (SavedStation) -> Unit) {
    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        items(stations, key = { it.key }) { s -> RadioBlock(s, { onPlay(s) }, Modifier.width(148.dp)) }
    }
}

/** Radio blocks two (or more, on a wide screen) to a row, for use as one item of a LazyColumn. */
@Composable
fun RadioGrid(stations: List<SavedStation>, onPlay: (SavedStation) -> Unit, onForget: ((SavedStation) -> Unit)? = null) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Gutter)) {
        val cols = maxOf(2, ((maxWidth + Space.m) / (170.dp + Space.m)).toInt())
        Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
            for (row in stations.chunked(cols)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    for (s in row) {
                        RadioBlock(s, { onPlay(s) }, Modifier.weight(1f), onForget?.takeIf { s.mine }?.let { f -> { f(s) } })
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** A radio as a list row: a small gradient square, its name and kind. */
@Composable
fun RadioRow(station: SavedStation, onPlay: () -> Unit, modifier: Modifier = Modifier, endPadding: androidx.compose.ui.unit.Dp = Gutter) {
    ListRow(
        station.title, modifier, subtitle = station.subtitle, endPadding = endPadding, leadingGap = Space.m,
        leading = {
            val shape = if (station.kind == "artist") CircleShape else RoundedCornerShape(Radius.s)
            Box(Modifier.size(48.dp).clip(shape).background(gradient(station.key)), contentAlignment = Alignment.Center) {
                if (station.imageUrl != null) Cover(station.imageUrl, Modifier.size(48.dp), shape = shape, placeholder = MixIcon, background = Color.Transparent)
                else Icon(MixIcon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        },
        onClick = onPlay,
    )
}

/**
 * Home's Recent radios: rows in columns of three, scrolling sideways (as the desktop's For you).
 * Radio names are short, so the columns are narrow and close together: more of them show at once,
 * the next one peeking in at the edge.
 */
@Composable
fun RecentRadios(stations: List<SavedStation>, onPlay: (SavedStation) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val colWidth = if (stations.size > 3) minOf(maxWidth * 0.46f, 200.dp) else maxWidth
        // Each row starts on the gutter and has no end padding, so neighbouring columns sit one gutter apart.
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(end = Gutter)) {
            items(stations.chunked(3)) { col ->
                Column(Modifier.width(colWidth)) {
                    for (s in col) RadioRow(s, { onPlay(s) }, endPadding = 0.dp)
                }
            }
        }
    }
}

/** Mix's icon, the desktop app's (Lucide "radio"). */
val MixIcon: androidx.compose.ui.graphics.vector.ImageVector
    @androidx.compose.runtime.Composable get() = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(pe.boniface.medu.R.drawable.lucide_radio)
