package pe.boniface.medu.ui

import pe.boniface.medu.data.PlaybackSource
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.SubHeader
import pe.boniface.medu.ui.design.ListRow
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
import android.media.AudioManager
import android.media.AudioDeviceInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Job
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import pe.boniface.medu.ui.design.*
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import kotlinx.coroutines.launch
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.TunedStation
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import pe.boniface.medu.ui.design.MiniLiveLabel
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.CompositionLocalProvider
import pe.boniface.medu.R
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import pe.boniface.medu.player.PlayerUi
import pe.boniface.medu.player.FmUi
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Position of the playing track, refreshed while it is on screen. A [State]: read it where it is
 * drawn or shown, so its ticks redraw the bar and times, not the whole player.
 */
@Composable
internal fun rememberPosition(state: PlayerUi): State<Long> {
    val a = LocalActions.current
    val pos = remember { mutableLongStateOf(a.player.position()) }
    LaunchedEffect(state.track?.id, state.isPlaying) {
        pos.longValue = a.player.position()
        while (state.isPlaying) {
            delay(500)
            pos.longValue = a.player.position()
        }
    }
    return pos
}

/** The desktop mini player's icons: Lucide, converted from the desktop's ui/icons into res/drawable/lucide_*.xml. */
private object Lu {
    val shuffle: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_shuffle)
    val previous: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_skip_back)
    val next: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_skip_forward)
    val play: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_play)
    val pause: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_pause)
    val repeat: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_repeat)
    val repeatOne: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_repeat_1)
    val close: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_chevron_down)
    val more: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_ellipsis)
    val heart: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_heart)
    val heartFilled: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_heart_filled)
    val volume: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_volume_2)
    val volumeLow: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_volume_1)
    val devices: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_cast)
    val queue: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_video)
    val speaker: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_speaker)
    val headphones: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_headphones)
    val bluetooth: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_bluetooth)
}

// ---------------------------------------------------------------- swipe for next / previous

/** A player button's press: a short tick you can feel, and a quick press-in you can see. */
class Tap(val source: androidx.compose.foundation.interaction.MutableInteractionSource, val scale: androidx.compose.runtime.State<Float>, val onClick: () -> Unit)

@Composable
fun rememberTap(onClick: () -> Unit): Tap {
    val view = androidx.compose.ui.platform.LocalView.current
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.86f else 1f, spring(dampingRatio = 0.55f, stiffness = 900f), label = "press")
    val click by rememberUpdatedState(onClick)
    return remember(source) {
        Tap(source, scale) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            click()
        }
    }
}

/** Shrinks while pressed; put it before clip and background so the whole button shrinks. */
fun Modifier.pressScale(tap: Tap): Modifier = graphicsLayer { scaleX = tap.scale.value; scaleY = tap.scale.value }

/** The click (with its ripple) that goes with [pressScale]. */
@Composable
fun Modifier.tapClick(tap: Tap): Modifier =
    clickable(interactionSource = tap.source, indication = androidx.compose.foundation.LocalIndication.current, onClick = tap.onClick)

/** An icon button that ticks and presses in. */
@Composable
private fun TapIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tap = rememberTap(onClick)
    IconButton(onClick = tap.onClick, modifier = modifier.pressScale(tap), interactionSource = tap.source, content = content)
}

/** The track [index] steps away from the playing one, following repeat-all around the ends. */
private fun neighbor(state: PlayerUi, step: Int): Track? {
    val q = state.queue
    val i = state.index + step
    return q.getOrNull(i) ?: if (state.repeatMode == Player.REPEAT_MODE_ALL && q.size > 1) q[(i + q.size) % q.size] else null
}

/**
 * The mini player's cover and title, swiped like a pager: they follow the finger, the previous or
 * next track slides in beside them, and a long enough drag or a flick changes the track.
 * Track changes from the buttons or elsewhere slide the same way.
 */
@Composable
private fun MiniTrackPager(
    state: PlayerUi, modifier: Modifier, onNext: () -> Unit, onPrevious: () -> Unit,
    travel: androidx.compose.ui.unit.Dp? = null, clip: Boolean = true, item: @Composable (Track, Boolean) -> Unit,
) {
    val t = state.track ?: return
    val scope = rememberCoroutineScope()
    // The slide offset. Read only while drawing, so it can be moved in the same frame the track changes.
    val offset = remember { mutableFloatStateOf(0f) }
    val motion = remember { arrayOfNulls<Job>(1) }
    fun slide(to: Float, velocity: Float = 0f, spec: AnimationSpec<Float> = spring(stiffness = Spring.StiffnessMediumLow)): Job {
        motion[0]?.cancel()
        return scope.launch { animate(offset.floatValue, to, velocity, spec) { v, _ -> offset.floatValue = v } }.also { motion[0] = it }
    }
    var width by remember { mutableFloatStateOf(1f) }
    // How far one track is from the next: the item's width, or [travel] (a screen width, so neighbours start off screen).
    val stride = travel?.let { with(androidx.compose.ui.platform.LocalDensity.current) { it.toPx() } } ?: width
    // A swipe that slid the item out and waits for the player to change track: +1 next, -1 previous.
    val committed = remember { intArrayOf(0) }
    val prev = neighbor(state, -1)
    val next = neighbor(state, 1)
    val current by rememberUpdatedState(state)
    // What was shown last frame: the track and the ids beside it, to tell which way a change went.
    val shown = remember { arrayOf<Any?>(t.id, prev?.id, next?.id) }
    var arrived by remember { mutableIntStateOf(0) }
    if (shown[0] != t.id) {
        // Done during composition, so no frame ever draws the new track at the old offset.
        val step = when (t.id) {
            shown[2] -> 1
            shown[1] -> -1
            else -> 0
        }
        motion[0]?.cancel()
        if (committed[0] != 0) {
            // The new track was the neighbour that slid into the middle: shift by one width, nothing moves on screen.
            offset.floatValue += committed[0] * stride
            committed[0] = 0
        } else {
            // A button, the notification or another device changed track: slide the new one in from that side.
            offset.floatValue = if (step != 0) step * stride else 0f
        }
        arrived++
    }
    shown[0] = t.id; shown[1] = prev?.id; shown[2] = next?.id
    LaunchedEffect(arrived) {
        if (offset.floatValue != 0f) slide(0f)
    }
    Box(
        modifier
            .then(if (clip) Modifier.clipToBounds() else Modifier)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                val tracker = VelocityTracker()
                val fling = 700.dp.toPx()
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        motion[0]?.cancel()
                        committed[0] = 0
                        dx = offset.floatValue
                    },
                    onDragEnd = {
                        val v = tracker.calculateVelocity().x
                        val s = current
                        val step = when {
                            dx < 0 && (dx < -width * 0.3f || v < -fling) && v < fling / 2 && neighbor(s, 1) != null -> 1
                            dx > 0 && (dx > width * 0.3f || v > fling) && v > -fling / 2 && neighbor(s, -1) != null -> -1
                            else -> 0
                        }
                        if (step == 0) {
                            slide(0f, v, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
                        } else {
                            committed[0] = step
                            // Ask for the track straight away; the slide finishes while the player answers.
                            if (step == 1) onNext() else onPrevious()
                            val out = slide(-step * stride, v, tween(220, easing = FastOutSlowInEasing))
                            scope.launch {
                                out.join()
                                // If the player never answers (offline, or a slow device), settle back.
                                delay(5000)
                                if (committed[0] == step) {
                                    committed[0] = 0
                                    slide(0f)
                                }
                            }
                        }
                    },
                    onDragCancel = { slide(0f) },
                ) { change, d ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val s = current
                    // Nothing that way: give a little, like the end of a list.
                    val free = if (dx + d < 0) neighbor(s, 1) != null else neighbor(s, -1) != null
                    dx = (dx + if (free) d else d * 0.3f).coerceIn(-stride, stride)
                    offset.floatValue = dx
                }
            },
    ) {
        Box(Modifier.graphicsLayer { translationX = offset.floatValue }) { item(t, true) }
        // Neighbours sit just outside the edges (composed ahead so their covers are loaded).
        prev?.let { p -> Box(Modifier.graphicsLayer { translationX = offset.floatValue - stride }) { item(p, false) } }
        next?.let { n -> Box(Modifier.graphicsLayer { translationX = offset.floatValue + stride }) { item(n, false) } }
    }
}

// ---------------------------------------------------------------- mini player

