package pe.boniface.medu.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pe.boniface.medu.orbits.Orbits
import pe.boniface.medu.orbits.OrbitsView
import pe.boniface.medu.orbits.Rgb
import pe.boniface.medu.player.FmUi
import pe.boniface.medu.player.PlayerUi
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.Space
import kotlin.math.abs
import kotlin.math.sign

/**
 * Now Playing's Orbits mode (double-tap the cover): the desktop show's Orbits picture fills the
 * player, the controls fade away, and the title and the line under it glide down to the bottom
 * left, over a thin bar and beside a round play button. Double-tap or Back goes back.
 *
 * Everything that moves here is read while drawing ([progress], [swipe] and the measured places),
 * so the transition and a swipe recompose nothing; the player's state reaches it as it always does.
 */
@Stable
class OrbitsMode(private val scope: CoroutineScope) {
    /** Whether the picture is wanted; [progress] follows it. */
    var on by mutableStateOf(false)
        private set
    /** 0 = the usual player, 1 = the picture, linear in time (each part eases its own share). */
    val progress = Animatable(0f)
    /** While anything of it shows (on its way in or out too). */
    val shown: State<Boolean> = derivedStateOf { on || progress.value > 0f }
    /** The title block's sideways slide: a swipe, then the next title coming in. */
    val swipe = Animatable(0f)

    /** Where the title block rests in the player, and where it sits in the picture (in the window). */
    var titleAt by mutableStateOf<Rect?>(null)
    var targetAt by mutableStateOf<Rect?>(null)
    /** The title block's height, for the picture's place for it. */
    var titleHeight by mutableStateOf(0)
    // The seek bar and the play button: where they rest in the player, and where they go in the picture.
    var barAt by mutableStateOf<Rect?>(null)
    var barTargetAt by mutableStateOf<Rect?>(null)
    var playAt by mutableStateOf<Rect?>(null)
    var playTargetAt by mutableStateOf<Rect?>(null)
    /** Where the bar is being dragged to in the picture (0..1), shown by the player's own bar. */
    var seeking by mutableStateOf<Float?>(null)

    fun enter() { if (!on) { on = true; run(1f) } }
    fun exit() { if (on) { on = false; run(0f) } }
    fun toggle() = if (on) exit() else enter()

    private fun run(to: Float) {
        scope.launch {
            val left = abs(to - progress.value)
            progress.animateTo(to, tween((TRANSITION_MS * left).toInt().coerceAtLeast(1), easing = LinearEasing))
        }
    }

    /** How faded out the player's own controls are (0 = all there). */
    fun fade(): Float = FastOutSlowInEasing.transform((progress.value / 0.5f).coerceIn(0f, 1f))
    /** How far the picture and its parts have come in. */
    fun fadeIn(): Float = FastOutSlowInEasing.transform(((progress.value - 0.15f) / 0.6f).coerceIn(0f, 1f))
    /** How far the title has glided: it stays put while the rest fades, then moves. */
    fun glide(): Float = FastOutSlowInEasing.transform(((progress.value - 0.2f) / 0.8f).coerceIn(0f, 1f))
    /** The title block's offset down to its place in the picture, at [glide]. */
    fun titleDy(): Float {
        val from = titleAt ?: return 0f
        val to = targetAt ?: return 0f
        return (to.top - from.top) * glide()
    }

    /**
     * The player's seek bar on its way to the thin bar (and back): its line band (the top
     * [lineHeight] px of the block) lands exactly on the thin bar's box, so the line gets thinner
     * by the same measure. Scaled from the block's top left.
     */
    fun barMotion(layer: androidx.compose.ui.graphics.GraphicsLayerScope, lineHeight: Float) {
        val from = barAt ?: return
        val to = barTargetAt ?: return
        val t = glide()
        val sx = to.width / from.width.coerceAtLeast(1f)
        val sy = to.height / lineHeight.coerceAtLeast(1f)
        layer.transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
        layer.scaleX = 1f + (sx - 1f) * t
        layer.scaleY = 1f + (sy - 1f) * t
        layer.translationX = (to.left - from.left) * t
        layer.translationY = (to.top - from.top) * t
    }

    /** The player's play button on its way to the round one at the bottom right (and back): centre to centre, scaled. */
    fun playMotion(layer: androidx.compose.ui.graphics.GraphicsLayerScope) {
        val from = playAt ?: return
        val to = playTargetAt ?: return
        val t = glide()
        val k = 1f + (to.width / from.width.coerceAtLeast(1f) - 1f) * t
        layer.scaleX = k
        layer.scaleY = k
        layer.translationX = (to.center.x - from.center.x) * t
        layer.translationY = (to.center.y - from.center.y) * t
    }

    companion object {
        const val TRANSITION_MS = 650
    }
}

