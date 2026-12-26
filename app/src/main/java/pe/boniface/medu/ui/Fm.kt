package pe.boniface.medu.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import pe.boniface.medu.R
import pe.boniface.medu.data.FmStation
import pe.boniface.medu.data.stationColors
import pe.boniface.medu.player.FmUi
import pe.boniface.medu.ui.design.CompactDialNumbers
import pe.boniface.medu.ui.design.DialNumbers
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.Leading
import pe.boniface.medu.ui.design.Radius
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.ui.design.TopBar
import pe.boniface.medu.ui.design.Typo
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/* MĒDU FM, as on the desktop app: the station list, the frequency meter and the live seek bar. */

/** Radio's icon (the stations once called FM). */
private val RadioTower: ImageVector get() = Icons.Rounded.Radio



/** "98.3 · LIVE" under a live seek bar, or "LIVE" for a station with no place on the dial. */
fun liveLabel(mhz: Float): String = if (mhz > 0f) "%.1f · LIVE".format(Locale.US, mhz) else "LIVE"

/** The meter's reading in the artist line: "90.4 MHz · Station", or the frequency alone between stations. */
fun dialLine(reading: Float, station: String): String =
    "%.1f MHz".format(Locale.US, reading) + if (station.isNotEmpty()) " · $station" else ""

// ---------------------------------------------------------------- the FM page

/** Every station this listener can hear, up the dial, with what's on air; tap one to tune in. */
@Composable
fun FmScreen() {
    val a = LocalActions.current
    val fm = a.app.fm
    val available by fm.available.collectAsStateWithLifecycle()
    val stations by fm.stations.collectAsStateWithLifecycle()
    val note by fm.note.collectAsStateWithLifecycle()
    val ui by fm.ui.collectAsStateWithLifecycle()
    // While this phone controls another device, the station that device is tuned to is the live one.
    val remote by a.app.connect.remote.collectAsStateWithLifecycle()
    val liveId = if (remote != null) remote?.fm?.id else ui.liveId
    LaunchedEffect(available) { if (available) fm.load() }
    // The page reloads when the first song on air ends, so it shows what is on now.
    LaunchedEffect(stations) {
        val list = stations ?: return@LaunchedEffect
        val due = list.mapNotNull { s -> s.onAir.firstOrNull()?.let { o -> o.start + (o.seconds * 1000).toLong() - s.serverTime } }.minOrNull()
            ?: return@LaunchedEffect
        delay(due.coerceIn(2_000, 3_600_000))
        fm.load()
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Radio", a.nav::back) {
            if (available) IconButton(onClick = { fm.load() }) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
        }
        Dim("Stations always on air: tune in and hear what everyone else hears, right now.", Modifier.padding(horizontal = Gutter))
        Spacer(Modifier.height(Space.s))
        val list = stations
        when {
            !available -> Message(RadioTower, "This server has no radio stations. They come with an up-to-date MĒDU Server.")
            list == null -> Spinner()
            list.isEmpty() -> Message(RadioTower, note.ifEmpty { "No stations on air yet." })
            else -> LazyVerticalGrid(
                GridCells.Adaptive(156.dp), Modifier.testTag("fm-list"),
                contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = Space.xl + LocalChromePad.current),
                horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                items(list, key = { it.id }) { s ->
                    val live = liveId == s.id
                    FmTile(s, live, live && remote == null && ui.loading, live && (remote?.playing ?: a.app.player.local.isPlaying)) { if (live) a.nowPlaying = true else a.tuneFm(s.id) }
                }
            }
        }
    }
}

/** Home's rows of stations (Radios, Recently Heard Radios): the FM page's tiles, side by side. */
@Composable
fun FmShelf(stations: List<FmStation>) {
    val a = LocalActions.current
    val ui by a.app.fm.ui.collectAsStateWithLifecycle()
    val remote by a.app.connect.remote.collectAsStateWithLifecycle()
    val liveId = if (remote != null) remote?.fm?.id else ui.liveId
    androidx.compose.foundation.lazy.LazyRow(
        Modifier.testTag("fm-shelf"),
        contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        items(stations.size, key = { stations[it].id }) { i ->
            val s = stations[i]
            val live = liveId == s.id
            FmTile(
                s, live, live && remote == null && ui.loading, live && (remote?.playing ?: a.app.player.local.isPlaying),
                Modifier.width(148.dp),
            ) { if (live) a.nowPlaying = true else a.tuneFm(s.id) }
        }
    }
}