@Composable
fun MiniPlayer(state: PlayerUi, onOpen: () -> Unit) {
    val a = LocalActions.current
    val t = state.track ?: return
    // This phone's station, or the station the device it controls is tuned to, shows live.
    val fm = shownFm(state)
    val position = rememberPosition(state)
    TintedMiniPlayer(
        state, { position.value },
        MiniActions(
            // A station is not a song: no song menu for what is on air.
            open = onOpen, menu = { if (!fm.live && !fm.meter) a.trackMenu = TrackMenu(t) }, toggle = a.player::toggle, next = a.player::next,
            previousTrack = a.player::previousTrack, devices = { a.devices = DevicePick() },
        ),
        // The dial tunes this phone: not while another device is shown.
        fm, dialActions().takeIf { state.remote == null },
    )
}

/**
 * Whether the player shows a station rather than a song: live, the meter up, a station on its way,
 * or a station's song still on (going from one station to the next nothing is live for a moment,
 * and showing a song then would bring in its heart and times, and move the player).
 */
fun isStation(state: PlayerUi, fm: FmUi): Boolean =
    fm.live || fm.meter || state.remote == null && state.resume == null && (fm.tuning || state.onStation)

/**
 * MĒDU FM as the player shows it: this phone's own station (and its dial), the station the device
 * it controls is tuned to (live, without the dial), or nothing (another device's ordinary song,
 * or the account's last state).
 */
@Composable
fun shownFm(state: PlayerUi): FmUi {
    val local = LocalActions.current.app.fm.ui.collectAsStateWithLifecycle().value
    val r = state.remote
    return when {
        r != null -> r.fm?.let(::stationUi) ?: FmUi()
        // The account's last state was a station: shown as the station, and Play tunes in to it.
        state.resume != null -> state.resume.fm?.let(::stationUi) ?: FmUi()
        else -> local
    }
}

/**
 * Another device's station as this phone's own live one looks: "98.3 Midnight FM" in the artist
 * line and "98.3 · LIVE" by the glowing bar ("LIVE" alone when it has no frequency). Never loading
 * and never the meter: the dial is the other device's.
 */
fun stationUi(s: TunedStation): FmUi {
    val f = s.frequency.trim()
    return FmUi(
        liveId = s.id,
        name = if (f.isEmpty()) s.name else "$f ${s.name}",
        mhz = f.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: 0f,
    )
}

/** The meter's touches, to [pe.boniface.medu.player.Fm]. */
@Composable
fun dialActions(): DialActions {
    val fm = LocalActions.current.app.fm
    return remember(fm) { DialActions(open = fm::open, move = fm::move, drop = fm::drop, step = fm::step) }
}

/** [MiniPlayerContent] tinted from the cover like the full player (and the desktop's mini player). */
@Composable
fun TintedMiniPlayer(state: PlayerUi, positionMs: () -> Long, actions: MiniActions, fm: FmUi = FmUi(), dial: DialActions? = null) {
    val art = artInk(state.track?.imageUrl)
    CompositionLocalProvider(LocalPalette provides art.palette) {
        MiniPlayerContent(
            state, positionMs, actions,
            backdrop = { Brush.horizontalGradient(listOf(art.bg.value, art.deep.value)) }, accent = { art.accent.value },
            fm = fm, dialActions = dial,
        )
    }
}

/** While live, the pager has no neighbours to swipe to: Next and Previous scan the dial instead. */
private fun pagerState(state: PlayerUi, fm: FmUi): PlayerUi =
    if (fm.live) state.copy(queue = listOfNotNull(state.track), index = 0) else state

/** The space above and below the mini player's card. */
val MiniMargin = Space.xs + Space.xxs

/**
 * The cover's colours for a backdrop ([bg] → [deep]) and its [accent], gliding from the last
 * cover's; and white ink on it ([palette]), at the new cover's colours. The gliding ones are
 * read only where they are drawn, so a glide redraws the backdrop instead of recomposing
 * everything under the palette every frame.
 */
class ArtInk(val bg: State<Color>, val deep: State<Color>, val accent: State<Color>, val palette: Palette, val tones: ArtTones = ArtTones.Neutral)

/**
 * The player's tint from the cover [imageUrl]: always dark, gliding from one cover's colours to the
 * next. A track without a cover goes back to neutral; while the next cover loads, the last tones stay.
 * Shared by the full player and the mini player, so both change together.
 */
@Composable
fun artInk(imageUrl: String?): ArtInk {
    val neutral = ArtTones.Neutral.copy(accent = C.p.accent)
    var tones by remember { mutableStateOf(neutral) }
    val loaded = artworkTones(imageUrl)
    LaunchedEffect(imageUrl, loaded) {
        // No cover, or one that doesn't load: neutral greys, as on the desktop (never the last song's).
        tones = when {
            imageUrl == null || loaded === ArtTones.Neutral -> neutral
            loaded != null -> loaded
            else -> tones
        }
    }
    val bg = animateColorAsState(tones.bg, tween(800), label = "bg")
    val deep = animateColorAsState(tones.deep, tween(800), label = "deep")
    val accent = animateColorAsState(tones.accent, tween(800), label = "accent")
    val palette = remember(tones) { inkOn(tones.deep, tones.accent) }
    return remember(palette) { ArtInk(bg, deep, accent, palette, tones) }
}

/** White ink on a cover's tint, its accent for highlights; the queue and sheets opened from the player follow it. */
fun inkOn(deep: Color, accent: Color): Palette = palette(true, accent).copy(
    bg = deep, text = Color.White, textDim = Color.White.copy(alpha = 0.66f), textFaint = Color.White.copy(alpha = 0.45f),
    track = Color.White.copy(alpha = 0.16f), border = Color.White.copy(alpha = 0.08f),
)

/** What the mini player does; a plain value so [MiniPlayerContent] renders in tests without the app. */
data class MiniActions(
    val open: () -> Unit = {},
    val menu: () -> Unit = {},
    val toggle: () -> Unit = {},
    val next: () -> Unit = {},
    val previousTrack: () -> Unit = {},
    val devices: () -> Unit = {},
)

/** The music's origin, never the output device or the current song's album. */
fun playerSource(state: PlayerUi, fm: FmUi = FmUi()): PlaybackSource? = when {
    fm.live || fm.meter -> PlaybackSource("Radio", fm.name.ifBlank { fm.station })
    state.remote != null -> state.remote.fm?.let { PlaybackSource("Radio", it.name, it.id) }
    state.resume != null -> state.resume.fm?.let { PlaybackSource("Radio", it.name, it.id) }
    else -> state.source
}

