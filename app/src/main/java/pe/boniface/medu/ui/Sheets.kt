package pe.boniface.medu.ui

import pe.boniface.medu.data.PlaybackSource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Devices
import pe.boniface.medu.data.DownloadState
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Waves
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.ThumbUpOffAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.orderPlaylist
import pe.boniface.medu.ui.design.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = C.p.menu,
        contentColor = C.p.text,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        // Scrolls on short screens, so the last actions (Delete from Jellyfin) stay reachable.
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 8.dp)) { content() }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String, image: String?, round: Boolean = false) {
    ListRow(
        title,
        subtitle = subtitle,
        leading = {
            Cover(image, Modifier.size(Leading.art), if (round) CircleShape else RoundedCornerShape(Radius.s), if (round) Icons.Rounded.Person else Icons.Rounded.Album)
        },
        leadingGap = Space.m,
        titleStyle = Typo.titleSmall,
    )
    SheetDivider()
}

@Composable
private fun SheetDivider() = HorizontalDivider(color = C.p.menuLine, modifier = Modifier.padding(vertical = Space.xs))

@Composable
private fun SheetItem(icon: ImageVector, text: String, danger: Boolean = false, chevron: Boolean = false, onClick: () -> Unit) {
    ListRow(
        text,
        leading = { RowIcon(icon, if (danger) C.p.danger else C.p.textDim) },
        trailing = if (chevron) ({ RowChevron() }) else null,
        titleColor = if (danger) C.p.danger else C.p.text,
        onClick = onClick,
    )
}

// ---------------------------------------------------------------- track menu

@Composable
fun TrackSheet(menu: TrackMenu, onDismiss: () -> Unit) {
    val a = LocalActions.current
    val t = menu.track
    var page by remember { mutableStateOf(0) } // 0 = actions, 1 = playlist picker
    var newPlaylist by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val medu by a.app.medu.collectAsStateWithLifecycle()
    fun done(block: () -> Unit) {
        block()
        onDismiss()
    }
    Sheet(onDismiss) {
        AnimatedContent(
            page,
            transitionSpec = {
                val d = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(240)) { it / 4 * d } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(200)) { -it / 4 * d } + fadeOut(tween(150)))
            },
            label = "sheet",
        ) { p ->
            if (p == 1) PlaylistPicker(
                onBack = { page = 0 },
                onNew = { newPlaylist = true },
                onPick = { pl ->
                    done {
                        a.act("Added to ${pl.title}") {
                            it.addToPlaylist(pl.id, listOf(t.id))
                            a.app.recordPlaylist(pl.id, played = false)
                            Memo.drop("playlist:${pl.id}")
                            Memo.drop("playlists")
                        }
                    }
                },
            ) else TrackMenuContent(menu, medu, ::done, openPicker = { page = 1 }, confirmDelete = { confirmDelete = true })
        }
    }
    if (newPlaylist) NewPlaylistDialog(onDismiss = { newPlaylist = false }) { name ->
        newPlaylist = false
        done {
            a.act("Created $name") {
                val id = it.createPlaylist(name, listOf(t.id))
                a.app.recordPlaylist(id, played = false)
                Memo.drop("playlists")
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        containerColor = C.p.menu,
        title = { Text("Delete “${t.title}”?", color = C.p.text) },
        text = { Text("The track and its file are removed from your Jellyfin server for everyone. This can't be undone.", color = C.p.textDim) },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                done {
                    a.act("Deleted from Jellyfin") {
                        it.deleteItem(t.id)
                        // Remove queued copies from the end, so earlier indices stay valid.
                        a.player.state.value.queue.withIndex().filter { q -> q.value.id == t.id }.map { q -> q.index }
                            .sortedDescending().forEach(a.player::removeAt)
                        Memo.clear()
                        menu.onRemoved?.invoke()
                    }
                }
            }) { Text("Delete", color = C.p.danger, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = C.p.textDim) } },
    )
}

/**
 * The track menu's actions. MĒDU-only rows (Dislike, Play on…) only when [medu]; [done] runs an
 * action and closes the sheet.
 */