/**
 * A station as on the desktop's FM page: the song on air's artwork filling a square, washed in its
 * own colour, the frequency large at the top and the name and what's on air at the bottom; the live
 * one ringed in the accent with LIVE and moving bars.
 */
@Composable
private fun FmTile(s: FmStation, live: Boolean, loading: Boolean, playing: Boolean, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    val now = s.onAir.firstOrNull()?.track
    val art = now?.imageUrl
    val wash = artworkColor(art, dark = true) ?: Color(stationColors(s.id).second)
    val shape = RoundedCornerShape(Radius.l)
    Box(
        modifier.aspectRatio(1f).clip(shape)
            .then(if (live) Modifier.border(2.dp, C.p.accent, shape) else Modifier)
            .background(wash).clickable(onClick = onClick).testTag("fm-${s.id}"),
    ) {
        if (art != null) Cover(art, Modifier.fillMaxSize(), RoundedCornerShape(0.dp), placeholder = RadioTower, background = wash)
        else Icon(RadioTower, null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(48.dp).align(Alignment.Center))
        // The colour wash: light over the picture at the top, deep under the words at the bottom.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to wash.copy(alpha = 0.55f), 0.45f to wash.copy(alpha = 0.35f), 1f to wash.copy(alpha = 0.92f))))
        Row(Modifier.align(Alignment.TopStart).padding(Space.m), verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.frequency.ifBlank { "Radio" }, color = Color.White, style = Typo.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (live) {
                Spacer(Modifier.width(Space.s))
                LiveBadge()
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.name, color = Color.White, style = Typo.titleSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (live && !loading) {
                    Spacer(Modifier.width(Space.s))
                    PlayingBars(playing, Color.White)
                }
            }
            if (now != null) Text(
                if (loading) "Tuning in…" else now.title,
                color = Color.White.copy(alpha = 0.85f), style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (now != null && !loading && now.artist.isNotBlank()) Text(
                now.artist, color = Color.White.copy(alpha = 0.65f), style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** "LIVE" on an accent pill. */
@Composable
fun LiveBadge(modifier: Modifier = Modifier) {
    Text(
        "LIVE", color = C.p.onAccent, style = Typo.labelSmall, maxLines = 1,
        modifier = modifier.clip(CircleShape).background(C.p.accent).padding(horizontal = Space.s - Space.xxs, vertical = 1.dp),
    )
}

/** The queue's card for the station on air: its name, that the station picks what plays, and LIVE. */
@Composable
fun LiveCard(name: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Space.xs).clip(RoundedCornerShape(Radius.m)).background(C.p.accent.copy(alpha = 0.10f))
            .padding(horizontal = Space.m, vertical = Space.s).testTag("live-card"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(RadioTower, null, tint = C.p.accentInk, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(name, color = C.p.text, style = Typo.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Radio · the station picks what plays", color = C.p.textDim, style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LiveBadge()
    }
}

// ---------------------------------------------------------------- the live seek bar

/**
 * The seek bar while a station plays: the whole bar glows, breathing slowly between its own
 * colour and the accent (still while paused); nothing travels along it, which would read as
 * progress. While the station is on its way a light runs along it instead.
 */
@Composable
fun LiveBar(loading: Boolean, moving: Boolean, fill: Color, accent: Color, track: Color, thickness: Dp, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "live")
    val turn by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing), RepeatMode.Restart), label = "breath")
    val run by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing), RepeatMode.Restart), label = "run")
    Canvas(modifier.fillMaxWidth().height(thickness).clip(RoundedCornerShape(thickness / 2)).testTag("live-bar")) {
        if (loading) {
            drawRect(track)
            val w = size.width * 0.3f
            val x = (size.width + w) * run - w
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, accent, Color.Transparent), x, x + w), Offset(x, 0f), Size(w, size.height))
        } else {
            val glow = if (moving) 0.5f + 0.5f * sin(turn * 2f * PI.toFloat()) else 1f
            drawRect(lerp(fill.copy(alpha = 0.45f), accent, 0.35f + 0.65f * glow))
        }
    }
}