/**
 * The mini player (docs/UI-SPEC.md): a card of fixed height. The art, the buttons and the progress
 * bar never move; the title and second line stay centred on the art. The second line shows
 * the remote destination while following, otherwise the artist or local FM station. [positionMs] is where the song is now.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MiniPlayerContent(
    state: PlayerUi, positionMs: () -> Long, actions: MiniActions,
    /** The tinted backdrop and progress colour, read as they are drawn (they glide between covers). */
    backdrop: (() -> Brush)? = null, accent: (() -> Color)? = null,
    fm: FmUi = FmUi(), dialActions: DialActions? = null,
) {
    val t = state.track ?: return
    var drag by remember { mutableFloatStateOf(0f) }
    val remoteDevice = state.remote?.device
    val dial = rememberDial(fm)
    // While FM is live the station's name stands where the artist's is; the meter's reading while it shows.
    val reading = if (fm.meter) dialLine(drawnNeedle(dial, fm), fm.station) else null
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Gutter, vertical = MiniMargin)
            .clip(RoundedCornerShape(Radius.m))
            .then(if (backdrop != null) Modifier.drawBehind { drawRect(backdrop()) } else Modifier.background(C.p.raised))
            // Tap opens the player; long-press opens the track menu, like a track row.
            .combinedClickable(onClick = actions.open, onLongClick = actions.menu)
            .pointerInput(Unit) {
                // Swipe up opens the player.
                detectVerticalDragGestures(onDragEnd = { if (drag < -40) actions.open(); drag = 0f }) { _, dy -> drag += dy }
            },
    ) {
        Row(Modifier.padding(top = Space.s, end = Space.xs).height(miniBodyHeight()), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                // Every item (the neighbours too) shows title and artist, so nothing swaps when a swipe lands.
                MiniTrackPager(pagerState(state, fm), Modifier.fillMaxSize(), actions.next, actions.previousTrack) { tr, cur ->
                    Row(Modifier.fillMaxSize().padding(start = Space.s), verticalAlignment = Alignment.CenterVertically) {
                        Cover(tr.imageUrl, Modifier.size(Leading.art).then(if (cur) Modifier.testTag("mini-art") else Modifier), RoundedCornerShape(Radius.s), background = C.p.menu)
                        Spacer(Modifier.width(Space.m))
                        // Every pager item uses the same destination line while following.
                        Column(if (cur) Modifier.testTag("mini-text") else Modifier) {
                            MiniTitle(tr.title, Modifier.pointerInput(Unit) {})
                            // Lines that are absent take no room, so the block stays centred on the art.
                            // The artist isn't a link here: a tap anywhere opens the player.
                            val artist = when {
                                !cur || !fm.live && reading == null -> tr.artist
                                else -> reading ?: fm.name
                            }
                            if (remoteDevice != null || artist.isNotBlank()) Spacer(Modifier.height(Space.xxs))
                            if (remoteDevice != null) MiniDestination(
                                remoteDevice,
                                if (cur) Modifier.testTag("mini-device") else Modifier,
                            ) else if (artist.isNotBlank()) MiniArtist(
                                artist, if (cur) Modifier.testTag("mini-artist") else Modifier,
                            )
                        }
                    }
                }
            }
            TapIconButton(onClick = actions.toggle) {
                PlayPauseIcon(state, C.p.text, 24.dp)
            }
            TapIconButton(onClick = actions.next) {
                Icon(Lu.next, "Next", tint = C.p.text, modifier = Modifier.size(24.dp))
            }
        }
        // The progress strip: the same height whatever plays, so a station never makes the mini
        // player taller. Its line sits [MiniBarTop] down; the room above it is the body's margin.
        Box(Modifier.fillMaxWidth().height(MiniStrip).testTag("mini-strip")) {
            if (isStation(state, fm)) {
                // The glowing live bar with "98.3 · LIVE" at its end. The meter and its needle are
                // the full player's: here, between stations, the bar is just empty.
                val mhz = animatedMhz(fm.mhz)
                Row(Modifier.fillMaxWidth().padding(top = MiniBarTop).padding(horizontal = Space.s).height(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (fm.live) LiveBar(fm.loading, state.isPlaying, Color.White.copy(alpha = 0.9f), C.p.accent, C.p.track, 2.dp, Modifier.weight(1f))
                    else Box(Modifier.weight(1f).height(2.dp).clip(RoundedCornerShape(1.dp)).background(C.p.track))
                    if (fm.live) {
                        Spacer(Modifier.width(Space.s))
                        // Centred on the bar's line, in the strip's own room: it adds no height.
                        Text(
                            liveLabel(mhz), color = C.p.textDim, style = MiniLiveLabel, maxLines = 1,
                            modifier = Modifier.wrapContentHeight(unbounded = true).testTag("mini-live"),
                        )
                    }
                }
            } else {
                val dur = state.durationMs
                // Inset under the content, as Spotify draws it, rather than along the card's rounded edge.
                Box(Modifier.padding(top = MiniBarTop).padding(horizontal = Space.s).fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(C.p.track).testTag("mini-progress")) {
                    val still = C.p.accent
                    // Read as it is drawn: the position's ticks redraw this line, nothing else.
                    Box(Modifier.fillMaxSize().drawBehind {
                        val frac = if (dur > 0) (positionMs().toFloat() / dur).coerceIn(0f, 1f) else 0f
                        drawRect(accent?.invoke() ?: still, size = androidx.compose.ui.geometry.Size((size.width * frac).roundToInt().toFloat(), size.height))
                    })
                }
            }
        }
    }
}

/** Where the mini player's bar lies in its strip: below the body's margin. */
private val MiniBarTop = Space.s

/** The mini player's progress strip: the body's margin, the bar, and a little room under it. */
private val MiniStrip = Space.s + 2.dp + Space.xs


@Composable
private fun MiniTitle(text: String, modifier: Modifier = Modifier) = Text(
    text, color = C.p.text, style = Typo.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis,
    modifier = modifier.oneLine(Typo.bodyMedium.copy(fontWeight = FontWeight.SemiBold)),
)

@Composable
private fun MiniArtist(text: String, modifier: Modifier = Modifier) =
    Text(text, color = C.p.textDim, style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.oneLine(Typo.bodySmall))

/** Keep the mini player's existing fixed height while only drawing its title and second line. */
@Composable
private fun miniBodyHeight(): androidx.compose.ui.unit.Dp {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val lines = with(d) { (Typo.bodyMedium.lineHeight.toDp() + Typo.bodySmall.lineHeight.toDp() + Typo.labelMedium.lineHeight.toDp()) }
    return maxOf(Leading.art, lines)
}