@Composable
fun TrackMenuContent(menu: TrackMenu, medu: Boolean, done: (() -> Unit) -> Unit, openPicker: () -> Unit, confirmDelete: () -> Unit) {
    val a = LocalActions.current
    val t = menu.track
    Column {
    SheetHeader(t.title, t.artist, t.imageUrl)
    // Listening controls first, as on the desktop app.
    SheetItem(Icons.Rounded.Radio, "Start Mix") { done { a.playStation(t.id, t.title, seed = t) } }
    SheetItem(Icons.Rounded.Waves, "Similar Tracks") { done { a.nav.go(Route.Similar(t.id, t.title)); a.nowPlaying = false } }
    SheetItem(
        if (t.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        if (t.favorite) "Unfavorite" else "Favorite",
    ) {
        done { a.setFavorite(t.id, !t.favorite, track = true) { menu.onRemoved?.let { if (t.favorite) it() } } }
    }
    if (medu) SheetItem(Icons.Rounded.ThumbDown, "Dislike") { done { a.notForMe(t) } }
    SheetDivider()
    if (t.albumId != null && t.album.isNotEmpty()) SheetItem(Icons.Rounded.Album, t.album) { done { a.nav.go(Route.Album(t.albumId)); a.nowPlaying = false } }
    if (t.artistId != null && t.artist.isNotEmpty()) SheetItem(Icons.Rounded.Person, t.artist) { done { a.nav.go(Route.Artist(t.artistId)); a.nowPlaying = false } }
    SheetDivider()
    SheetItem(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to Playlist…", chevron = true) { openPicker() }
    SheetDivider()
    SheetItem(Icons.Rounded.SkipNext, "Play Next") { done { a.player.playNext(listOf(t)); a.toast("Playing next") } }
    SheetItem(Icons.AutoMirrored.Rounded.QueueMusic, "Add to Queue") { done { a.player.addToQueue(listOf(t)); a.toast("Added to queue") } }
    SheetItem(Icons.Rounded.PlayArrow, "Play Now") { done { a.player.play(listOf(t)) } }
    // Other devices only on a MĒDU Server (one player per account); plain Jellyfin is local only.
    if (medu) SheetItem(Icons.Rounded.Devices, "Play on…", chevron = true) { done { a.devices = DevicePick(t) } }
    when (LocalDownloads.current.state(t.id)) {
        DownloadState.Done -> SheetItem(Icons.Rounded.DownloadDone, "Remove Download") {
            done { a.app.downloads.remove(listOf(t.id)); a.toast("Download removed") }
        }
        DownloadState.Queued -> SheetItem(Icons.Rounded.Close, "Cancel Download") { done { a.app.downloads.cancel(t.id) } }
        DownloadState.None -> SheetItem(Icons.Rounded.Download, "Download") { done { a.download(listOf(t)) } }
    }
    if (menu.queueIndex != null) SheetItem(Icons.Rounded.RemoveCircleOutline, "Remove from Queue", danger = true) {
        done { a.player.removeAt(menu.queueIndex) }
    }
    if (menu.playlistId != null && t.playlistEntryId != null) SheetItem(Icons.Rounded.Delete, "Remove from Playlist", danger = true) {
        done {
            a.act("Removed from playlist") {
                it.removeFromPlaylist(menu.playlistId, listOf(t.playlistEntryId))
                a.app.recordPlaylist(menu.playlistId, played = false)
                menu.onRemoved?.invoke()
            }
        }
    }
    SheetDivider()
    SheetItem(Icons.Rounded.DeleteForever, "Delete from Jellyfin", danger = true) { confirmDelete() }
    }
}

/** The user's playlists with a search box on top; long lists stay quick to use. */
@Composable
private fun PlaylistPicker(onBack: () -> Unit, onNew: () -> Unit, onPick: (Media) -> Unit) {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val (state, retry) = load("playlists:$medu") { a.backend!!.playlists() }
    var filter by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    Column {
        ListRow(
            "Add to Playlist", leading = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = C.p.text) },
            titleStyle = Typo.titleSmall, onClick = onBack,
        )
        FilterField(filter, "Search playlists", { filter = it }, Modifier.padding(horizontal = Gutter, vertical = Space.xs), focus)
        Loaded(state, retry) { all ->
            val shown = remember(all, filter) { if (filter.isBlank()) all else all.filter { it.title.contains(filter.trim(), true) } }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                if (filter.isBlank()) item { SheetItem(Icons.Rounded.Add, "New Playlist…", onClick = onNew) }
                if (shown.isEmpty()) item { Dim("No playlists match “${filter.trim()}”", Modifier.padding(horizontal = Gutter, vertical = Space.m)) }
                items(shown, key = { it.id }) { pl ->
                    ListRow(
                        pl.title, subtitle = pl.subtitle,
                        leading = { Cover(pl.imageUrl, Modifier.size(Leading.art), RoundedCornerShape(Radius.s)) },
                        leadingGap = Space.m,
                    ) { onPick(pl) }
                }
            }
        }
    }
}

