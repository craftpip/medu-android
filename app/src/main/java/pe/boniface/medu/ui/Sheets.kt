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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import pe.boniface.medu.R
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
}

/** The menus' icons: Lucide, like the player's and the desktop app's. */
private object SheetIcon {
    val playNext: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_start)
    val addToQueue: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_end)
    val addToPlaylist: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_plus)
    val removeFromQueue: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_x)
    val removeFromPlaylist: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_list_minus)
    val play: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_play)
    val shuffle: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_shuffle)
    val heart: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_heart)
    val heartFilled: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_heart_filled)
    val download: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_download)
    val downloaded: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_circle_check)
    val cancel: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_x)
    val similar: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_audio_lines)
    val dislike: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_thumbs_down)
    val playOn: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_cast)
    val album: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_disc_3)
    val artist: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_mic_vocal)
    val delete: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_trash_2)
    val chevron: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_chevron_right)
    val plus: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lucide_plus)
}

/** A menu row: shorter than a list row, so a whole menu usually fits without filling the screen. */
private val SheetRowHeight = 48.dp

/** A menu's icon size, rows and quick actions alike. */
private val SheetIconSize = 20.dp

@Composable
private fun SheetGap() = Spacer(Modifier.height(Space.s))

@Composable
private fun SheetDivider() = HorizontalDivider(color = C.p.menuLine, modifier = Modifier.padding(horizontal = Gutter, vertical = Space.xs))

/** A menu action; [detail] follows the action in dim text (the album's or artist's name). */
@Composable
private fun SheetItem(icon: ImageVector, text: String, detail: String? = null, danger: Boolean = false, chevron: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = SheetRowHeight).clickable(onClick = onClick).padding(horizontal = Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) C.p.danger else C.p.textDim, modifier = Modifier.size(SheetIconSize))
        Spacer(Modifier.width(Space.l))
        Text(text, color = if (danger) C.p.danger else C.p.text, style = Typo.bodyLarge, maxLines = 1)
        if (!detail.isNullOrEmpty()) {
            Spacer(Modifier.width(Space.s))
            Text(detail, color = C.p.textDim, style = Typo.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        }
        Spacer(Modifier.weight(1f))
        if (chevron) Icon(SheetIcon.chevron, null, tint = C.p.textFaint, modifier = Modifier.size(18.dp))
    }
}

/** The most used actions, side by side under the header. */
@Composable
private fun QuickActions(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = Gutter, vertical = Space.s),
    horizontalArrangement = Arrangement.spacedBy(Space.s),
    content = content,
)