/** The remote destination replaces the artist; it never adds a third line. */
@Composable
private fun MiniDestination(device: pe.boniface.medu.data.Device, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Icon(deviceIcon(device), null, tint = C.p.accentInk, modifier = Modifier.size(12.dp))
        Text("Playing on ${device.name}", color = C.p.accentInk,
            style = Typo.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The song's seek bar and times, in their own scope: the position's ticks (twice a second) and a
 * drag recompose only these, not the controls around them.
 */
@Composable
private fun SongSeek(state: PlayerUi, vis: OrbitsMode? = null, fades: Modifier = Modifier) {
    val a = LocalActions.current
    val pos by rememberPosition(state)
    var seeking by remember { mutableStateOf<Float?>(null) }
    val dur = state.durationMs
    // After a release the bar stays where it was let go until playback gets there (the position
    // is only read twice a second), instead of jumping back first. Cleared by a new track.
    var landed by remember(state.track?.id) { mutableStateOf<Float?>(null) }
    LaunchedEffect(landed) {
        if (landed != null) {
            delay(2_000)
            landed = null
        }
    }
    val played = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    landed?.let { if (dur > 0 && abs(it - played) * dur < 1_500) landed = null }
    // Dragged in Orbits (on its thin bar), this bar shows it.
    val frac = seeking ?: vis?.seeking ?: landed ?: played
    Column {
        // As on the desktop: a thin white bar, in the cover's accent while it is dragged.
        SeekBar(frac, fill = Color.White.copy(alpha = 0.9f), activeFill = C.p.accent, onSeek = { seeking = it }, onDone = {
            seeking?.let {
                a.player.seekTo((it * dur).toLong())
                landed = it
            }
            seeking = null
        })
        Row(Modifier.fillMaxWidth().height(LiveTimes).then(fades).padding(top = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime((frac * dur).toLong()), color = C.p.textDim, style = Typo.labelMedium.copy(fontFeatureSettings = "tnum"), modifier = Modifier.weight(1f))
            // An error shows between the times, in their text size, so it never changes the row's height.
            Box(Modifier.weight(1.4f), contentAlignment = Alignment.Center) {
                state.error?.let { Text(it, color = C.p.danger, style = Typo.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
            }
            Text(
                if (state.buffering) "Buffering…" else "-" + formatTime(dur - (frac * dur).toLong()),
                color = C.p.textDim, style = Typo.labelMedium.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End, modifier = Modifier.weight(1f),
            )
        }
    }
}

/** The full player's play icon in the backdrop's deep tone, gliding with it in its own small scope. */
@Composable
private fun GlidingPlayPauseIcon(state: PlayerUi, tint: State<Color>) = PlayPauseIcon(state, tint.value, 28.dp)

@Composable
internal fun PlayPauseIcon(state: PlayerUi, tint: Color, size: androidx.compose.ui.unit.Dp) {
    if (state.buffering && !state.isPlaying) {
        CircularProgressIndicator(color = tint, strokeWidth = 2.5.dp, modifier = Modifier.size(size * 0.7f))
    } else {
        AnimatedContent(state.isPlaying, transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(90)) }, label = "pp") { playing ->
            // No nudge: Lucide's play triangle already sits half a unit right of its box's centre,
            // which balances its weight; an extra offset pushed it visibly off centre.
            Icon(
                if (playing) Lu.pause else Lu.play, if (playing) "Pause" else "Play", tint = tint,
                modifier = Modifier.size(size),
            )
        }
    }
}

// ---------------------------------------------------------------- now playing

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlaying(state: PlayerUi, onClose: () -> Unit) {
    val a = LocalActions.current
    // The player is dark in every theme: white status bar icons while it is open, the theme's after.
    val view = androidx.compose.ui.platform.LocalView.current
    val lightTheme = !C.p.dark
    DisposableEffect(view, lightTheme) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = false
        onDispose { bars?.isAppearanceLightStatusBars = lightTheme }
    }
    val t = state.track ?: return
    var showQueue by remember { mutableStateOf(false) }
    val fm = shownFm(state)
    val dial = rememberDial(fm)
    // On a station (or between stations, with the meter up) what shows is a radio, not a song.
    val station = isStation(state, fm)
    // How far the player is pulled down. It follows the finger exactly; a release closes it from
    // where it is (never springing back up first), or springs it back when it wasn't pulled far enough.
    val dragY = remember { androidx.compose.animation.core.Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    // Another device's state is polled more often while this is open.
    DisposableEffect(Unit) {
        a.player.watchClosely(true)
        onDispose { a.player.watchClosely(false) }
    }
    // Like the desktop mini player: always dark, on a backdrop tinted from the cover's colours.
    val art = artInk(t.imageUrl)
    // Orbits (double-tap the cover); Back leaves it for the player, not the player itself.
    val vis = rememberOrbitsMode()
    androidx.activity.compose.BackHandler(enabled = vis.on) { vis.exit() }
    val orbitsShown by vis.shown
    CompositionLocalProvider(LocalPalette provides art.palette) {
    Box(
        Modifier
            .fillMaxSize()
            // Before the offset: the drag is measured on the screen, not on the moving sheet (which
            // follows the finger, so measured on it the finger would barely seem to move).
            .pointerInput(showQueue, vis.on) {
                if (showQueue || vis.on) return@pointerInput
                val tracker = VelocityTracker()
                val far = 140.dp.toPx()
                val flick = 1_200.dp.toPx()
                detectVerticalDragGestures(
                    onDragStart = { tracker.resetTracking(); dragScope.launch { dragY.stop() } },
                    onDragEnd = {
                        val v = tracker.calculateVelocity().y
                        if (dragY.value > far || v > flick) onClose()
                        else dragScope.launch { dragY.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), v) }
                    },
                    onDragCancel = { dragScope.launch { dragY.animateTo(0f) } },
                ) { change, dy ->
                    tracker.addPosition(change.uptimeMillis, change.position)
                    dragScope.launch { dragY.snapTo((dragY.value + dy).coerceAtLeast(0f)) }
                }
            }
            .offset { IntOffset(0, dragY.value.roundToInt().coerceAtLeast(0)) }
            .drawBehind { drawRect(art.deep.value) }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Box(Modifier.fillMaxSize().drawBehind {
            val bg = art.bg.value
            val deep = art.deep.value
            drawRect(Brush.verticalGradient(0f to bg, 0.55f to lerp(bg, deep, 0.45f), 1f to deep))
        })
        if (orbitsShown) {
            OrbitsPicture(vis, state, art)
            OrbitsShade(vis, art)
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = Gutter)) {
            // Close · "NOW PLAYING / album" centred · More, the icons' edges on the gutter.
            Row(Modifier.fillMaxWidth().height(RowHeight.single).graphicsLayer { alpha = 1f - vis.fade() }, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, Modifier.offset(x = -Space.m)) { Icon(Lu.close, "Close", tint = C.p.text, modifier = Modifier.size(26.dp)) }
                // The album underneath; tapping it opens the album.
                // Room for both lines always (the header never changes height); what's there is centred in it.
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Column(Modifier.graphicsLayer { alpha = 0f }) {
                        Text(" ", style = Typo.labelSmall)
                        Text(" ", style = Typo.labelLarge)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val source = playerSource(state, fm)
                        Text(
                            if (showQueue) "QUEUE" else source?.kind?.uppercase() ?: "NOW PLAYING",
                            color = C.p.textDim, style = Typo.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = if (!showQueue && source != null) Modifier.testTag("np-where") else Modifier,
                        )
                        source?.name?.takeIf { it.isNotBlank() }?.let { name ->
                            val route = source.id?.let { id ->
                                when (source.kind) {
                                    "Album" -> Route.Album(id)
                                    "Playlist" -> Route.Playlist(id)
                                    "Artist" -> Route.Artist(id)
                                    else -> null
                                }
                            }
                            Text(
                                name, color = C.p.text, style = Typo.labelLarge,
                                maxLines = 1, textAlign = TextAlign.Center,
                                modifier = Modifier.fadingMarquee(name, Typo.labelLarge, initialDelayMillis = 2000)
                                    .then(if (route != null) Modifier.clickable { a.nav.go(route); onClose() } else Modifier)
                                    .testTag(if (station) "np-station" else "np-source"),
                            )
                        }
                    }
                }
                // A station has no song menu (nothing of it is added to playlists, liked or opened as an album).
                if (station) Spacer(Modifier.size(48.dp))
                else IconButton(onClick = { a.trackMenu = TrackMenu(t) }, Modifier.offset(x = Space.m)) { Icon(Lu.more, "More", tint = C.p.text) }
            }
            // The cover's soft glow is drawn here, behind the cover and the queue alike: it stays as
            // the queue opens and closes, so the background never changes colour.
            var body by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
            var glowAt by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            val glow = art.accent
            Box(
                Modifier.weight(1f).fillMaxWidth().testTag("np-body")
                    .onGloballyPositioned { body = it }
                    .drawBehind {
                        // A cover not laid out yet has no width, and a gradient of radius 0 crashes Android.
                        glowAt?.takeIf { it.width > 0f }?.let { at ->
                            val r = at.width * 0.85f
                            val g = glow.value.let { it.copy(alpha = it.alpha * (1f - vis.fade())) }
                            drawCircle(Brush.radialGradient(listOf(g.copy(alpha = 0.24f), g.copy(alpha = 0f)), at.center, r), r, at.center)
                        }
                    },
            ) {
                Crossfade(showQueue, modifier = Modifier.fillMaxSize(), animationSpec = tween(250), label = "npq") { q ->
                    if (q) QueueView(state, fm) else Artwork(state, onClose, fm, dial, vis) { cover ->
                        body?.takeIf { it.isAttached && cover.isAttached }?.let { glowAt = it.localBoundingBoxOf(cover, clipBounds = false) }
                    }
                }
            }
            // The bar and the play button glide into Orbits; the rest of the controls fade.
            Controls(state, showQueue, fm, dial, art.deep, vis) {
                showQueue = !showQueue
                // Another device's queue is fetched again on opening if the copy here is old.
                if (showQueue) a.player.queueOpened()
            }
        }
        if (orbitsShown) OrbitsChrome(vis, state, fm, station, art)
    }
    }
}

/** The cover's corner radius, as on the desktop mini player. */
private val CoverRadius = 14.dp

