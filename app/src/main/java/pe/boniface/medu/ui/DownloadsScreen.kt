package pe.boniface.medu.ui

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import pe.boniface.medu.data.PlaybackSource
import androidx.compose.ui.platform.testTag
import pe.boniface.medu.ui.design.*
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pe.boniface.medu.data.DownloadJob
import pe.boniface.medu.data.DownloadState
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.humanSize

/** Which tracks are downloaded or on their way, for the markers on track rows. */
/** What a page shows of the player: which song is current, and whether it plays. */
@Immutable
data class PagePlayer(val trackId: String?, val isPlaying: Boolean)

/**
 * The player as pages need it. Only a change of song or of playing recomposes a page; every such
 * change (here or pushed from another device) comes through at once.
 */
@Composable
fun pagePlayer(): PagePlayer {
    val player = LocalActions.current.app.player
    return remember(player) {
        player.state.map { PagePlayer(it.track?.id, it.isPlaying) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(PagePlayer(player.state.value.track?.id, player.state.value.isPlaying)).value
}

/** The marks for songs [done] downloading and those in [jobs], waiting or under way. */
fun downloadMarks(done: Set<String>, jobs: List<pe.boniface.medu.data.DownloadJob>) = DownloadMarks(done, jobs.mapTo(HashSet()) { it.track.id })

@Immutable
data class DownloadMarks(val done: Set<String> = emptySet(), val queued: Set<String> = emptySet()) {
    fun state(id: String): DownloadState = when (id) {
        in done -> DownloadState.Done
        in queued -> DownloadState.Queued
        else -> DownloadState.None
    }

    /** None, Queued (some still to come) or Done (every track) for a whole album or playlist. */
    fun all(ids: List<String>): DownloadState = when {
        ids.isEmpty() -> DownloadState.None
        ids.all { it in done } -> DownloadState.Done
        ids.any { it in queued } -> DownloadState.Queued
        else -> DownloadState.None
    }
}

val LocalDownloads = staticCompositionLocalOf { DownloadMarks() }

/** The small marker after a track title: accent while downloading, quiet once it's on the phone. */
@Composable
fun DownloadMark(state: DownloadState) {
    if (state == DownloadState.None) return
    Spacer(Modifier.width(5.dp))
    Icon(
        Icons.Rounded.DownloadForOffline, if (state == DownloadState.Done) "Downloaded" else "Downloading",
        tint = if (state == DownloadState.Done) C.p.textFaint else C.p.accentInk, modifier = Modifier.size(13.dp),
    )
}

/** Download every track of an album or playlist, or remove them once they're all on the phone. */
@Composable
fun DownloadAllButton(tracks: List<Track>, what: String) {
    val a = LocalActions.current
    val marks = LocalDownloads.current
    val state = marks.all(tracks.map { it.id })
    var confirm by remember { mutableStateOf(false) }
    IconButton(onClick = {
        when (state) {
            DownloadState.Done -> confirm = true
            DownloadState.Queued -> a.nav.go(Route.Downloads)
            DownloadState.None -> a.download(tracks)
        }
    }) {
        when (state) {
            DownloadState.Done -> Icon(Icons.Rounded.DownloadDone, "Downloaded", tint = C.p.accentInk)
            DownloadState.Queued -> CircularProgressIndicator(color = C.p.accentInk, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            DownloadState.None -> Icon(Icons.Rounded.Download, "Download", tint = C.p.textDim)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        containerColor = C.p.menu,
        title = { Text("Remove downloads?", color = C.p.text) },
        text = {
            val which = if (tracks.size == 1) "The downloaded track" else "The ${tracks.size} downloaded tracks"
            Text("$which of this $what ${if (tracks.size == 1) "is" else "are"} deleted from the phone. You can still stream ${if (tracks.size == 1) "it" else "them"}.", color = C.p.textDim)
        },
        confirmButton = {
            TextButton(onClick = { confirm = false; a.app.downloads.remove(tracks.map { it.id }); a.toast("Downloads removed") }) {
                Text("Remove", color = C.p.danger, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel", color = C.p.textDim) } },
    )
}

/**
 * Downloaded music (playable without a connection) with the downloads in progress above it.
 * In offline mode this is the Home page.
 */
@Composable
fun DownloadsScreen(root: Boolean = false) {
    val a = LocalActions.current
    val d = a.app.downloads
    val entries by d.entries.collectAsStateWithLifecycle()
    val jobs by d.jobs.collectAsStateWithLifecycle()
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    val tracks = remember(entries) { d.tracks() }
    val bytes = remember(entries) { d.totalBytes() }
    var filter by remember { mutableStateOf("") }
    val shown = remember(tracks, filter) {
        val q = filter.trim()
        if (q.isEmpty()) tracks else tracks.filter { t -> listOf(t.title, t.artist, t.album).any { it.contains(q, ignoreCase = true) } }
    }
    val p = pagePlayer()
    Column(Modifier.fillMaxSize()) {
        TopBar(if (root) "Downloaded" else "Downloads", if (root) null else ({ a.nav.back() })) {
            if (root) IconButton(onClick = { a.nav.go(Route.Settings) }) { Icon(Icons.Rounded.Settings, "Settings", tint = C.p.textDim) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + LocalChromePad.current)) {
            if (settings.offline) item { OfflineBanner { a.app.store.update { it.copy(offline = false) }; Memo.clear() } }
            if (jobs.isNotEmpty()) {
                item {
                    SectionHeader(
                        if (jobs.size == 1) "Downloading 1 track" else "Downloading ${jobs.size} tracks", first = true,
                    ) { TextButton(onClick = { d.cancelAll() }) { Text("Cancel All", color = C.p.accentInk, style = Typo.labelLarge) } }
                }
                items(jobs.take(50), key = { "job-" + it.track.id }) { JobRow(it) { d.cancel(it.track.id) } }
                if (jobs.size > 50) item { Dim("and ${jobs.size - 50} more waiting", Modifier.padding(horizontal = Gutter, vertical = Space.s)) }
                item { Spacer(Modifier.height(Space.m)) }
            }
            if (tracks.isEmpty()) {
                if (jobs.isEmpty()) item {
                    Box(Modifier.fillMaxWidth().height(420.dp)) {
                        Message(Icons.Rounded.DownloadForOffline, "Download tracks, albums or playlists to play them without a connection")
                    }
                }
            } else {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = Gutter)) {
                        Dim("${tracks.size} ${if (tracks.size == 1) "track" else "tracks"} · ${humanSize(bytes)}")
                        Spacer(Modifier.height(Space.m))
                        PlayShuffle({ a.player.play(shown, source = PlaybackSource("Library", "Downloads")) }, { a.player.play(shown, shuffle = true, source = PlaybackSource("Library", "Downloads")) })
                        Spacer(Modifier.height(Space.m))
                        if (tracks.size > 8) FilterField(filter, "Filter downloads", { filter = it }, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(Space.xs))
                    }
                }
                itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                    TrackRow(
                        t, p.trackId == t.id, p.isPlaying,
                        { if (a.player.state.value.track?.id == t.id) a.player.toggle() else a.player.play(shown, i, source = PlaybackSource("Library", "Downloads")) },
                        { a.trackMenu = TrackMenu(t) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineBanner(onGoOnline: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = Space.s).clip(RoundedCornerShape(Radius.m)).background(C.p.panel)
            .padding(start = Space.m, end = Space.xs, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(Icons.Rounded.CloudOff)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text("Offline mode", color = C.p.text, style = Typo.titleSmall)
            Text("Only downloaded music plays", color = C.p.textDim, style = Typo.bodySmall)
        }
        TextButton(onClick = onGoOnline) { Text("Go Online", color = C.p.accentInk) }
    }
}

@Composable
private fun JobRow(job: DownloadJob, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = Gutter, end = IconButtonEdge).height(RowHeight.media).testTag("job-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(job.track.imageUrl, Modifier.size(Leading.art), RoundedCornerShape(Radius.s))
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(job.track.title, color = C.p.text, style = Typo.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    !job.running -> "Waiting · ${job.track.artist}"
                    job.total > 0 -> "${humanSize(job.done)} of ${humanSize(job.total)}"
                    else -> humanSize(job.done)
                },
                color = C.p.textDim, style = Typo.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // The bar's line is reserved while waiting, so the text doesn't move when it starts (UI-SPEC V15).
            if (!job.running) Spacer(Modifier.height(3.dp))
            else {
                if (job.total > 0) LinearProgressIndicator(
                    progress = { job.progress }, color = C.p.accent, trackColor = C.p.track, modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                ) else LinearProgressIndicator(color = C.p.accent, trackColor = C.p.track, modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)))
            }
        }
        IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel", tint = C.p.textDim) }
    }
}