@Composable
private fun RowScope.QuickAction(icon: ImageVector, text: String, tint: Color = C.p.text, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = 64.dp)
            .clip(RoundedCornerShape(Radius.m)).background(C.p.text.copy(alpha = 0.06f))
            .clickable(onClick = onClick).padding(horizontal = Space.xs, vertical = Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(SheetIconSize))
        Text(text, color = C.p.text, style = Typo.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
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
        QuickActions {
            QuickAction(SheetIcon.playNext, "Play Next") { done { a.player.playNext(listOf(t)); a.toast("Playing next") } }
            QuickAction(SheetIcon.addToQueue, "Add to Queue") { done { a.player.addToQueue(listOf(t)); a.toast("Added to queue") } }
            QuickAction(
                if (t.favorite) SheetIcon.heartFilled else SheetIcon.heart,
                if (t.favorite) "Unfavorite" else "Favorite",
                tint = if (t.favorite) C.p.danger else C.p.text,
            ) {
                done { a.setFavorite(t.id, !t.favorite, track = true) { menu.onRemoved?.let { if (t.favorite) it() } } }
            }
            when (LocalDownloads.current.state(t.id)) {
                DownloadState.Done -> QuickAction(SheetIcon.downloaded, "Remove Download", tint = C.p.accentInk) {
                    done { a.app.downloads.remove(listOf(t.id)); a.toast("Download removed") }
                }
                DownloadState.Queued -> QuickAction(SheetIcon.cancel, "Cancel Download") { done { a.app.downloads.cancel(t.id) } }
                DownloadState.None -> QuickAction(SheetIcon.download, "Download") { done { a.download(listOf(t)) } }
            }
        }
        // Listening controls first, as on the desktop app.
        SheetItem(MixIcon, "Start Mix") { done { a.playStation(t.id, t.title, seed = t) } }
        SheetItem(SheetIcon.similar, "Similar Tracks") { done { a.nav.go(Route.Similar(t.id, t.title)); a.nowPlaying = false } }
        SheetItem(SheetIcon.play, "Play Now") { done { a.player.play(listOf(t)) } }
        // Other devices only on a MĒDU Server (one player per account); plain Jellyfin is local only.
        if (medu) SheetItem(SheetIcon.playOn, "Play on…", chevron = true) { done { a.devices = DevicePick(t) } }
        SheetItem(SheetIcon.addToPlaylist, "Add to Playlist…", chevron = true) { openPicker() }
        if (medu) SheetItem(SheetIcon.dislike, "Dislike") { done { a.notForMe(t) } }
        val album = t.albumId != null && t.album.isNotEmpty()
        val artist = t.artistId != null && t.artist.isNotEmpty()
        if (album || artist) SheetGap()
        if (album) SheetItem(SheetIcon.album, "Go to Album", detail = t.album) { done { a.nav.go(Route.Album(t.albumId!!)); a.nowPlaying = false } }
        if (artist) SheetItem(SheetIcon.artist, "Go to Artist", detail = t.artist) { done { a.nav.go(Route.Artist(t.artistId!!)); a.nowPlaying = false } }
        // What removes or deletes, last and apart.
        SheetDivider()
        if (menu.queueIndex != null) SheetItem(SheetIcon.removeFromQueue, "Remove from Queue", danger = true) {
            done { a.player.removeAt(menu.queueIndex) }
        }
        if (menu.playlistId != null && t.playlistEntryId != null) SheetItem(SheetIcon.removeFromPlaylist, "Remove from Playlist", danger = true) {
            done {
                a.act("Removed from playlist") {
                    it.removeFromPlaylist(menu.playlistId, listOf(t.playlistEntryId))
                    a.app.recordPlaylist(menu.playlistId, played = false)
                    menu.onRemoved?.invoke()
                }
            }
        }
        SheetItem(SheetIcon.delete, "Delete from Jellyfin", danger = true) { confirmDelete() }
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
                if (filter.isBlank()) item { SheetItem(SheetIcon.plus, "New Playlist…", onClick = onNew) }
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
    Sheet(onDismiss) {
        MediaMenuContent(m, ::done, ::tracks)
    }
}

/** The album, playlist or artist menu's actions; [done] runs an action and closes the sheet. */
@Composable
fun MediaMenuContent(m: Media, done: (() -> Unit) -> Unit, tracks: suspend () -> List<Track>) {
    val a = LocalActions.current
    var fav by remember { mutableStateOf(m.favorite) }
    Column {
        SheetHeader(m.title, m.subtitle, m.imageUrl, round = m.kind == MediaKind.Artist)
        fun play(shuffle: Boolean) = done {
            a.act {
                val list = tracks()
                if (m.kind == MediaKind.Playlist && list.isNotEmpty()) a.app.recordPlaylist(m.id, played = true)
                a.player.play(list, shuffle = shuffle, source = PlaybackSource(m.kind.name, m.title, m.id))
            }
        }
        QuickActions {
            QuickAction(SheetIcon.play, "Play") { play(false) }
            QuickAction(SheetIcon.shuffle, "Shuffle") { play(true) }
            QuickAction(SheetIcon.playNext, "Play Next") { done { a.act("Playing next") { a.player.playNext(tracks()) } } }
            QuickAction(SheetIcon.addToQueue, "Add to Queue") { done { a.act("Added to queue") { a.player.addToQueue(tracks()) } } }
        }
        SheetItem(MixIcon, "Start Mix") { done { a.playStation(m.id, m.title) } }
        SheetItem(if (fav) SheetIcon.heartFilled else SheetIcon.heart, if (fav) "Unfavorite" else "Favorite") {
            fav = !fav
            done { a.setFavorite(m.id, fav) }
        }
        SheetItem(SheetIcon.download, "Download") { done { a.act { a.download(tracks()) } } }
        if (m.kind == MediaKind.Album && m.artistId != null) SheetItem(SheetIcon.artist, "Go to Artist", detail = m.subtitle) {
            done { a.nav.go(Route.Artist(m.artistId)) }
        }
    }
}