/** Fade only overflowing marquee text; a short title keeps all of its ink. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.fadingMarquee(text: String, style: TextStyle, initialDelayMillis: Int = 1500): Modifier {
    val measurer = rememberTextMeasurer()
    val textWidth = remember(text, style, measurer) {
        measurer.measure(text, style = style, maxLines = 1, softWrap = false).size.width
    }
    val fadeWidth = with(LocalDensity.current) { 12.dp.toPx() }
    return this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (textWidth > size.width + 1f && size.width > 0f) {
                val edge = minOf(0.25f, fadeWidth / size.width)
                drawRect(
                    // Only the end fades: at rest the text starts at the left edge, and its first
                    // letters must keep all their ink.
                    brush = Brush.horizontalGradient(
                        0f to Color.Black, (1f - edge) to Color.Black, 1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        .basicMarquee(initialDelayMillis = initialDelayMillis)
}

/** The heart's touch target beside the left-aligned title and artist. */
private val HeartSlot = 48.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Artwork(state: PlayerUi, onClose: () -> Unit, fm: FmUi = FmUi(), dial: Dial? = null, vis: OrbitsMode? = null, onCover: (androidx.compose.ui.layout.LayoutCoordinates) -> Unit = {}) {
    // On a station (or between stations, with the meter up) what shows is a radio, not a song.
    val station = isStation(state, fm)
    val a = LocalActions.current
    val t = state.track ?: return
    val reading = if (fm.meter && dial != null) dialLine(drawnNeedle(dial, fm), fm.station) else null
    // Laid out like the desktop mini player: the cover is a square that takes the room the lines
    // under it leave, then the title and artist centred under it, then the controls. Height the
    // square can't use goes mostly above it, so the cover, its lines and the controls read as one
    // group instead of the lines floating between them.
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val side = minOf(maxWidth, maxHeight)
            // Spare height splits so the cover has as much room above it (under the header) as below
            // it (down to the title, which is TitleGap further on).
            val spare = maxHeight - side
            val top = minOf(spare, (spare + TitleGap) / 2)
            // Where the cover is: its soft glow is drawn behind the whole body (see NowPlaying).
            Box(Modifier.padding(top = top).size(side).onGloballyPositioned(onCover))
            // Swiped like the mini player: the cover follows the finger, the next or previous one slides in
            // beside it across the whole screen, and a track change from anywhere slides the same way.
            // A tap does nothing (as on the desktop); long-press opens the track menu.
            MiniTrackPager(
                pagerState(state, fm),
                Modifier.padding(top = top).size(side).graphicsLayer {
                    val f = vis?.fade() ?: 0f
                    alpha = 1f - f
                    scaleX = 1f - 0.06f * f
                    scaleY = 1f - 0.06f * f
                },
                a.player::next, a.player::previousTrack,
                travel = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp, clip = false,
            ) { tr, cur ->
                Cover(
                    tr.imageUrl,
                    Modifier.fillMaxSize().shadow(28.dp, RoundedCornerShape(CoverRadius), ambientColor = Color.Black, spotColor = Color.Black)
                        .then(if (cur) Modifier.testTag("np-art") else Modifier).clip(RoundedCornerShape(CoverRadius))
                        // A double-tap brings up Orbits.
                        .combinedClickable(onLongClick = { if (!station) a.trackMenu = TrackMenu(tr) }, onDoubleClick = vis?.let { v -> { v.enter() } }, onClick = {}),
                    RoundedCornerShape(CoverRadius),
                )
            }
        }
        Spacer(Modifier.height(TitleGap))
        // Title and artist share the left gutter; the heart stays centred on their right. In Orbits
        // the block glides down to the bottom left (measured here, moved while drawn), and a swipe
        // on it goes to the next or previous song or station.
        val swipeScope = rememberCoroutineScope()
        val current by rememberUpdatedState(state)
        val currentFm by rememberUpdatedState(fm)
        Box(Modifier.fillMaxWidth().orbitsTitle(vis)) {
        Row(
            Modifier.fillMaxWidth().height(titleBlockHeight()).orbitsTitleMotion(vis).then(
                if (vis != null) Modifier.pointerInput(Unit) {
                    swipeTitle(vis, swipeScope, key = { current.track?.id to currentFm.liveId }, next = a.player::next, previous = a.player::previousTrack)
                } else Modifier,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).testTag("np-title"), horizontalAlignment = Alignment.Start) {
                // Long titles scroll, as under the desktop sidebar artwork.
                val haptic = LocalHapticFeedback.current
                Text(
                    t.title, color = C.p.text, style = Typo.headlineSmall, maxLines = 1, textAlign = TextAlign.Start,
                    modifier = Modifier.oneLine(Typo.headlineSmall).fadingMarquee(t.title, Typo.headlineSmall).pointerInput(t.id) {
                        detectTapGestures(onLongPress = { if (!station) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.trackMenu = TrackMenu(t) } })
                    },
                )
                Spacer(Modifier.height(Space.xs))
                // Tapping the artist opens their page (when the track knows them); long-press opens the menu.
                // In Orbits: "artist · album", or the station's name (its header has gone).
                // Only the switch between the two cross-fades: the line itself (the meter's reading as
                // the dial turns, who is on air) changes the moment it does.
                Crossfade(vis?.on == true, animationSpec = tween(300), label = "np-line") { inOrbits ->
                val line = if (inOrbits) orbitsLine(state, fm, station) else reading ?: t.artist
                Text(
                    // The meter's reading while it shows; on a station, who is on air (the station is named above).
                    line, color = C.p.textDim, style = Typo.bodyLarge, maxLines = 1, textAlign = TextAlign.Start,
                    modifier = Modifier.oneLine(Typo.bodyLarge).fadingMarquee(line, Typo.bodyLarge).testTag("np-artist").then(
                        t.artistId?.takeIf { !fm.live }?.let { id ->
                            Modifier.combinedClickable(onLongClick = { a.trackMenu = TrackMenu(t) }) { a.nav.go(Route.Artist(id)); onClose() }
                        } ?: Modifier.pointerInput(t.id, station) {
                            detectTapGestures(onLongPress = { if (!station) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.trackMenu = TrackMenu(t) } })
                        },
                    ),
                )
                }
            }
            var fav by remember(t.id, t.favorite) { mutableStateOf(t.favorite) }
            val pop by animateFloatAsState(if (fav) 1.15f else 1f, tween(160), label = "fav")
            // No heart on a station: it would like the song on air, and a station isn't its songs.
            if (station) Spacer(Modifier.width(HeartSlot))
            else TapIconButton(
                onClick = { fav = !fav; a.setFavorite(t.id, fav, track = true) },
                Modifier.size(HeartSlot).graphicsLayer { alpha = 1f - (vis?.fade() ?: 0f) }.testTag("np-heart"),
            ) {
                Icon(
                    if (fav) Lu.heartFilled else Lu.heart, "Favorite",
                    tint = if (fav) C.p.danger else C.p.textDim, modifier = Modifier.size(24.dp).scale(pop),
                )
            }
        }
        }
        // The desktop's gap between the lines and the seek bar.
        Spacer(Modifier.height(Space.l))
    }
}

/**
 * How tall one line of [style] is in Latin letters: the height every line of it gets, in any
 * script. A Japanese title (or emoji) comes from a fallback font with taller metrics; without
 * this its line grew, and moved the title block (and Orbits' place for it, and its button).
 */
@Composable
internal fun lineHeight(style: TextStyle): androidx.compose.ui.unit.Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(style, measurer, density) { with(density) { measurer.measure("Hg", style, maxLines = 1).size.height.toDp() } }
}

/** One line of [style], [lineHeight] tall whatever the script, the text centred in it. */
@Composable
internal fun Modifier.oneLine(style: TextStyle): Modifier =
    height(lineHeight(style)).wrapContentHeight(Alignment.CenterVertically, unbounded = true)

/** The title block under the cover (title, the line under it, the heart beside them): one fixed height, also Orbits' place for it. */
@Composable
internal fun titleBlockHeight(): androidx.compose.ui.unit.Dp =
    maxOf(HeartSlot, lineHeight(Typo.headlineSmall) + Space.xs + lineHeight(Typo.bodyLarge))

/** From the cover to its title. */
private val TitleGap = Space.xl

@Composable
private fun Controls(state: PlayerUi, queueOpen: Boolean, fm: FmUi, dial: Dial, deep: State<Color>, vis: OrbitsMode? = null, toggleQueue: () -> Unit) {
    val a = LocalActions.current
    // Fades with Orbits coming in (the bar and the play button move instead).
    val fades = Modifier.graphicsLayer { alpha = 1f - (vis?.fade() ?: 0f) }
    Column(Modifier.testTag("np-controls").padding(bottom = Space.s)) {
        // The bar and the line under it are one fixed height whatever shows there (a song's seek
        // bar and times, a station's live bar, the meter, buffering, an error) and at any text
        // size, so switching between them never moves the title above or the buttons below.
        // In Orbits it morphs down to the thin bar (measured here unmoved, moved while drawn).
        val lineBand = with(LocalDensity.current) { SeekHeight.toPx() }
        Box(
            Modifier.fillMaxWidth().height(BarBlock).testTag("np-bar-block")
                .then(if (vis != null) Modifier.onGloballyPositioned { c -> windowRect(c)?.let { vis.barAt = it } } else Modifier),
        ) {
        Box(Modifier.fillMaxSize().then(if (vis != null) Modifier.graphicsLayer { vis.barMotion(this, lineBand) }.testTag("np-bar-motion") else Modifier)) {
        if (isStation(state, fm)) {
            // While live the whole bar glows, and "98.3 · LIVE" stands in for the times; the meter
            // takes the same place, its line where the bar's is.
            val mhz = animatedMhz(fm.mhz)
            LiveOrMeter(fm, dial, lineY = SeekHeight / 2, height = BarBlock, dialActions().takeIf { state.remote == null }, accent = C.p.accent) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().height(SeekHeight), contentAlignment = Alignment.CenterStart) {
                        if (fm.live) LiveBar(fm.loading, state.isPlaying, Color.White.copy(alpha = 0.9f), C.p.accent, C.p.track, 4.dp)
                    }
                    Row(Modifier.fillMaxWidth().height(LiveTimes).then(fades).padding(top = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f))
                        Box(Modifier.weight(1.4f), contentAlignment = Alignment.Center) {
                            state.error?.let { Text(it, color = C.p.danger, style = Typo.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
                        }
                        Text(
                            if (fm.live) liveLabel(mhz) else "", color = C.p.textDim, style = Typo.labelMedium.copy(fontFeatureSettings = "tnum"),
                            textAlign = TextAlign.End, modifier = Modifier.weight(1f).testTag("np-live"),
                        )
                    }
                }
            }
        } else SongSeek(state, vis, fades)
        }
        }
        // Shuffle · previous · play · next · repeat, spread across the width but kept clear of the
        // screen's edges (the user found them too far out in the corners).
        Row(
            Modifier.fillMaxWidth().padding(top = Space.s).padding(horizontal = Space.l),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A station plays in its own order: shuffle and repeat rest (and say why if tapped).
            Box(fades) { ToggleIcon(Lu.shuffle, "Shuffle", state.shuffle && !fm.live, a.player::toggleShuffle, resting = fm.live) }
            TapIconButton(onClick = a.player::previous, Modifier.size(56.dp).then(fades)) {
                Icon(Lu.previous, "Previous", tint = C.p.text, modifier = Modifier.size(28.dp))
            }
            // A white disc with the icon in the backdrop's deep tone, as on the desktop.
            // In Orbits the same button glides and shrinks to the round one at the bottom right.
            val play = rememberTap(a.player::toggle)
            Box(
                Modifier.size(72.dp)
                    .then(if (vis != null) Modifier.onGloballyPositioned { c -> windowRect(c)?.let { vis.playAt = it } } else Modifier),
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .then(if (vis != null) Modifier.graphicsLayer { vis.playMotion(this) }.testTag("np-play") else Modifier)
                        .pressScale(play).shadow(14.dp, CircleShape).clip(CircleShape).background(Color.White).tapClick(play),
                    contentAlignment = Alignment.Center,
                ) { GlidingPlayPauseIcon(state, deep) }
            }
            TapIconButton(onClick = a.player::next, Modifier.size(56.dp).then(fades)) {
                Icon(Lu.next, "Next", tint = C.p.text, modifier = Modifier.size(28.dp))
            }
            Box(fades) {
                ToggleIcon(
                    if (state.repeatMode == Player.REPEAT_MODE_ONE) Lu.repeatOne else Lu.repeat,
                    "Repeat", state.repeatMode != Player.REPEAT_MODE_OFF && !fm.live, a.player::cycleRepeat, resting = fm.live,
                )
            }
        }
        // Echo sits under the transport buttons here, clear of the artwork; the art gives up the room.
        EchoBanners(Modifier.then(fades).padding(top = Space.xs), inset = 0.dp)
        // Other devices only on a MĒDU Server (one player per account); plain Jellyfin is local only.
        val medu by a.app.medu.collectAsStateWithLifecycle()
        // Keep the old volume row's space so moving its slider into the picker moves nothing here.
        Spacer(Modifier.fillMaxWidth().height(VolumeTop + SeekHeight).testTag("np-volume-space"))
        // One destination link takes two thirds; Queue keeps the remaining third.
        Row(Modifier.fillMaxWidth().then(fades).padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
            DestinationButton(state, medu, Modifier.weight(2f))
            BottomAction(Lu.queue, "Queue", queueOpen, Modifier.weight(1f).testTag("queue-action"), onClick = toggleQueue)
        }
    }
}

