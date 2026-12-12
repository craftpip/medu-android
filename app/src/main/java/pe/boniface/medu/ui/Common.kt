package pe.boniface.medu.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import coil.compose.AsyncImage
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import pe.boniface.medu.player.SquareCrop
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.aspectRatio
import kotlinx.coroutines.delay
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind
import pe.boniface.medu.data.Track
import pe.boniface.medu.ui.design.Card
import pe.boniface.medu.ui.design.Gutter
import pe.boniface.medu.ui.design.IconButtonEdge
import pe.boniface.medu.ui.design.Leading
import pe.boniface.medu.ui.design.ListRow
import pe.boniface.medu.ui.design.Radius
import pe.boniface.medu.ui.design.RowHeight
import pe.boniface.medu.ui.design.Space
import pe.boniface.medu.ui.design.Typo

// ---------------------------------------------------------------- loading

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Failed(val message: String) : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
}

/**
 * Load [key] once and remember it across navigation (until the server or library changes).
 * Returns the state and a function that reloads it.
 */
@Composable
fun <T> load(key: String, fetch: suspend () -> T): Pair<Load<T>, () -> Unit> {
    @Suppress("UNCHECKED_CAST")
    val cached = Memo.get(key) as T?
    var state by remember(key) { mutableStateOf<Load<T>>(if (cached != null) Load.Ready(cached) else Load.Loading) }
    var attempt by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, attempt) {
        if (attempt == 0 && cached != null) return@LaunchedEffect
        if (state !is Load.Ready) state = Load.Loading
        state = try {
            val v = fetch()
            Memo.put(key, v)
            Load.Ready(v)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state is Load.Ready) state else Load.Failed(e.message ?: "Something went wrong")
        }
    }
    return state to { attempt++ }
}

/** Small in-memory cache of loaded pages, cleared when the account or library changes. */
object Memo {
    private val map = object : LinkedHashMap<String, Any?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any?>?) = size > 60
    }

    @Synchronized fun get(k: String): Any? = map[k]
    @Synchronized fun put(k: String, v: Any?) { map[k] = v }
    /** Drops [k] and its variants ("playlists" also drops "playlists:true"). */
    @Synchronized fun drop(k: String) { map.keys.removeAll { it == k || it.startsWith("$k:") } }
    @Synchronized fun clear() = map.clear()
}

@Composable
fun <T> Loaded(state: Load<T>, retry: () -> Unit, content: @Composable (T) -> Unit) {
    when (state) {
        is Load.Ready -> content(state.value)
        is Load.Failed -> Message(Icons.Rounded.Refresh, state.message, "Try Again", retry)
        Load.Loading -> Spinner()
    }
}

/** A spinner that only appears if loading takes a moment, so fast loads don't flash. */
@Composable
fun Spinner(modifier: Modifier = Modifier.fillMaxSize()) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        show = true
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        AnimatedVisibility(show, enter = fadeIn(tween(300)), exit = fadeOut()) {
            CircularProgressIndicator(color = C.p.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
fun Message(icon: ImageVector, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = C.p.textFaint, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
        Text(text, color = C.p.textDim, style = Typo.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            Pill(action, onClick = onAction)
        }
    }
}

// ---------------------------------------------------------------- building blocks

/** Fades content in the first time it is shown. */
@Composable
fun FadeIn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val a by animateFloatAsState(if (shown) 1f else 0f, tween(260), label = "fade")
    val dy by animateFloatAsState(if (shown) 0f else 14f, tween(320), label = "rise")
    Box(modifier.graphicsLayer { alpha = a; translationY = dy * density }) { content() }
}

@Composable
fun Cover(
    url: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    placeholder: ImageVector = Icons.Rounded.MusicNote,
    /** Behind the art and the placeholder; on a raised surface (the mini player) pass a colour that stands out from it. */
    background: androidx.compose.ui.graphics.Color = C.p.raised,
) {
    // Album art is always square: wide or tall images show their centre square.
    Box(modifier.aspectRatio(1f).clip(shape).background(background), contentAlignment = Alignment.Center) {
        if (url == null) {
            Icon(placeholder, null, tint = C.p.textFaint, modifier = Modifier.fillMaxSize(0.4f))
        } else {
            // A plain AsyncImage, not a subcomposition per cover: rows coming into a scrolling list
            // stay cheap. No crop transformation either: ContentScale.Crop in this square box already
            // shows the centre square, and untransformed covers can stay hardware bitmaps.
            var failed by remember(url) { mutableStateOf(false) }
            // A link with no picture behind it: the placeholder over the whole cover, as it has always looked.
            if (failed) Icon(placeholder, null, tint = C.p.textFaint, modifier = Modifier.fillMaxSize())
            else AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onError = { failed = true },
            )
        }
    }
}

@Composable
fun Pill(
    text: String,
    icon: ImageVector? = null,
    primary: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .height(PillHeight)
            .clip(RoundedCornerShape(PillHeight / 2))
            .background(if (primary) C.p.accent else C.p.raised)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val fg = if (primary) C.p.onAccent else C.p.accentInk
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.s))
        }
        Text(text, color = fg, style = Typo.labelLarge)
    }
}

@Composable
fun PlayShuffle(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Pill("Play", Icons.Rounded.PlayArrow, modifier = Modifier.weight(1f), onClick = onPlay)
        Pill("Shuffle", Icons.Rounded.Shuffle, modifier = Modifier.weight(1f), onClick = onShuffle)
    }
}