@Composable
fun rememberOrbitsMode(): OrbitsMode {
    val scope = rememberCoroutineScope()
    return remember { OrbitsMode(scope) }
}

/** The window's rectangle of [c]. */
internal fun windowRect(c: LayoutCoordinates): Rect? =
    if (c.isAttached) Rect(c.positionInWindow(), androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat())) else null

/**
 * A sideways swipe on the title: past a quarter of the width (or flicked) the title slides out,
 * the player goes to the next or previous song (or station: next and previous scan the dial on a
 * live station, as the buttons do), and the new title slides in from the other side once it
 * comes. The track change is asked for at once; only the picture waits for it.
 */
internal suspend fun PointerInputScope.swipeTitle(
    mode: OrbitsMode, scope: CoroutineScope, key: () -> Any?, next: () -> Unit, previous: () -> Unit,
    accept: (Offset) -> Boolean = { true },
) {
    val tracker = VelocityTracker()
    val fling = 700.dp.toPx()
    var active = false
    detectHorizontalDragGestures(
        onDragStart = { at ->
            active = accept(at)
            tracker.resetTracking()
            if (active) scope.launch { mode.swipe.stop() }
        },
        onDragEnd = {
            if (!active) return@detectHorizontalDragGestures
            active = false
            val v = tracker.calculateVelocity().x
            val dx = mode.swipe.value
            val w = size.width.toFloat()
            val dir = when {
                (dx < -w * 0.25f || v < -fling) && v < fling / 2 -> -1f
                (dx > w * 0.25f || v > fling) && v > -fling / 2 -> 1f
                else -> 0f
            }
            scope.launch {
                if (dir == 0f) {
                    mode.swipe.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium), v)
                    return@launch
                }
                val was = key()
                if (dir < 0) next() else previous()
                mode.swipe.animateTo(dir * w, tween(200, easing = FastOutSlowInEasing), v)
                // The new title, when it comes (a slow device or none: the old one comes back).
                withTimeoutOrNull(2_000) { snapshotFlow { key() }.first { it != was } }
                mode.swipe.snapTo(-dir * w * 0.6f)
                mode.swipe.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow))
            }
        },
        onDragCancel = {
            if (active) scope.launch { mode.swipe.animateTo(0f) }
            active = false
        },
    ) { change, d ->
        if (!active) return@detectHorizontalDragGestures
        change.consume()
        tracker.addPosition(change.uptimeMillis, change.position)
        scope.launch { mode.swipe.snapTo(mode.swipe.value + d) }
    }
}

/** The title block's place and motion: put on the box that holds it (measured unmoved), the motion on its content. */
internal fun Modifier.orbitsTitle(mode: OrbitsMode?): Modifier =
    if (mode == null) this else this
        .onGloballyPositioned { c -> windowRect(c)?.let { mode.titleAt = it }; mode.titleHeight = c.size.height }

internal fun Modifier.orbitsTitleMotion(mode: OrbitsMode?): Modifier =
    if (mode == null) this else graphicsLayer {
        translationY = mode.titleDy()
        val s = mode.swipe.value
        translationX = s
        alpha = 1f - (abs(s) / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.9f
    }

/** Swaps in a still picture for the GPU one (screenshot tests: Robolectric has no GPU). */
val LocalOrbitsStill = staticCompositionLocalOf { false }

private fun Color.rgb() = Rgb(red, green, blue)

/** The picture, full-bleed behind the player, fading in with [mode]. */
@Composable
internal fun OrbitsPicture(mode: OrbitsMode, state: PlayerUi, art: ArtInk) {
    val a = LocalActions.current
    val prefs by remember(a.app.store) { a.app.store.settings.map { it.orbits }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(a.app.store.settings.value.orbits)
    val fadeIn = Modifier.fillMaxSize().graphicsLayer { alpha = mode.fadeIn() }
    if (LocalOrbitsStill.current) {
        Box(fadeIn.testTag("np-orbits").drawBehind {
            drawRect(Brush.verticalGradient(listOf(art.bg.value.copy(alpha = 1f).let { lerpBlack(it, 0.7f) }, lerpBlack(art.deep.value, 0.55f))))
            drawCircle(Brush.radialGradient(listOf(art.accent.value.copy(alpha = 0.35f), Color.Transparent), center, size.minDimension * 0.45f), size.minDimension * 0.45f)
        })
        return
    }
    val tones = art.tones
    val accent = pe.boniface.medu.ui.Accents.getOrNull(prefs.color) ?: pe.boniface.medu.ui.Accents[5]
    val settings = Orbits.sceneSettings(prefs, accent.rgb())
    val frame = Orbits.frameNanos(prefs.frameRate)
    AndroidView(
        factory = { OrbitsView(it) },
        modifier = fadeIn.testTag("np-orbits"),
        update = { it.set(state.isPlaying, tones.accent.rgb(), tones.bg.rgb(), tones.deep.rgb(), settings, frame) },
    )
}

private fun lerpBlack(c: Color, k: Float) = Color(c.red * (1 - k), c.green * (1 - k), c.blue * (1 - k), 1f)

/** Dark under the bottom text, so it reads over any picture (between the picture and the player). */
@Composable
internal fun OrbitsShade(mode: OrbitsMode, art: ArtInk) {
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = mode.fadeIn() }.drawBehind {
        val deep = art.deep.value
        drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.55f to Color.Transparent, 1f to lerpBlack(deep, 0.4f).copy(alpha = 0.92f)))
    })
}