/** A single-line player action with a rounded press and selected highlight. */
@Composable
private fun BottomAction(
    icon: ImageVector, label: String, active: Boolean, modifier: Modifier = Modifier,
    description: String = label, onClick: () -> Unit,
) {
    val tap = rememberTap(onClick)
    val tint = if (active) C.p.accentInk else C.p.textDim
    Row(
        modifier.height(64.dp).padding(vertical = Space.xs).pressScale(tap)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (active) C.p.accent.copy(alpha = 0.16f) else Color.Transparent)
            .tapClick(tap).semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Text(label, color = tint, style = Typo.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Outputs music can play on: the phone speaker, Bluetooth, wired and USB headphones, HDMI. */
private fun musicOutputs(am: AudioManager): List<AudioDeviceInfo> {
    val kinds = buildSet {
        addAll(listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_HDMI,
        ))
        if (android.os.Build.VERSION.SDK_INT >= 31) addAll(listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER))
    }
    // One entry per device (a headset can show up as several ports).
    return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in kinds }.distinctBy { it.type to it.productName.toString() }
}

private fun outputName(d: AudioDeviceInfo): String = when (d.type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headphones"
    else -> d.productName?.toString()?.takeIf { it.isNotBlank() } ?: when (d.type) {
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio"
        else -> "Bluetooth"
    }
}

@Composable
private fun outputIcon(d: AudioDeviceInfo?): ImageVector = when (d?.type) {
    null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Lu.speaker
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> Lu.headphones
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> Lu.bluetooth
    else -> Lu.speaker
}

/**
 * Watch local audio devices for both the destination link and the combined picker. A preferred
 * device that disconnects falls back to the system choice.
 */
@Composable
private fun rememberAudioOutputs(): AudioOutputs {
    val a = LocalActions.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val am = remember { context.getSystemService(AudioManager::class.java) }
    var outputs by remember { mutableStateOf(musicOutputs(am)) }
    DisposableEffect(am) {
        val watch = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { outputs = musicOutputs(am) }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                outputs = musicOutputs(am)
                val picked = a.app.preferredOutput.value
                if (picked != null && removed.any { it.id == picked.id }) a.app.setOutput(null)
            }
        }
        am.registerAudioDeviceCallback(watch, null)
        onDispose { am.unregisterAudioDeviceCallback(watch) }
    }
    val picked by a.app.preferredOutput.collectAsStateWithLifecycle()
    // What Android uses unless told otherwise: the newest external output, else the speaker.
    val current = picked?.let { p -> outputs.firstOrNull { it.id == p.id } }
        ?: outputs.lastOrNull { it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    return AudioOutputs(outputs, current)
}

private data class AudioOutputs(val devices: List<AudioDeviceInfo>, val current: AudioDeviceInfo?)

/** The remote device takes precedence over this phone's audio route. */
@Composable
private fun DestinationButton(state: PlayerUi, medu: Boolean, modifier: Modifier = Modifier) {
    val a = LocalActions.current
    val outputs = rememberAudioOutputs()
    val remote = state.remote?.device
    val playerPalette = C.p.let { ink ->
        ink.copy(menu = lerp(ink.bg, Color.White, 0.06f), raised = lerp(ink.bg, Color.White, 0.10f))
    }
    val name = remote?.name ?: outputs.current?.let(::outputName) ?: "This phone"
    var open by remember { mutableStateOf(false) }
    DestinationLink(
        remote?.let(::deviceIcon) ?: outputIcon(outputs.current), name, modifier, active = remote != null,
    ) {
        if (medu) a.devices = DevicePick(includeOutputs = true, palette = playerPalette) else open = true
    }
    if (open) CompositionLocalProvider(LocalPalette provides playerPalette) {
        Sheet({ open = false }) {
            LocalAudioOutputs(active = true) { open = false }
        }
    }
}