/** The height of a [Pill] button. */
val PillHeight = 44.dp

// ---------------------------------------------------------------- tracks

/** A centred waveform marking the playing track; it moves while playing and rests when paused. */
@Composable
fun PlayingBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) {
        while (playing) {
            delay(200)
            step = (step + 1) % 6
        }
    }
    Row(modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.CenterVertically) {
        WaveShapes.forEach { s ->
            val h by animateFloatAsState(s[if (playing) step else 0], tween(180), label = "bar")
            Box(Modifier.width(2.dp).height((16 * h).dp).clip(RoundedCornerShape(1.dp)).background(color))
        }
    }
}

private val WaveShapes = listOf(
    floatArrayOf(0.35f, 0.5f, 0.4f, 0.3f, 0.45f, 0.35f),
    floatArrayOf(0.5f, 0.4f, 0.6f, 0.5f, 0.45f, 0.55f),
    floatArrayOf(0.65f, 0.8f, 0.6f, 0.7f, 0.8f, 0.65f),
    floatArrayOf(1f, 0.8f, 0.9f, 1f, 0.85f, 0.95f),
    floatArrayOf(0.8f, 0.65f, 0.85f, 0.7f, 0.8f, 0.75f),
    floatArrayOf(0.45f, 0.55f, 0.4f, 0.5f, 0.35f, 0.45f),
)

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun formatLength(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} hr ${m % 60} min" else "$m min"
}

@Composable
fun TrackRow(
    track: Track,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit,
    number: Int? = null,
    showArt: Boolean = true,
    subtitle: String = if (track.album.isNotEmpty()) "${track.artist} · ${track.album}" else track.artist,
) {
    val downloads = LocalDownloads.current
    ListRow(
        title = track.title,
        subtitle = subtitle,
        height = if (showArt) RowHeight.media else RowHeight.compact,
        leading = {
            if (showArt) {
                Box(Modifier.size(Leading.art), contentAlignment = Alignment.Center) {
                    Cover(track.imageUrl, Modifier.fillMaxSize(), RoundedCornerShape(Radius.s))
                    if (current) {
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(Radius.s)).background(Color(0x8C000000)), contentAlignment = Alignment.Center) {
                            PlayingBars(playing, Color.White)
                        }
                    }
                }
            } else {
                Box(Modifier.width(Leading.number), contentAlignment = Alignment.CenterStart) {
                    if (current) PlayingBars(playing, C.p.accentInk)
                    else Text(number?.toString() ?: "", color = C.p.textFaint, style = Typo.labelLarge)
                }
            }
        },
        leadingGap = if (showArt) Space.m else Space.s,
        titleColor = if (current) C.p.accentInk else C.p.text,
        titleStyle = Typo.bodyLarge.copy(fontWeight = FontWeight.Medium),
        titleMarks = {
            if (track.favorite) {
                Spacer(Modifier.width(Space.xs))
                Icon(Icons.Rounded.Favorite, null, tint = C.p.danger, modifier = Modifier.size(12.dp))
            }
            DownloadMark(downloads.state(track.id))
        },
        // No ⋯ button: a long press opens the song's menu.
        trailing = if (!showArt && track.durationMs > 0) {
            { Text(formatTime(track.durationMs), color = C.p.textFaint, style = Typo.labelMedium) }
        } else null,
        onLongClick = onMore,
        onLongClickLabel = "More options",
        onClick = onClick,
    )
}

// ---------------------------------------------------------------- cards

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaCard(media: Media, size: Dp, onClick: () -> Unit, onLongClick: () -> Unit = {}, modifier: Modifier = Modifier) {
    val round = media.kind == MediaKind.Artist
    Column(
        modifier
            .width(size)
            .clip(RoundedCornerShape(Radius.m))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(bottom = Space.xs),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Cover(
            media.imageUrl,
            Modifier.size(size),
            if (round) CircleShape else RoundedCornerShape(Radius.m),
            if (round) Icons.Rounded.Person else Icons.Rounded.MusicNote,
        )
        Spacer(Modifier.height(Space.s))
        Text(
            media.title, color = C.p.text, style = Typo.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis,
            // Under a round artist picture the name is centred, long or short.
            textAlign = if (round) androidx.compose.ui.text.style.TextAlign.Center else null,
            modifier = if (round) Modifier.fillMaxWidth() else Modifier,
        )
        // Every album and playlist card keeps its subtitle line (blank when unknown), so cards in a
        // grid row or a shelf are all one height (UI-SPEC V18). Artist cards have no subtitle.
        if (!round) {
            val sub = media.subtitle.ifEmpty { media.year?.toString().orEmpty() }
            Text(sub.ifEmpty { " " }, color = C.p.textDim, style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Shelf(items: List<Media>, onOpen: (Media) -> Unit, onLongClick: (Media) -> Unit = {}, size: Dp = Card.shelf) {
    LazyRow(contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        items(items, key = { it.id }) { m -> MediaCard(m, size, { onOpen(m) }, { onLongClick(m) }) }
    }
}

@Composable
fun Dim(text: String, modifier: Modifier = Modifier) =
    Text(text, color = C.p.textDim, style = Typo.bodyMedium, modifier = modifier)

fun Modifier.dimmed(on: Boolean) = if (on) this.alpha(0.4f) else this