// ---------------------------------------------------------------- the frequency meter

/** The needle as drawn: it glides to where it is set, follows the finger exactly while dragged. */
@Stable
class Dial(val shown: Animatable<Float, AnimationVector1D>) {
    var dragging by mutableStateOf(false)
}

@Composable
fun rememberDial(fm: FmUi): Dial {
    val d = remember { Dial(Animatable(fm.needle)) }
    LaunchedEffect(fm.needle, d.dragging) {
        if (d.dragging) d.shown.snapTo(fm.needle) else d.shown.animateTo(fm.needle, tween(800, easing = FastOutSlowInEasing))
    }
    return d
}

/** Where the needle is drawn (MHz): its glide, and while a station is looked for, a hunt about its place. */
@Composable
fun drawnNeedle(dial: Dial, fm: FmUi): Float {
    val sway by animateFloatAsState(if (fm.loading && !dial.dragging) 1f else 0f, tween(500, easing = FastOutSlowInEasing), label = "sway")
    val t = rememberInfiniteTransition(label = "hunt")
    val slow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_300, easing = LinearEasing), RepeatMode.Restart), label = "slow")
    val quick by t.animateFloat(0f, 1f, infiniteRepeatable(tween(470, easing = LinearEasing), RepeatMode.Restart), label = "quick")
    val wobble = sway * (0.45f * sin(slow * 2f * PI.toFloat()) + 0.2f * sin(quick * 2f * PI.toFloat()))
    return (dial.shown.value + wobble).coerceIn(fm.low, fm.high)
}

/** What the meter does when touched. */
class DialActions(val open: () -> Unit, val move: (Float) -> Unit, val drop: (Float) -> Unit, val step: (Int) -> Unit)

/**
 * The frequency meter, in the seek bar's place: a numbered FM scale (87.5 to 108) whose line
 * lies at [lineY], exactly where the seek bar's is, so one turns into the other in place. A fine
 * upright mark stands on the line at each station (there may be dozens), the live one taller and
 * in the accent colour, and a thin red needle with a soft glow. Drag along it or scroll to tune;
 * let go near a station and the needle is pulled onto it.
 */