@Composable
private fun NewPlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.p.menu,
        title = { Text("New Playlist", color = C.p.text) },
        text = {
            OutlinedTextField(
                name, { name = it }, singleLine = true, placeholder = { Text("Playlist name") },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = C.p.accent, unfocusedBorderColor = C.p.border, cursorColor = C.p.accent,
                    focusedTextColor = C.p.text, unfocusedTextColor = C.p.text,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onCreate(name.trim()) }, enabled = name.isNotBlank()) {
                Text("Create", color = if (name.isNotBlank()) C.p.accentInk else C.p.textFaint, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = C.p.textDim) } },
    )
}

// ---------------------------------------------------------------- album / artist / playlist menu

@Composable
fun MediaSheet(m: Media, onDismiss: () -> Unit) {
    val a = LocalActions.current
    fun done(block: () -> Unit) {
        block()
        onDismiss()
    }
    /** All tracks of this album, playlist or artist. */
    suspend fun tracks(): List<Track> {
        val b = a.backend ?: return emptyList()
        return when (m.kind) {
            MediaKind.Album -> b.album(m.id).tracks
            MediaKind.Playlist -> orderPlaylist(b.playlist(m.id).tracks, a.app.store.settings.value.descending(m.id))
            MediaKind.Artist -> b.artist(m.id).tracks
        }
    }
    var fav by remember { mutableStateOf(m.favorite) }
    Sheet(onDismiss) {
        SheetHeader(m.title, m.subtitle, m.imageUrl, round = m.kind == MediaKind.Artist)
        fun play(shuffle: Boolean) = done {
            a.act {
                val list = tracks()
                if (m.kind == MediaKind.Playlist && list.isNotEmpty()) a.app.recordPlaylist(m.id, played = true)
                a.player.play(list, shuffle = shuffle, source = PlaybackSource(m.kind.name, m.title, m.id))
            }
        }
        SheetItem(Icons.Rounded.PlayArrow, "Play") { play(false) }
        SheetItem(Icons.Rounded.Shuffle, "Shuffle") { play(true) }
        SheetItem(Icons.Rounded.SkipNext, "Play Next") { done { a.act("Playing next") { a.player.playNext(tracks()) } } }
        SheetItem(Icons.AutoMirrored.Rounded.QueueMusic, "Add to Queue") { done { a.act("Added to queue") { a.player.addToQueue(tracks()) } } }
        SheetItem(Icons.Rounded.Radio, "Start Mix") { done { a.playStation(m.id, m.title) } }
        SheetItem(Icons.Rounded.Download, "Download") { done { a.act { a.download(tracks()) } } }
        SheetItem(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (fav) "Unfavorite" else "Favorite") {
            fav = !fav
            done { a.setFavorite(m.id, fav) }
        }
        if (m.kind == MediaKind.Album && m.artistId != null) SheetItem(Icons.Rounded.Person, m.subtitle.ifEmpty { "Artist" }) {
            done { a.nav.go(Route.Artist(m.artistId)) }
        }
    }
}
