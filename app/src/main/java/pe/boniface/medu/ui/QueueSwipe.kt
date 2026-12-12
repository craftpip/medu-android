package pe.boniface.medu.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pe.boniface.medu.R
import pe.boniface.medu.ui.design.Radius
import pe.boniface.medu.ui.design.RowHeight
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.ui.design.Typo
import kotlin.math.abs
import kotlin.math.sign

/** Which way a drag on a queue row went, once it is clear. */
enum class SwipeAxis { Undecided, Horizontal, Vertical }

/**
 * A drag of [dx], [dy] (px) from the touch: sideways only once it has gone past [slop] sideways
 * and at least twice as far sideways as up or down; up or down (the list scrolls, and the row
 * stays put for the rest of that touch) as soon as it has gone past [slop] any other way.
 */
fun swipeAxis(dx: Float, dy: Float, slop: Float): SwipeAxis = when {
    abs(dx) > slop && abs(dx) > 2f * abs(dy) -> SwipeAxis.Horizontal
    abs(dy) > slop || abs(dx) > slop -> SwipeAxis.Vertical
    else -> SwipeAxis.Undecided
}

/** How far across a row ([width]) a drag must go to remove it. */
const val REMOVE_AT = 0.45f

/**
 * Whether a sideways drag let go at [offset] (px, either way) with [velocity] (px/s) removes the
 * row: past [REMOVE_AT] of the [width], or a fast flick ([fling] px/s) the same way that has
 * gone at least a sixth of the way. Anything less springs back.
 */
fun swipeRemoves(offset: Float, width: Float, velocity: Float, fling: Float): Boolean {
    if (width <= 0f || offset == 0f) return false
    if (abs(offset) >= width * REMOVE_AT) return sign(velocity) != -sign(offset) || abs(velocity) < fling
    return abs(velocity) >= fling && sign(velocity) == sign(offset) && abs(offset) >= width / 6f
}

/**
 * A queue row that a deliberate sideways swipe removes. It slides over a soft red band with
 * "Remove" on the side it uncovers, which deepens (with a light tick) once letting go would
 * remove it; then the row slides away and [onRemove] runs. Up and down is left to the list.
 */
@Composable
fun SwipeRemoveRow(onRemove: () -> Unit, modifier: Modifier = Modifier, previewOffset: Float? = null, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(previewOffset ?: 0f) }
    var width by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    val haptic = LocalHapticFeedback.current
    val remove by rememberUpdatedState(onRemove)
    // Past the point of removing, last frame (to tick once as it is crossed): -1, 0 or 1.
    val past = remember { mutableIntStateOf(0) }
    val trash = ImageVector.vectorResource(R.drawable.lucide_trash_2)
    Box(
        modifier
            .clip(RoundedCornerShape(Radius.m))
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                val fling = 900.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPointerInputChange(down)
                    var dx = 0f
                    var dy = 0f
                    var axis = SwipeAxis.Undecided
                    val pointer = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointer } ?: break
                        if (!change.pressed) {
                            if (axis == SwipeAxis.Horizontal) {
                                val v = tracker.calculateVelocity().x
                                val at = offset.value
                                scope.launch {
                                    if (swipeRemoves(at, width, v, fling)) {
                                        offset.animateTo(sign(at) * width, tween(160, easing = FastOutSlowInEasing), v)
                                        remove()
                                    } else {
                                        offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium), v)
                                    }
                                }
                            }
                            break
                        }
                        tracker.addPointerInputChange(change)
                        val d = change.positionChange()
                        when (axis) {
                            SwipeAxis.Undecided -> {
                                // Another handler (the list scrolling) took it, or it was held
                                // long enough to open the song's menu: hands off.
                                if (change.isConsumed) break
                                if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                                dx += d.x
                                dy += d.y
                                axis = swipeAxis(dx, dy, viewConfiguration.touchSlop)
                                if (axis == SwipeAxis.Vertical) break
                                if (axis == SwipeAxis.Horizontal) {
                                    change.consume()
                                    scope.launch { offset.stop() }
                                }
                            }
                            SwipeAxis.Horizontal -> {
                                change.consume()
                                val next = (offset.value + d.x).coerceIn(-width, width)
                                scope.launch { offset.snapTo(next) }
                                val now = if (abs(next) >= width * REMOVE_AT) sign(next).toInt() else 0
                                if (now != 0 && now != past.intValue) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                past.intValue = now
                            }
                            SwipeAxis.Vertical -> break
                        }
                    }
                }
            },
    ) {
        // The band under the row, only while it is moved (resting rows stay clear over the player's tint).
        val danger = C.p.danger
        Box(
            Modifier.matchParentSize().drawBehind {
                val o = offset.value
                if (o == 0f) return@drawBehind
                val k = (abs(o) / (width * REMOVE_AT)).coerceIn(0f, 1f)
                drawRect(danger.copy(alpha = if (k >= 1f) 0.5f else 0.1f + 0.15f * k))
            },
        ) {
            Row(
                Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(horizontal = Space.l)
                    .graphicsLayer { alpha = (abs(offset.value) / (width * REMOVE_AT)).coerceIn(0f, 1f) },
                horizontalArrangement = Arrangement.spacedBy(Space.s, if (offset.value >= 0f) Alignment.Start else Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(trash, null, tint = C.p.text, modifier = Modifier.size(20.dp))
                Text("Remove", color = C.p.text, style = Typo.labelLarge)
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset.value }) { content() }
    }
}

/** Where a removed song was put back by Undo, kept for a few seconds in its place in the queue. */
@Composable
fun QueueUndo(title: String, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(RowHeight.single).padding(vertical = Space.xs)
            .clip(RoundedCornerShape(Radius.m)).background(C.p.text.copy(alpha = 0.06f))
            .padding(start = Space.m).testTag("queue-undo"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Removed “$title”", color = C.p.textDim, style = Typo.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Space.s))
        Box(Modifier.clip(RoundedCornerShape(Radius.s)).clickable(onClick = onUndo).padding(horizontal = Space.m, vertical = Space.s)) {
            Text("Undo", color = C.p.accentInk, style = Typo.labelLarge.copy(fontWeight = FontWeight.SemiBold))
        }
    }
}
