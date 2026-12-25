package pe.boniface.medu.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pe.boniface.medu.R
import pe.boniface.medu.data.Track
import kotlin.math.abs
import kotlin.math.sign

/** The width of the grip at the end of a queue row; the playing row keeps as much free, so the durations line up. */
val QueueGripWidth: Dp = 36.dp

/**
 * How many places a row dragged [dy] px from its place moves, in a list of rows [height] px
 * high where it is at [at] of 0..[last]: one once it is six tenths of a row away, and one more
 * for each row after that. Having moved, it has to come back a fifth of a row to move back, so a
 * finger resting on the line doesn't flip it to and fro.
 */
fun dragSteps(dy: Float, height: Float, at: Int, last: Int): Int {
    if (height <= 0f || at !in 0..last) return 0
    val steps = ((abs(dy) + 0.4f * height) / height).toInt() * sign(dy).toInt()
    return steps.coerceIn(-at, last - at)
}

/**
 * A song coming up being dragged to another place. While it is dragged the queue is shown in
 * the order kept here ([rows]: each row's key and song); the player is told once, when it is let go.
 */
class QueueDrag(private val list: LazyListState) {
    var rows by mutableStateOf<List<Pair<String, Track>>?>(null)
        private set
    /** The row under the finger. */
    var key by mutableStateOf<String?>(null)
        private set
    /** How far the dragged row is drawn from where the list has it (px). */
    var dy by mutableFloatStateOf(0f)
        private set
    /** The player's own order, as last drawn. */
    var playerKeys by mutableStateOf<List<String>>(emptyList())
    /** Called each time the dragged row changes place. */
    var onStep: () -> Unit = {}
    private var from = -1
    private var began: List<String> = emptyList()
    private var dropped = false

    private val place: Int get() = key?.let { k -> rows?.indexOfFirst { it.first == k } } ?: -1

    fun start(key: String, shown: List<Pair<String, Track>>): Boolean {
        if (rows != null) return false
        from = shown.indexOfFirst { it.first == key }
        if (from < 0) return false
        began = shown.map { it.first }
        rows = shown
        this.key = key
        dy = 0f
        dropped = false
        return true
    }

    fun dragBy(d: Float) {
        if (key == null || dropped) return
        dy += d
        settle()
    }

    /** Moves the dragged row to the place its position now asks for, and keeps it inside the list. */
    private fun settle() {
        val r = rows ?: return
        var at = place
        if (at < 0) return
        val height = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.size?.toFloat() ?: return
        val steps = dragSteps(dy, height, at, r.lastIndex)
        if (steps != 0) {
            rows = r.toMutableList().apply { add(at + steps, removeAt(at)) }
            dy -= steps * height
            at += steps
            onStep()
        }
        if (at == 0) dy = dy.coerceAtLeast(0f)
        if (at == r.lastIndex) dy = dy.coerceAtMost(0f)
    }

    /** The player's queue changed under the drag (the song ended, something was added): leave it as the player has it. */
    fun playerChanged() {
        if (key != null && !dropped && playerKeys != began) cancel()
    }

    fun cancel() {
        key = null
        rows = null
        dy = 0f
    }

    /**
     * Let go: [move] is given the two places among the songs coming up (if it changed place),
     * the row settles into its place, and the order kept here is dropped once the player has it.
     */
    fun drop(scope: CoroutineScope, move: (from: Int, to: Int) -> Unit) {
        if (key == null || dropped) return
        dropped = true
        val to = place
        val moved = to >= 0 && to != from
        if (moved) move(from, to)
        scope.launch {
            animate(dy, 0f, animationSpec = spring(stiffness = Spring.StiffnessMedium)) { v, _ -> dy = v }
            key = null
            if (moved) withTimeoutOrNull(800) { snapshotFlow { playerKeys }.first { it != began } }
            rows = null
        }
    }

    /** While a row is dragged past the top or bottom of what is visible, the list scrolls under it. */
    suspend fun scrollAtEdges(maxStep: Float) {
        while (true) {
            withFrameNanos { }
            val k = key ?: return
            if (dropped) continue
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == k } ?: continue
            val top = item.offset + dy
            val start = info.viewportStartOffset.toFloat()
            val end = (info.viewportEndOffset - info.afterContentPadding).toFloat()
            val over = when {
                top < start -> top - start
                top + item.size > end -> top + item.size - end
                else -> 0f
            }
            if (over == 0f) continue
            val scrolled = list.scrollBy(over.coerceIn(-maxStep, maxStep))
            if (scrolled != 0f && key == k && !dropped) {
                dy += scrolled
                settle()
            }
        }
    }
}

/** The grip at the end of a queue row: dragging it up or down moves the song. */
@Composable
fun QueueGrip(onStart: () -> Unit, onDrag: (Float) -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val start by rememberUpdatedState(onStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onEnd)
    Box(
        modifier.width(QueueGripWidth).fillMaxHeight().testTag("queue-grip")
            .semantics { contentDescription = "Drag to reorder" }
            // A touch on the grip is the grip's: the row under it neither plays nor opens its menu.
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { start() },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                    onDrag = { change, amount -> change.consume(); drag(amount.y) },
                )
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Icon(ImageVector.vectorResource(R.drawable.lucide_grip_vertical), null, tint = C.p.textFaint, modifier = Modifier.size(20.dp))
    }
}