/** A quiet text link with an inset, rounded press highlight. */
@Composable
fun DestinationLink(icon: ImageVector, name: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    val tint = if (active) C.p.accentInk else C.p.textDim
    Row(
        modifier.height(64.dp).testTag("playback-destination")
            .padding(end = Space.s, top = Space.xs, bottom = Space.xs)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Playing on $name" }
            .padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Text(name, color = tint, style = Typo.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The local routes also appear inside the combined destination picker. */
@Composable
fun LocalAudioOutputs(active: Boolean, onSelect: () -> Unit) {
    val a = LocalActions.current
    val outputs = rememberAudioOutputs()
    OutputContent(
        outputs.devices, outputs.current?.id.takeIf { active },
        volume = if (active) ({ DestinationVolume() }) else null,
    ) { d ->
        a.app.setOutput(d)
        onSelect()
    }
}

/** What an output is, under its name in the picker. */
private fun outputKind(d: AudioDeviceInfo): String = when (d.type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "This phone"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired"
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
    AudioDeviceInfo.TYPE_HDMI -> "HDMI"
    else -> "Bluetooth"
}

/** The output picker, styled like the Devices sheet: the one in use first, highlighted. */
@Composable
private fun OutputContent(outputs: List<AudioDeviceInfo>, currentId: Int?, volume: (@Composable () -> Unit)? = null, onPick: (AudioDeviceInfo) -> Unit) {
    Text("On this phone", color = C.p.text, style = Typo.titleMedium, modifier = Modifier.padding(horizontal = Gutter, vertical = Space.s))
    val current = outputs.firstOrNull { it.id == currentId }
    val others = outputs.filter { it.id != currentId }
    if (current != null) {
        SubHeader("Playing through")
        OutputRow(current, active = true, volume = volume) { onPick(current) }
    }
    if (others.isNotEmpty()) SubHeader("Switch to")
    for (d in others) OutputRow(d, active = false) { onPick(d) }
    if (others.isEmpty()) Dim(
        "Connect Bluetooth headphones or a speaker to play through them.",
        Modifier.padding(horizontal = Gutter, vertical = Space.m),
    )
    Spacer(Modifier.height(Space.m))
}

@Composable
private fun OutputRow(d: AudioDeviceInfo, active: Boolean, volume: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    ListRow(
        outputName(d),
        height = RowHeight.media,
        subtitle = if (volume == null) outputKind(d) else null,
        supportingContent = volume,
        leading = {
            Box(
                Modifier.size(Leading.art).clip(CircleShape).background(if (active) C.p.accent.copy(alpha = 0.18f) else C.p.raised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(outputIcon(d), null, tint = if (active) C.p.accentInk else C.p.textDim, modifier = Modifier.size(Leading.icon))
            }
        },
        leadingGap = Space.m,
        titleColor = if (active) C.p.accentInk else C.p.text,
        titleStyle = Typo.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        onClick = onClick,
    )
}

/** A destination's slider lives directly under its name in the picker. */
@Composable
internal fun DestinationVolume(remote: pe.boniface.medu.connect.RemoteState? = null) {
    Box(Modifier.testTag("destination-volume")) {
        if (remote != null) RemoteVolume(remote) else LocalVolume()
    }
}

/** The followed device's volume; it moves as the slider is dragged, and with the volume keys. */
@Composable
private fun RemoteVolume(r: pe.boniface.medu.connect.RemoteState) {
    val a = LocalActions.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    VolumeRow(dragging ?: ((r.volume ?: 0) / 100f), onSeek = { dragging = it; a.player.setRemoteVolume((it * 100).roundToInt()) }) {
        dragging?.let { a.player.setRemoteVolume((it * 100).roundToInt()) }
        dragging = null
    }
}

/**
 * This phone's media volume, under the transport buttons as on the desktop mini player. It follows
 * the volume keys and any other change while it is shown.
 */
@Composable
private fun LocalVolume() {
    val out = LocalActions.current.app.output
    val offRoute by out.offRoute.collectAsStateWithLifecycle()
    if (offRoute) {
        // Android's media volume belongs to another output: this one's own volume.
        val level by out.level.collectAsStateWithLifecycle()
        var dragging by remember { mutableStateOf<Float?>(null) }
        fun set(f: Float) = out.set((f * out.steps).roundToInt())
        VolumeRow(dragging ?: (level.toFloat() / out.steps), onSeek = { dragging = it; set(it) }) {
            dragging?.let(::set)
            dragging = null
        }
        return
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val am = remember { context.getSystemService(AudioManager::class.java) }
    val max = remember { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var level by remember { mutableIntStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    DisposableEffect(am) {
        val watch = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { level = am.getStreamVolume(AudioManager.STREAM_MUSIC) }
        }
        context.contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, watch)
        onDispose { context.contentResolver.unregisterContentObserver(watch) }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    fun set(f: Float) {
        level = (f * max).roundToInt().coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    }
    VolumeRow(dragging ?: (level.toFloat() / max), onSeek = { dragging = it; set(it) }) {
        dragging?.let(::set)
        dragging = null
    }
}

/** A volume slider between a quiet and a loud speaker, like the desktop mini player's. */
@Composable
private fun VolumeRow(frac: Float, onSeek: (Float) -> Unit, onDone: () -> Unit) {
    val lineHeight = with(LocalDensity.current) { Typo.bodyMedium.lineHeight.toDp() }
    Row(Modifier.fillMaxWidth().height(lineHeight), verticalAlignment = Alignment.CenterVertically) {
        Icon(Lu.volumeLow, "Volume", tint = C.p.textDim, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            SeekBar(frac, fill = Color.White.copy(alpha = 0.7f), activeFill = C.p.accent, onSeek = onSeek, onDone = onDone)
        }
        Icon(Lu.volume, null, tint = C.p.textDim, modifier = Modifier.size(18.dp))
    }
}

private val VolumeTop = 8.dp

@Composable
private fun ToggleIcon(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit, resting: Boolean = false) {
    val tap = rememberTap(onClick)
    Box(
        Modifier.size(48.dp).pressScale(tap).clip(CircleShape).tapClick(tap).dimmed(resting),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = if (on) C.p.accentInk else C.p.textDim, modifier = Modifier.size(22.dp))
        // On shows with a dot as well as the colour, as on the desktop.
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(4.dp).clip(CircleShape).background(C.p.accentInk))
    }
}

/** The height of a [SeekBar] (and of the remote volume row built on one). */
private val SeekHeight = 28.dp

/** The times row under the seek bar, which the meter's numbers take over while it shows. */
private val LiveTimes = 18.dp

/** The bar and its line of times (or "98.3 · LIVE"): the same height in every state. */
private val BarBlock = SeekHeight + LiveTimes

/** A thin seek bar that thickens while dragged. */
@Composable
private fun SeekBar(frac: Float, onSeek: (Float) -> Unit, onDone: () -> Unit, fill: Color = C.p.accent, activeFill: Color = fill) {
    // The touch handler below lives for the bar's whole life; read the latest callbacks through
    // these, or a drag would still use the first track's length (and seek past a shorter one's end).
    val seekTo by rememberUpdatedState(onSeek)
    val done by rememberUpdatedState(onDone)
    var width by remember { mutableFloatStateOf(1f) }
    var active by remember { mutableStateOf(false) }
    val h by animateFloatAsState(if (active) 7f else 4f, tween(120), label = "seek")
    Box(
        Modifier
            .fillMaxWidth()
            .height(SeekHeight)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: continue
                        down.consume()
                        active = true
                        seekTo((down.position.x / width).coerceIn(0f, 1f))
                        while (true) {
                            val ev = awaitPointerEvent()
                            // Follow the finger that went down, not whichever comes first.
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if (!c.pressed) break
                            seekTo((c.position.x / width).coerceIn(0f, 1f))
                        }
                        active = false
                        done()
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(h.dp).clip(RoundedCornerShape(4.dp)).background(C.p.track)) {
            Box(Modifier.fillMaxWidth(frac).height(h.dp).background(if (active) activeFill else fill))
        }
        if (active) {
            val d = LocalDensity.current
            Box(Modifier.offset { IntOffset((frac * width - with(d) { 8.dp.toPx() }).roundToInt(), 0) }.size(16.dp).clip(CircleShape).background(C.p.text))
        }
    }
}

// ---------------------------------------------------------------- queue

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QueueView(state: PlayerUi, fm: FmUi = FmUi()) {
    val a = LocalActions.current
    // A station live here or on the device shown: what is on air, nothing to reorder.
    if (isStation(state, fm)) return OnAirQueue(state, fm)
    // Spotify style: only the playing track and what comes next; no history.
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    state.remote?.let { r ->
        // The active device's queue, as Spotify shows it; tapping an entry plays from there on that device.
        if (r.liveQueue != null) return RemoteQueue(state, r)
        Column(Modifier.fillMaxSize()) {
            QueueHeading("Now Playing")
            state.track?.let { t -> QueueRow(t, current = true, playing = state.isPlaying, dim = false, onClick = a.player::toggle, onMore = { a.trackMenu = TrackMenu(t) }) }
            // The same header the fetched queue gets, so its arrival only fills in rows (UI-SPEC V6).
            val next = r.queueLength?.let { (it - 1).coerceAtLeast(0) }
            NextUpHeader(if (next == null || next == 0) "Next Up" else "Next Up · $next", onClear = null)
            QueueNote(if (next == 0) "Nothing queued after this track" else "Loading ${r.device.name}'s queue…")
        }
        return
    }
    var removed by remember { mutableStateOf<RemovedSong?>(null) }
    LaunchedEffect(removed) {
        if (removed != null) {
            delay(4_000)
            removed = null
        }
    }
    // Keyed by the song (and which time it comes, should it come twice), not by its place: on
    // Next the rows slide up one, instead of every row being taken for a new one.
    val keys = upcomingKeys(state.upcoming)
    // A song dragged by its grip: the order is kept here until the player has it.
    val drag = remember(list) { QueueDrag(list) }
    val haptic = LocalHapticFeedback.current
    drag.onStep = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    LaunchedEffect(keys) {
        drag.playerKeys = keys
        drag.playerChanged()
    }
    val edgeStep = with(LocalDensity.current) { 14.dp.toPx() }
    LaunchedEffect(drag.key) { if (drag.key != null) drag.scrollAtEdges(edgeStep) }
    val shown = drag.rows ?: keys.zip(state.upcoming)
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().queueFade(list), contentPadding = PaddingValues(bottom = QueueFade)) {
        item { QueueHeading("Now Playing") }
        state.track?.let { t ->
            // One key for whatever is playing: on Next or Previous the row changes in place,
            // instead of the old one fading out over the new one.
            item(key = "now") {
                // With a More button like the rows below, so the durations line up in one column.
                Box(Modifier.animateItem()) { QueueRow(t, current = true, playing = state.isPlaying, dim = false, onClick = a.player::toggle, onMore = { a.trackMenu = TrackMenu(t) }, gripSlot = true) }
            }
        }
        item {
            // An endless radio has no meaningful count, so it says "Mix" instead.
            NextUpHeader(
                when {
                    state.radio -> "Next Up · Mix"
                    state.upcoming.isEmpty() -> "Next Up"
                    else -> "Next Up · ${state.upcoming.size}"
                },
                onClear = if (state.upcoming.isNotEmpty()) a.player::clearUpcoming else null,
            )
        }
        if (state.upcoming.isEmpty() && removed == null) item { QueueNote("Nothing queued after this track") }
        // A song just swiped away leaves Undo in its place for a few seconds.
        val undoAt = removed?.let { (it.fromCurrent - 1).coerceIn(0, shown.size) } ?: shown.size
        fun rows(range: IntRange) = items(range.count(), key = { shown[range.first + it].first }) { k ->
            val i = range.first + k
            val (key, t) = shown[i]
            val index = state.index + 1 + i
            val at by rememberUpdatedState(index)
            val now by rememberUpdatedState(state.index)
            val rowsNow by rememberUpdatedState(shown)
            val dragged = drag.key == key
            SwipeRemoveRow(
                onRemove = {
                    a.player.removeAt(at)
                    removed = RemovedSong(t, at - now)
                },
                // The dragged row follows the finger above the others, which slide out of its way.
                modifier = if (dragged) Modifier.zIndex(1f).graphicsLayer { translationY = drag.dy }
                    .background(C.p.raised, RoundedCornerShape(Radius.m))
                else Modifier.animateItem(),
            ) {
                QueueRow(t, current = false, playing = false, dim = false, onClick = {
                    a.player.jumpTo(index)
                    // The picked song is now playing at the top: go back up to it.
                    scope.launch { list.animateScrollToItem(0) }
                }, onMore = { a.trackMenu = TrackMenu(t, queueIndex = index) }, grip = {
                    QueueGrip(
                        onStart = {
                            // Undo's row would sit in the way; what was removed stays removed.
                            removed = null
                            if (drag.start(key, rowsNow)) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDrag = drag::dragBy,
                        onEnd = {
                            drag.drop(scope) { from, to ->
                                val first = a.player.state.value.index + 1
                                a.player.move(first + from, first + to)
                            }
                        },
                    )
                })
            }
        }
        rows(0 until undoAt)
        removed?.let { r ->
            item(key = "undo") {
                QueueUndo(r.track.title, onUndo = {
                    a.player.insertAt(a.player.state.value.index + r.fromCurrent, r.track)
                    removed = null
                }, Modifier.animateItem())
            }
        }
        rows(undoAt until shown.size)
    }
}

/** A song swiped out of the queue, and how far after the playing one it was (for Undo). */
private class RemovedSong(val track: pe.boniface.medu.data.Track, val fromCurrent: Int)

/**
 * How far the queue fades out above the seek bar. The list ends with as much space, so its last
 * row comes clear of the fade when scrolled to the end.
 */
private val QueueFade = 40.dp

/** The queue's rows fade out at its bottom edge while there is more of it below, instead of being cut off. */
@Composable
private fun Modifier.queueFade(list: androidx.compose.foundation.lazy.LazyListState): Modifier {
    val more by remember(list) { derivedStateOf { list.canScrollForward } }
    val strength by androidx.compose.animation.core.animateFloatAsState(if (more) 1f else 0f, label = "queue fade")
    return fadeBottom(QueueFade) { strength }
}

/** A key for each song coming up that stays the same as the queue moves on. */
internal fun upcomingKeys(tracks: List<pe.boniface.medu.data.Track>): List<String> {
    val seen = HashMap<String, Int>()
    return tracks.map { t -> val n = seen.merge(t.id, 1, Int::plus)!!; "u${t.id}#$n" }
}

/**
 * The queue while an FM station is live: the station on air, then each song coming up once (a
 * station that loops one song would otherwise list it over and over). The station picks what
 * plays, so there is nothing here to reorder, remove or clear.
 */
@Composable
private fun OnAirQueue(state: PlayerUi, fm: FmUi) {
    val a = LocalActions.current
    LazyColumn(Modifier.fillMaxSize().testTag("on-air"), contentPadding = PaddingValues(bottom = 12.dp)) {
        item { QueueHeading("On Air") }
        item { LiveCard(fm.name) }
        // Only what is on air: a station has no queue to look through, and no song menus.
        state.track?.let { t -> item(key = "air-now") { QueueRow(t, current = true, playing = state.isPlaying, dim = false, onClick = a.player::toggle, showDuration = false) } }
        item { QueueNote("The station plays what it plays. Use the dial to change station.") }
    }
}

/** Another device's queue (read-only here; the device itself edits it). */
@Composable
private fun RemoteQueue(state: PlayerUi, r: pe.boniface.medu.connect.RemoteState) {
    val a = LocalActions.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().queueFade(list), contentPadding = PaddingValues(bottom = QueueFade)) {
        item { QueueHeading("Now Playing") }
        state.track?.let { t -> item(key = "rnow") { QueueRow(t, current = true, playing = state.isPlaying, dim = false, onClick = a.player::toggle, onMore = { a.trackMenu = TrackMenu(t) }) } }
        // The same header as here, without Clear (the other device edits its own queue).
        item { NextUpHeader(if (state.upcoming.isEmpty()) "Next Up" else "Next Up · ${state.upcoming.size}", onClear = null) }
        if (state.upcoming.isEmpty()) item { QueueNote("Nothing queued after this track") }
        itemsIndexed(state.upcoming, key = { i, t -> "ru${state.index + 1 + i}-${t.id}" }) { i, t ->
            val index = state.index + 1 + i
            QueueRow(t, current = false, playing = false, dim = false, onClick = {
                a.player.jumpTo(index)
                scope.launch { list.animateScrollToItem(0) }
            }, onMore = { a.trackMenu = TrackMenu(t) })
        }
    }
}

@Composable
private fun QueueHeading(text: String, modifier: Modifier = Modifier) {
    SubHeader(text, modifier, inset = Space.s)
}

/**
 * "Next Up · 12" and Clear on one row: the heading where [QueueHeading]s sit, Clear centred on
 * the same line with its text's right edge on the gutter (its touch area reaches past it). The
 * Clear slot is kept, invisible, when there is nothing to clear, so the list never jumps.
 */
@Composable
private fun NextUpHeader(text: String, onClear: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text, color = C.p.textDim, style = Typo.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = Space.s, end = Space.s),
        )
        Text(
            "Clear", color = C.p.accentInk, style = Typo.labelLarge, maxLines = 1,
            modifier = Modifier.offset(x = ClearPad).graphicsLayer { alpha = if (onClear != null) 1f else 0f }
                .clip(RoundedCornerShape(Radius.m)).clickable(enabled = onClear != null) { onClear?.invoke() }
                .padding(horizontal = ClearPad, vertical = Space.xs),
        )
    }
}