@Composable
fun FmMeter(
    fm: FmUi, dial: Dial, needle: Float, lineY: Dp, actions: DialActions?, modifier: Modifier = Modifier,
    ink: Color = Color.White, accent: Color = C.p.accent, needleColor: Color = Color(0xFFFF5A47),
    /** The mini player's: in the seek bar's strip, no taller than it; the numbers stand on the line. */
    compact: Boolean = false,
) {
    val measurer = rememberTextMeasurer()
    var width by remember { mutableStateOf(1f) }
    val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 2.dp.toPx() }
    val low = fm.low
    val span = (fm.high - fm.low).coerceAtLeast(1f)
    fun mhzAt(x: Float) = (low + (x - edge) / (width - 2 * edge).coerceAtLeast(1f) * span).coerceIn(low, low + span)
    val enabled = fm.ready && actions != null
    Canvas(
        modifier
            .fillMaxWidth()
            .testTag("fm-meter")
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    dial.dragging = true
                    actions?.move?.invoke(mhzAt(down.position.x))
                    var x = down.position.x
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        x = c.position.x
                        if (!c.pressed) break
                        actions?.move?.invoke(mhzAt(x))
                    }
                    dial.dragging = false
                    actions?.drop?.invoke(mhzAt(x))
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                // A mouse wheel or a touchpad: one notch is a tenth of a MHz.
                var wheel = 0f
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.type != PointerEventType.Scroll) continue
                        val d = ev.changes.first().scrollDelta
                        wheel += if (d.y != 0f) d.y else d.x
                        if (kotlin.math.abs(wheel) >= 0.5f) {
                            actions?.step?.invoke(if (wheel > 0) 1 else -1)
                            wheel = 0f
                        }
                        ev.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        width = size.width
        val alpha = if (fm.ready) 1f else 0.5f
        val scale = size.width - 2 * edge
        fun at(mhz: Float) = edge + (mhz - low) / span * scale
        val line = lineY.toPx()
        // Numbers every 4 MHz on the FM band (88, 92 … 108), further apart on a wider dial.
        val every = if (span > 30f) 8 else 4
        // The scale: a line, a tick every half MHz hanging from it (longer at each whole one,
        // longest at the numbered ones), and the numbers beneath.
        drawRect(ink.copy(alpha = 0.55f * alpha), Offset(edge, line - 0.5.dp.toPx()), Size(scale, 1.dp.toPx()))
        for (i in 0..(span * 2).toInt()) {
            val mhz = low + i * 0.5f
            val whole = kotlin.math.abs(mhz - Math.round(mhz)) < 0.01f
            val numbered = whole && Math.round(mhz) % every == 0
            val h = if (compact) (if (numbered) 4.5f else if (whole) 3f else 1.5f).dp.toPx() else (if (numbered) 9 else if (whole) 6 else 3).dp.toPx()
            drawRect(
                ink.copy(alpha = (if (numbered) 0.75f else if (whole) 0.45f else 0.25f) * alpha),
                Offset(at(mhz) - 0.5.dp.toPx(), line), Size(1.dp.toPx(), h),
            )
        }
        val first = kotlin.math.ceil(low / every).toInt() * every
        var n = first
        while (n <= low + span + 0.01f) {
            if (compact) {
                // Beside its tick, standing on the line, as on a ruler.
                val text = measurer.measure(n.toString(), CompactDialNumbers.copy(color = ink.copy(alpha = 0.55f * alpha)))
                val x = (at(n.toFloat()) + 2.dp.toPx()).coerceAtMost(size.width - text.size.width)
                drawText(text, topLeft = Offset(x, line - 1.dp.toPx() - text.size.height))
            } else {
                val text = measurer.measure(n.toString(), DialNumbers.copy(color = ink.copy(alpha = 0.6f * alpha)))
                val x = (at(n.toFloat()) - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
                drawText(text, topLeft = Offset(x, line + 11.dp.toPx()))
            }
            n += every
        }
        // Stations: a fine mark standing on the line at each, the live one taller and in the accent.
        for (m in fm.marks) {
            val h = (if (m.live) 7 else 5).dp.toPx()
            drawRect(if (m.live) accent else ink.copy(alpha = 0.9f * alpha), Offset(at(m.mhz) - 1.dp.toPx(), line - h), Size(2.dp.toPx(), h))
        }
        // The needle: a thin red line right down the scale, with a soft glow.
        val nx = at(needle)
        val reach = if (compact) size.height else size.height - 2.dp.toPx()
        drawRoundRect(needleColor.copy(alpha = 0.22f), Offset(nx - 3.dp.toPx(), 0f), Size(6.dp.toPx(), reach), CornerRadius(3.dp.toPx()))
        drawRect(needleColor, Offset(nx - 0.75.dp.toPx(), 0f), Size(1.5.dp.toPx(), reach))
    }
}

/**
 * The seek bar's place while FM is live: [bar] (the glowing bar and "98.3 · LIVE"), which turns
 * into the meter in the same place when the listener reaches for the dial, presses Next or
 * Previous, or pauses, and back 2.5 s after the station is playing on the needle.
 */
@Composable
fun LiveOrMeter(
    fm: FmUi, dial: Dial, lineY: Dp, height: Dp, actions: DialActions?, modifier: Modifier = Modifier,
    ink: Color = Color.White, accent: Color = C.p.accent, compact: Boolean = false, bar: @Composable () -> Unit,
) {
    val meter by animateFloatAsState(if (fm.meter) 1f else 0f, tween(600, easing = FastOutSlowInEasing), label = "meter")
    Box(modifier.fillMaxWidth().height(height)) {
        // Touching the bar while live makes it the dial.
        if (meter < 1f) Box(
            Modifier.fillMaxSize().alpha(1f - meter).then(if (actions != null) Modifier.clickable(onClick = actions.open) else Modifier),
        ) { bar() }
        if (meter > 0f) FmMeter(fm, dial, drawnNeedle(dial, fm), lineY, actions.takeIf { fm.meter }, Modifier.fillMaxSize().alpha(meter), ink = ink, accent = accent, compact = compact)
    }
}

/** How far the live label's frequency has got (it counts along when the station changes). */
@Composable
fun animatedMhz(mhz: Float): Float = animateFloatAsState(mhz, tween(420, easing = FastOutSlowInEasing), label = "mhz").value