/**
 * What the picture keeps, over it (its shade is under the player, [OrbitsShade]): the place the title glides to,
 * a thin bar and a round play button. Its touches (double-tap back, a swipe on the title, the bar,
 * the button) are taken only while the picture is on, so nothing under it is reached by accident.
 */
@Composable
internal fun OrbitsChrome(mode: OrbitsMode, state: PlayerUi, fm: FmUi, station: Boolean, art: ArtInk) {
    val a = LocalActions.current
    val scope = rememberCoroutineScope()
    var here by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val current by rememberUpdatedState(state)
    val currentFm by rememberUpdatedState(fm)
    val density = LocalDensity.current
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { here = it }
            .then(
                if (mode.on) Modifier
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { mode.exit() }) }
                    .pointerInput(Unit) {
                        swipeTitle(
                            mode, scope, key = { current.track?.id to currentFm.liveId }, next = a.player::next, previous = a.player::previousTrack,
                            accept = { at ->
                                val box = mode.targetAt
                                val origin = here?.let(::windowRect)?.topLeft ?: Offset.Zero
                                // The title, not the play button beside it.
                                box != null && at.y + origin.y in box.top - 12f..box.bottom + 12f && at.x + origin.x < box.right - with(density) { 56.dp.toPx() }
                            },
                        )
                    }
                else Modifier,
            ),
    ) {
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().navigationBarsPadding().padding(horizontal = Gutter).padding(bottom = Space.xl)) {
            // Where the title glides to; the play button where the heart was.
            val h = with(density) { mode.titleHeight.toDp() }
            Box(Modifier.fillMaxWidth().height(h).testTag("np-orbits-title").onGloballyPositioned { c -> windowRect(c)?.let { mode.targetAt = it } }) {
                // The player's own play button glides here (see Controls): this is where, and its touch.
                Box(
                    Modifier.align(Alignment.CenterEnd).size(48.dp)
                        .onGloballyPositioned { c -> windowRect(c)?.let { mode.playTargetAt = it } }
                        .clip(CircleShape)
                        .then(if (mode.on) Modifier.clickable { a.player.toggle() } else Modifier).testTag("np-orbits-play"),
                )
            }
            Spacer(Modifier.height(Space.m))
            ThinBar(mode, state, station)
        }
    }
}

/**
 * Where the player's seek bar comes to rest in the picture (it morphs down to here; see Controls),
 * and its touch: dragged or tapped to seek a song. A station's can't be.
 */
@Composable
private fun ThinBar(mode: OrbitsMode, state: PlayerUi, station: Boolean) {
    val a = LocalActions.current
    val dur = state.durationMs
    val canSeek = mode.on && !station && dur > 0
    Box(
        Modifier.fillMaxWidth().height(ThinBarHeight).testTag("np-orbits-bar")
            .onGloballyPositioned { c -> windowRect(c)?.let { mode.barTargetAt = it } }
            .then(
                if (canSeek) Modifier.pointerInput(dur) {
                    fun at(x: Float) = (x / size.width).coerceIn(0f, 1f)
                    detectHorizontalDragGestures(
                        onDragStart = { mode.seeking = at(it.x) },
                        onDragEnd = { mode.seeking?.let { a.player.seekTo((it * dur).toLong()) }; mode.seeking = null },
                        onDragCancel = { mode.seeking = null },
                    ) { change, _ -> change.consume(); mode.seeking = at(change.position.x) }
                }.pointerInput(dur) { detectTapGestures { a.player.seekTo((it.x / size.width * dur).toLong().coerceIn(0, dur)) } }
                else Modifier,
            ),
    )
}

/** The thin bar's box: the player's 28dp bar band lands on it, its 4dp line then about 3dp. */
internal val ThinBarHeight = 20.dp

/** The line under the title in the picture: "artist · album", or the station's name. */
internal fun orbitsLine(state: PlayerUi, fm: FmUi, station: Boolean): String {
    val t = state.track ?: return ""
    if (station && fm.name.isNotBlank()) return fm.name
    return listOf(t.artist, t.album).filter { it.isNotBlank() }.joinToString(" · ")
}