private val ClearPad = 10.dp

/** A quiet line in the queue, inset like the headings and rows. */
@Composable
private fun QueueNote(text: String) = Dim(text, Modifier.padding(horizontal = Space.s, vertical = Space.s))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(t: pe.boniface.medu.data.Track, current: Boolean, playing: Boolean, dim: Boolean, onClick: () -> Unit, onMore: (() -> Unit)? = null, showDuration: Boolean = true, gripSlot: Boolean = false, grip: (@Composable () -> Unit)? = null) {
    val haptic = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(RowHeight.media)
            .clip(RoundedCornerShape(Radius.m))
            .background(if (current) C.p.accent.copy(alpha = 0.14f) else Color.Transparent)
            // No ⋯ button: a long press opens the song's menu.
            .combinedClickable(
                onClick = onClick,
                onLongClickLabel = if (onMore != null) "More options" else null,
                onLongClick = onMore?.let { m -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); m() } },
            )
            .padding(horizontal = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Leading.art).dimmed(dim), contentAlignment = Alignment.Center) {
            Cover(t.imageUrl, Modifier.fillMaxSize(), RoundedCornerShape(Radius.s))
            if (current) Box(Modifier.fillMaxSize().clip(RoundedCornerShape(Radius.s)).background(Color(0x8C000000)), contentAlignment = Alignment.Center) {
                PlayingBars(playing, Color.White)
            }
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f).dimmed(dim)) {
            Text(t.title, color = if (current) C.p.accentInk else C.p.text, style = Typo.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artist, color = C.p.textDim, style = Typo.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showDuration && t.durationMs > 0) Text(formatTime(t.durationMs), color = C.p.textFaint, style = Typo.labelMedium, modifier = Modifier.dimmed(dim).padding(start = Space.s))
        // The grip that reorders the queue; the playing row keeps its width free ([gripSlot]).
        if (grip != null) grip() else if (gripSlot) Spacer(Modifier.width(QueueGripWidth))
    }
}

/** A queue row on its own (screenshot tests). */
@Composable
internal fun QueueRowPreview(t: pe.boniface.medu.data.Track) = QueueRow(t, current = false, playing = false, dim = false, onClick = {}, onMore = {})
