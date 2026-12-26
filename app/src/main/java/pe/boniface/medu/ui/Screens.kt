package pe.boniface.medu.ui

import pe.boniface.medu.data.PlaybackSource
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import pe.boniface.medu.data.stationFromPill
import pe.boniface.medu.data.stationsIn
import pe.boniface.medu.data.updateStation
import pe.boniface.medu.data.stationFromSearch
import pe.boniface.medu.data.stationAlternatives
import pe.boniface.medu.data.SavedStation
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.homeSectionTitle
import pe.boniface.medu.data.orderPlaylist
import pe.boniface.medu.data.orderAlbums
import pe.boniface.medu.data.orderPlaylists
import pe.boniface.medu.data.playlistShelves
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.SearchResults
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.radioSections
import kotlinx.coroutines.async
import pe.boniface.medu.ui.design.*

private val Actions.b: MusicBackend get() = backend ?: error("signed out")

@Composable
private fun playerState(): PagePlayer = pagePlayer()

/** A track list where tapping plays the whole list from that track. */
@Composable
private fun trackClick(list: List<Track>, source: PlaybackSource? = null): (Int) -> Unit {
    val a = LocalActions.current
    return { i ->
        val t = list[i]
        // Read when tapped: the list doesn't need to recompose for every change in the player.
        if (a.player.state.value.track?.id == t.id) a.player.toggle() else a.player.play(list, i, source = source)
    }
}

// ---------------------------------------------------------------- home

/** How long Home waits for its other loads before it shows what it has (UI-SPEC V7). */
const val HOME_SETTLE_MS = 1_500L

@Composable
fun HomeScreen() {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val (state, retry) = load("home") { a.b.home() }
    // Keyed by MĒDU too: a list loaded before the server was recognised isn't scoped to the library.
    val (lists, retryLists) = load("playlists:$medu") { a.b.playlists() }
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    val activity by a.app.store.playlistActivity.collectAsStateWithLifecycle()
    val playlists = (lists as? Load.Ready)?.value
    // Each (re)load of the playlists also merges in the user's other devices on a MĒDU Server.
    LaunchedEffect(playlists, medu) { playlists?.let { a.app.notePlaylists(it); a.app.syncPlaylists() } }
    val scope = a.app.activityScope()
    val (played, updated) = remember(playlists, activity, scope) { playlistShelves(playlists.orEmpty(), activity[scope].orEmpty()) }
    val visible = settings.home.filter { it.shown }
    val p = playerState()
    // MĒDU Party: nothing plays here or anywhere, but a device has something to continue.
    val meduKnown by a.app.meduKnown.collectAsStateWithLifecycle()
    val (devicesState, _) = load(if (medu) "devices-home" else "devices-home-off") {
        if (medu) runCatching { a.b.devices() }.getOrDefault(emptyList()) else emptyList()
    }
    val allDevices = (devicesState as? Load.Ready)?.value.orEmpty()
    val resumeNow = if (p.trackId != null || allDevices.any { it.playing != null }) null
    else allDevices.filter { it.resume != null }.maxByOrNull { it.lastSeen ?: 0.0 }
    // On a MĒDU Server the Suggestions shelf becomes the server's personal "For you" picks.
    val disliked by a.app.disliked.collectAsStateWithLifecycle()
    val (forYouState, retryForYou) = load(if (medu) "for-you" else "for-you-off") {
        if (medu) runCatching { a.b.forYou(12).tracks }.onFailure { android.util.Log.w("MEDU", "MĒDU Server: For you failed", it) }.getOrDefault(emptyList())
        else emptyList()
    }
    val forYouNow = (forYouState as? Load.Ready)?.value.orEmpty().filter { it.id !in disliked }
    val radios by a.app.store.radios.collectAsStateWithLifecycle()
    // As many as For you shows (12). The order is taken when Home opens, so playing one here
    // doesn't jump it to the front under your finger; it moves next time Home opens.
    // A radio played or removed on another device (a sync) changes which are shown: take it again.
    // Only the selected library's radios (All Libraries: every one).
    val saved = stationsIn(radios[scope].orEmpty(), settings.libraryId).filter { it.visible }
    val shownKeys = saved.map { it.key }.toSet()
    val recentOrder = remember(scope, shownKeys) { saved.take(12).map { it.key } }
    val recentRadios = if (medu) recentOrder.mapNotNull { k -> saved.find { it.key == k } } else emptyList()
    // Radios played or removed on the user's other devices.
    LaunchedEffect(medu) { if (medu) a.app.syncRadios() }
    // The radio stations (MĒDU FM): the whole dial, and those tuned in to on this phone lately.
    val fmAvailable by a.app.fm.available.collectAsStateWithLifecycle()
    val fmStations = (a.app.fm.stations.collectAsStateWithLifecycle().value).orEmpty()
    val fmRecent = settings.fmRecent.mapNotNull { id -> fmStations.find { it.id == id } }
    val wantsFm = visible.any { it.id == "fm-recent" || it.id == "fm-stations" }
    LaunchedEffect(fmAvailable, wantsFm) { if (fmAvailable && wantsFm) a.app.fm.load() }

    // The first frame of Home is final above the fold (UI-SPEC V7): it waits (at most
    // HOME_SETTLE_MS) for the MĒDU probe and the loads that add sections at the top. What arrives
    // later never goes above what is on screen: "Continue" is decided when Home first shows, and
    // For you and the playlist shelves hold placeholders of their final size until they load.
    var refreshes by remember { mutableIntStateOf(0) }
    var settled by remember(refreshes) { mutableStateOf(false) }
    LaunchedEffect(refreshes) { delay(HOME_SETTLE_MS); settled = true }
    val pending = !meduKnown || (medu && devicesState is Load.Loading) || lists is Load.Loading
    val shown = if (state is Load.Ready && pending && !settled) Load.Loading else state
    // Decided once per visit (and per Refresh), when the content first shows.
    val firstPaint = remember(refreshes) { arrayOfNulls<Boolean>(1) }
    if (shown is Load.Ready && firstPaint[0] == null) firstPaint[0] = devicesState is Load.Ready
    // Continue appears only if it was known at the first paint; it may still go away (the user played something).
    val resumeFrom = resumeNow?.takeIf { firstPaint[0] == true }
    // On a MĒDU Server the first section is "For you" from the first frame: its rows hold
    // placeholders until the picks arrive, then fill in place (Suggestions only if it has none).
    val forYouLoading = medu && forYouState is Load.Loading
    val forYou = forYouNow
    Column(Modifier.fillMaxSize()) {
        TopBar("Home", null) {
            IconButton(onClick = { retry(); retryLists(); retryForYou(); refreshes++ }) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
            IconButton(onClick = { a.nav.go(Route.Settings) }) { Icon(Icons.Rounded.Settings, "Settings", tint = C.p.textDim) }
        }
        Loaded(shown, retry) { h ->
            if (visible.isEmpty()) {
                Message(Icons.Rounded.Home, "All home sections are hidden.\nShow them in Settings → Home.", "Open Settings") { a.nav.go(Route.Settings) }
                return@Loaded
            }
            LazyColumn(Modifier.fillMaxSize().testTag("home-list"), contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                resumeFrom?.let { d ->
                    val r = d.resume!!
                    item(key = "continue") {
                        SectionHeader("Continue where you left off", first = true)
                        TrackRow(
                            r.track, false, false, { a.continueHere(d, allDevices) }, { a.trackMenu = TrackMenu(r.track) },
                            subtitle = if (d.current) "Last played on this phone" else "Last played on ${d.name}",
                        )
                    }
                }
                visible.forEachIndexed { index, section ->
                    val title = homeSectionTitle(section.id)
                    val first = index == 0 && resumeFrom == null
                    when (section.id) {
                        "suggestions" -> if (forYouLoading) {
                            item(key = section.id) { SectionHeader("For you", first = first, onMore = { a.nav.go(Route.Radio) }) }
                            items(SUGGESTION_ROWS, key = { "s-wait$it" }) { TrackRowPlaceholder() }
                        } else if (forYou.isNotEmpty() || h.suggestions.isNotEmpty()) {
                            val picks = forYou.ifEmpty { h.suggestions }
                            // More opens the Mix page, with a MĒDU Server or without (Jellyfin's mixes then).
                            item(key = section.id) {
                                SectionHeader(if (forYou.isNotEmpty()) "For you" else title, first = first,
                                    onMore = { a.nav.go(Route.Radio) })
                            }
                            // A song here starts a mix from it, as on the Mix page.
                            itemsIndexed(picks.take(SUGGESTION_ROWS), key = { i, _ -> "s$i" }) { _, t ->
                                FadeIn {
                                    TrackRow(t, p.trackId == t.id, p.isPlaying, { a.playStation(t.id, t.title, seed = t) }, { a.trackMenu = TrackMenu(t) })
                                }
                            }
                        }
                        "recent-radios" -> if (recentRadios.isNotEmpty()) item(key = section.id) {
                            Column {
                                SectionHeader(title, first = first, onMore = { a.nav.go(Route.Radio) })
                                RecentRadios(recentRadios, a::playRadio)
                            }
                        }
                        "fm-recent", "fm-stations" -> {
                            val list = if (section.id == "fm-recent") fmRecent else fmStations
                            if (list.isNotEmpty()) item(key = section.id) {
                                Column {
                                    SectionHeader(title, first = first, onMore = { a.nav.go(Route.Fm) })
                                    FmShelf(list)
                                }
                            }
                        }
                        "played-playlists", "updated-playlists" -> item(key = section.id) {
                            val list = if (section.id == "played-playlists") played else updated
                            Column {
                                // Each shelf opens Playlists sorted the same way, newest first.
                                SectionHeader(title, first = first, onMore = {
                                    val sort = if (section.id == "played-playlists") "played" else "added"
                                    a.app.store.update { it.copy(playlistsSort = sort, playlistsDescending = true) }
                                    a.nav.go(Route.Playlists)
                                })
                                when {
                                    // Still loading after the wait: a shelf-sized placeholder, so nothing below moves.
                                    lists is Load.Loading -> ShelfPlaceholder()
                                    list.isNotEmpty() -> FadeIn { Shelf(list, a::open, { a.mediaMenu = it }) }
                                    else -> FadeIn {
                                        EmptyShelf(
                                            if (section.id == "played-playlists") "Play a playlist to see it here"
                                            else "New and updated playlists will appear here"
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            val list = when (section.id) {
                                "new-releases" -> h.newReleases
                                "recently-added" -> h.recentlyAdded
                                "random" -> h.tryThis
                                else -> h.newArtists
                            }
                            val artists = section.id == "new-artists"
                            if (list.isNotEmpty()) item(key = section.id) {
                                FadeIn {
                                    Column {
                                        SectionHeader(title, first = first, onMore = {
                                            // Recently Added opens Albums by Recently added, newest first.
                                            if (section.id == "recently-added") a.app.store.update { it.copy(albumsSort = "added", albumsDescending = true) }
                                            a.nav.go(if (artists) Route.Artists else Route.Albums)
                                        })
                                        Shelf(list, a::open, { a.mediaMenu = it }, if (artists) Card.artist else Card.shelf)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How many For you / Suggestions rows Home shows. */
const val SUGGESTION_ROWS = 6

/** Where a [TrackRow] will be, while it loads: the same height and edges. */
@Composable
fun TrackRowPlaceholder() {
    Row(
        Modifier.fillMaxWidth().height(RowHeight.media).padding(horizontal = Gutter).testTag("row-placeholder"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Leading.art).clip(RoundedCornerShape(Radius.s)).background(C.p.raised))
        Spacer(Modifier.width(Space.m))
        Column {
            Box(Modifier.width(160.dp).height(Space.m).clip(RoundedCornerShape(Radius.s)).background(C.p.raised))
            Spacer(Modifier.height(Space.s))
            Box(Modifier.width(110.dp).height(Space.m - Space.xxs).clip(RoundedCornerShape(Radius.s)).background(C.p.raised.copy(alpha = 0.6f)))
        }
    }
}

/** Where a shelf of [size] cards will be, while it loads: the same height, so nothing moves when it arrives. */
@Composable
fun ShelfPlaceholder(size: androidx.compose.ui.unit.Dp = Card.shelf) {
    LazyRow(
        Modifier.testTag("shelf-placeholder"), contentPadding = PaddingValues(horizontal = Gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.m), userScrollEnabled = false,
    ) {
        items(4) {
            // MediaCard's structure, with blank text lines.
            Column(Modifier.width(size).padding(bottom = Space.xs)) {
                Box(Modifier.size(size).clip(RoundedCornerShape(Radius.m)).background(C.p.raised))
                Spacer(Modifier.height(Space.s))
                Text(" ", style = Typo.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1)
                Text(" ", style = Typo.bodySmall, maxLines = 1)
            }
        }
    }
}

@Composable
private fun EmptyShelf(text: String) {
    Row(
        Modifier.padding(horizontal = Gutter).fillMaxWidth().height(RowHeight.media).clip(RoundedCornerShape(Radius.l)).background(C.p.panel)
            .padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(Icons.Rounded.QueueMusic, C.p.textFaint)
        Spacer(Modifier.width(Space.l))
        Text(text, color = C.p.textDim, style = Typo.bodyMedium)
    }
}

// ---------------------------------------------------------------- library

@Composable
fun LibraryScreen() {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val fm by a.app.fm.available.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        TopBar("Library", null) {
            IconButton(onClick = { a.nav.go(Route.Settings) }) { Icon(Icons.Rounded.Settings, "Settings", tint = C.p.textDim) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
            // Two labelled groups of equal rows, on the same gutter as everything below.
            item { SectionHeader("Browse", first = true) }
            item { LibraryLink(Icons.Rounded.QueueMusic, "Playlists") { a.nav.go(Route.Playlists) } }
            item { LibraryLink(Icons.Rounded.Album, "Albums") { a.nav.go(Route.Albums) } }
            item { LibraryLink(Icons.Rounded.Person, "Artists") { a.nav.go(Route.Artists) } }
            item { LibraryLink(Icons.Rounded.MusicNote, "Tracks") { a.nav.go(Route.Tracks) } }
            item { LibraryLink(MixIcon, "Mix") { a.nav.go(Route.Radio) } }
            if (medu && fm) item { LibraryLink(Icons.Rounded.Radio, "Radio") { a.nav.go(Route.Fm) } }
            item { SectionHeader("Yours") }
            item { LibraryLink(Icons.Rounded.Favorite, "Favorites") { a.nav.go(Route.Favorites) } }
            item { LibraryLink(Icons.Rounded.History, "History") { a.nav.go(Route.History) } }
            item { LibraryLink(Icons.Rounded.DownloadForOffline, "Downloads") { a.nav.go(Route.Downloads) } }
            item {
                val (state, _) = load("recent-albums") { a.b.home().recentlyAdded }
                if (state is Load.Ready && state.value.isNotEmpty()) {
                    FadeIn {
                        Column {
                            SectionHeader("Recently Added", onMore = { a.nav.go(Route.Albums) })
                            Shelf(state.value, a::open, { a.mediaMenu = it })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryLink(icon: ImageVector, text: String, onClick: () -> Unit) {
    ListRow(text, leading = { RowIcon(icon, C.p.accentInk) }, trailing = { RowChevron() }, onClick = onClick)
}

/** Grid of albums, artists or playlists with a filter box. */
@Composable
fun GridScreen(
    title: String,
    key: String,
    actions: @Composable () -> Unit = {},
    order: (List<Media>) -> List<Media> = { it },
    fetch: suspend (MusicBackend) -> List<Media>,
) {
    val a = LocalActions.current
    val (state, retry) = load(key) { fetch(a.b) }
    var filter by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        TopBar(title, a.nav::back) {
            actions()
            IconButton(onClick = retry) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
        }
        Loaded(state, retry) { all ->
            val sorted = remember(all, order) { order(all) }
            val shown = remember(sorted, filter) {
                if (filter.isBlank()) sorted else sorted.filter { it.title.contains(filter.trim(), true) || it.subtitle.contains(filter.trim(), true) }
            }
            BoxWithConstraints {
                val cols = gridColumns(maxWidth)
                val size = gridCard(maxWidth, cols)
                LazyVerticalGrid(
                    GridCells.Fixed(cols),
                    contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = Space.xl + LocalChromePad.current),
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                    verticalArrangement = Arrangement.spacedBy(Space.l),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        FilterField(filter, "Filter ${title.lowercase()}", { filter = it }, Modifier.padding(top = Space.xs, bottom = Space.xs))
                    }
                    if (shown.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Dim(if (all.isEmpty()) "Nothing here yet" else "No matches", Modifier.padding(vertical = Space.s)) }
                    }
                    items(shown, key = { it.id }) { m -> MediaCard(m, size, { a.open(m) }, { a.mediaMenu = m }) }
                }
            }
        }
    }
}

@Composable
fun FilterField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, focus: FocusRequester? = null, onDone: () -> Unit = {}) {
    val fm = LocalFocusManager.current
    Row(
        modifier.fillMaxWidth().height(PillHeight).clip(RoundedCornerShape(Radius.m)).background(C.p.raised).padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = C.p.textFaint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Space.s))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = C.p.textFaint, style = Typo.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = Typo.bodyLarge.copy(color = C.p.text),
                cursorBrush = SolidColor(C.p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { fm.clearFocus(); onDone() }),
                modifier = Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
            )
        }
        if (value.isNotEmpty()) {
            Icon(Icons.Rounded.Close, "Clear", tint = C.p.textDim, modifier = Modifier.size(20.dp).clip(CircleShape).clickable { onChange("") })
        }
    }
}

/** All playlists, sorted by when each was last played or added, or A–Z (the default). */
@Composable
fun PlaylistsScreen() {
    val a = LocalActions.current
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    val activity by a.app.store.playlistActivity.collectAsStateWithLifecycle()
    val local = activity[a.app.activityScope()].orEmpty()
    val state = SortState(settings.playlistsSort, settings.playlistsDescending)
    val order = remember(local, state) { { all: List<Media> -> orderPlaylists(all, local, state.option, state.descending) } }
    val medu by a.app.medu.collectAsStateWithLifecycle()
    GridScreen(
        "Playlists", "playlists:$medu",
        actions = {
            SortButton(LIBRARY_SORT, state) { sort ->
                a.app.store.update { it.copy(playlistsSort = sort.option, playlistsDescending = sort.descending) }
            }
        },
        order = order,
    ) { it.playlists() }
}

/** All albums, sorted by when each was last played or added, or A–Z (the default). */
@Composable
fun AlbumsScreen() {
    val a = LocalActions.current
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    // Play dates change as music plays, so they are fetched on every visit; until then, none.
    val played by produceState(emptyMap<String, Long>()) { runCatching { a.b.albumLastPlayed() }.onSuccess { value = it } }
    val state = SortState(settings.albumsSort, settings.albumsDescending)
    val order = remember(played, state) { { all: List<Media> -> orderAlbums(all, played, state.option, state.descending) } }
    GridScreen(
        "Albums", "albums",
        actions = {
            SortButton(LIBRARY_SORT, state) { sort ->
                a.app.store.update { it.copy(albumsSort = sort.option, albumsDescending = sort.descending) }
            }
        },
        order = order,
    ) { it.albums() }
}

/** The Playlists and Albums pages' sort. The recent options start newest first; A–Z starts from A. */
private val LIBRARY_SORT = listOf(
    SortOption("played", "Recently played", startsDescending = true),
    SortOption("added", "Recently added", startsDescending = true),
    SortOption("name", "A–Z", startsDescending = false),
)

// ---------------------------------------------------------------- all tracks

/** The Tracks page's sort, as the other library pages: each option flips direction when picked again. */
private val TRACKS_SORT = listOf(
    SortOption("added", "Date added", startsDescending = true),
    SortOption("plays", "Play count", startsDescending = true),
    SortOption("released", "Release date", startsDescending = true),
    SortOption("name", "A–Z", startsDescending = false),
)

/** The tracks loaded so far in one order, kept in [Memo] so going back to the page doesn't reload it. */
private class LoadedTracks(val items: List<Track>, val total: Int)

@Composable
fun TracksScreen() {
    val a = LocalActions.current
    val p = playerState()
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    val sort = SortState(settings.tracksSort, settings.tracksDescending)
    val memoKey = "tracks:${sort.option}:${sort.descending}"
    // A new order starts from its own first page (or what was loaded in it before) at the top.
    val tracks = remember(memoKey) { mutableStateListOf<Track>().apply { (Memo.get(memoKey) as? LoadedTracks)?.let { addAll(it.items) } } }
    var total by remember(memoKey) { mutableIntStateOf((Memo.get(memoKey) as? LoadedTracks)?.total ?: -1) }
    var error by remember(memoKey) { mutableStateOf<String?>(null) }
    var loading by remember(memoKey) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var shownSort by rememberSaveable { mutableStateOf(memoKey) }
    LaunchedEffect(memoKey) {
        if (shownSort != memoKey) { shownSort = memoKey; list.scrollToItem(0) }
    }
    fun more() {
        if (loading || (total >= 0 && tracks.size >= total)) return
        loading = true
        val key = memoKey
        scope.launch {
            try {
                val page = a.b.tracks(tracks.size, 500, sort.option, sort.descending)
                tracks += page.items
                total = page.total
                Memo.put(key, LoadedTracks(tracks.toList(), total))
                error = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            }
            loading = false
        }
    }
    LaunchedEffect(memoKey) { if (tracks.isEmpty()) more() }
    // Load the next page before reaching the end.
    val nearEnd by remember(memoKey) { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 > tracks.size - 60 } }
    LaunchedEffect(nearEnd, memoKey) { if (nearEnd && tracks.isNotEmpty()) more() }

    Column(Modifier.fillMaxSize()) {
        TopBar("Tracks", a.nav::back) {
            SortButton(TRACKS_SORT, sort) { s -> a.app.store.update { it.copy(tracksSort = s.option, tracksDescending = s.descending) } }
        }
        when {
            tracks.isEmpty() && error != null -> Message(Icons.Rounded.Refresh, error!!, "Try Again") { more() }
            tracks.isEmpty() -> Spinner()
            else -> LazyColumn(state = list, contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                item {
                    Column(Modifier.padding(horizontal = Gutter)) {
                        Dim(if (total > tracks.size) "${tracks.size} of $total tracks" else "$total tracks")
                        Spacer(Modifier.height(Space.m))
                        PlayShuffle({ a.player.play(tracks.toList(), source = PlaybackSource("Library", "Tracks")) }, { a.player.play(tracks.toList(), shuffle = true, source = PlaybackSource("Library", "Tracks")) })
                        Spacer(Modifier.height(Space.s))
                    }
                }
                itemsIndexed(tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
                    TrackRow(t, p.trackId == t.id, p.isPlaying, {
                        if (p.trackId == t.id) a.player.toggle() else a.player.play(tracks.toList(), i, source = PlaybackSource("Library", "Tracks"))
                    }, { a.trackMenu = TrackMenu(t) })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- album / playlist

@Composable
fun CollectionScreen(id: String, playlist: Boolean) {
    val a = LocalActions.current
    val key = (if (playlist) "playlist:" else "album:") + id
    val (state, retry) = load(key) { if (playlist) a.b.playlist(id) else a.b.album(id) }
    val p = playerState()
    var favorite by remember(state) { mutableStateOf((state as? Load.Ready)?.value?.media?.favorite ?: false) }
    val settings by a.app.store.settings.collectAsStateWithLifecycle()
    val descending = playlist && settings.descending(id)
    Column(Modifier.fillMaxSize()) {
        TopBar("", a.nav::back) {
            if (playlist && state is Load.Ready) {
                // A playlist sorts by one thing: when each song was added (↑ oldest first, ↓ newest first).
                SortButton(PLAYLIST_SORT, SortState("added", descending)) { sort ->
                    a.app.store.update { it.copy(playlistDescending = it.playlistDescending + (id to sort.descending)) }
                }
            }
            if (state is Load.Ready) {
                DownloadAllButton(state.value.tracks, if (playlist) "playlist" else "album")
                IconButton(onClick = { favorite = !favorite; a.setFavorite(id, favorite) }) {
                    Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favorite", tint = if (favorite) C.p.danger else C.p.textDim)
                }
                IconButton(onClick = { a.mediaMenu = state.value.media }) { Icon(Icons.Rounded.MoreHoriz, "More", tint = C.p.textDim) }
            }
        }
        Loaded(state, retry) { loaded ->
            val c = if (playlist) remember(loaded, descending) { loaded.copy(tracks = orderPlaylist(loaded.tracks, descending)) } else loaded
            val source = PlaybackSource(if (playlist) "Playlist" else "Album", c.media.title, id)
            val play = trackClick(c.tracks, source)
            val click: (Int) -> Unit = { i -> if (playlist) a.app.recordPlaylist(id, played = true); play(i) }
            fun playAll(shuffle: Boolean) {
                if (playlist && c.tracks.isNotEmpty()) a.app.recordPlaylist(id, played = true)
                a.player.play(c.tracks, shuffle = shuffle, source = source)
            }
            val multiDisc = !playlist && c.tracks.mapNotNull { it.disc }.distinct().size > 1
            LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                item {
                    FadeIn {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Gutter), horizontalAlignment = Alignment.CenterHorizontally) {
                            Cover(c.media.imageUrl, Modifier.size(232.dp), RoundedCornerShape(Radius.l))
                            Spacer(Modifier.height(Space.l))
                            Text(
                                c.media.title, color = C.p.text, style = Typo.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            if (!playlist && c.media.subtitle.isNotEmpty()) {
                                Text(
                                    c.media.subtitle, color = C.p.accentInk, style = Typo.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    modifier = Modifier.clip(RoundedCornerShape(Radius.s)).clickable(enabled = c.media.artistId != null) {
                                        c.media.artistId?.let { a.nav.go(Route.Artist(it)) }
                                    }.padding(Space.xs),
                                )
                            }
                            val meta = listOfNotNull(
                                // Jellyfin fills playlists' genres with odd values, so only albums show them.
                                if (playlist) null else c.genres.take(2).joinToString(", ").ifEmpty { null },
                                c.media.year?.toString(),
                                if (c.tracks.size == 1) "1 track" else "${c.tracks.size} tracks",
                                formatLength(c.durationMs),
                            ).joinToString(" · ")
                            Dim(meta, Modifier.padding(top = if (!playlist && c.media.subtitle.isNotEmpty()) 0.dp else Space.xs))
                            if (c.overview.isNotBlank()) Overview(c.overview)
                            Spacer(Modifier.height(Space.l))
                            PlayShuffle({ playAll(false) }, { playAll(true) })
                            Spacer(Modifier.height(Space.s))
                        }
                    }
                }
                if (c.tracks.isEmpty()) item { Dim("This ${if (playlist) "playlist" else "album"} is empty", Modifier.padding(Gutter)) }
                itemsIndexed(c.tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
                    if (multiDisc && t.disc != null && (i == 0 || c.tracks[i - 1].disc != t.disc)) {
                        SubHeader("Disc ${t.disc}")
                    }
                    TrackRow(
                        t, p.trackId == t.id, p.isPlaying, { click(i) },
                        { a.trackMenu = TrackMenu(t, if (playlist) id else null) { Memo.drop(key); Memo.drop("playlists"); retry() } },
                        number = if (playlist) null else t.number ?: (i + 1),
                        showArt = playlist,
                        subtitle = if (playlist) t.artist else if (t.artist != c.media.subtitle) t.artist else "",
                    )
                }
            }
        }
    }
}

private val PLAYLIST_SORT = listOf(SortOption("added", "Date added"))

@Composable
private fun Overview(text: String) {
    var open by remember { mutableStateOf(false) }
    Text(
        text, color = C.p.textDim, style = Typo.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        // Centred like the title and meta above it.
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.padding(top = Space.s).animateContentSize().clickable { open = !open },
    )
}

// ---------------------------------------------------------------- artist

@Composable
fun ArtistScreen(id: String) {
    val a = LocalActions.current
    val (state, retry) = load("artist:$id") { a.b.artist(id) }
    val p = playerState()
    Column(Modifier.fillMaxSize()) {
        TopBar("", a.nav::back) {
            if (state is Load.Ready) {
                IconButton(onClick = { a.mediaMenu = state.value.artist }) { Icon(Icons.Rounded.MoreHoriz, "More", tint = C.p.textDim) }
            }
        }
        Loaded(state, retry) { ar ->
            // Tapping a song plays the artist's whole list from that song.
            val source = PlaybackSource("Artist", ar.artist.title, id)
            val click = trackClick(ar.tracks, source)
            LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                item {
                    FadeIn {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Gutter), horizontalAlignment = Alignment.CenterHorizontally) {
                            Cover(ar.artist.imageUrl, Modifier.size(180.dp), CircleShape, Icons.Rounded.Person)
                            Spacer(Modifier.height(Space.l))
                            Text(ar.artist.title, color = C.p.text, style = Typo.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            val meta = listOfNotNull(
                                ar.albums.size.takeIf { it > 0 }?.let { if (it == 1) "1 album" else "$it albums" },
                                ar.tracks.size.takeIf { it > 0 }?.let { if (it == 1) "1 song" else "$it songs" },
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) Dim(meta, Modifier.padding(top = Space.xs))
                            if (ar.overview.isNotBlank()) Overview(ar.overview)
                            Spacer(Modifier.height(Space.l))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                Pill("Play", Icons.Rounded.PlayArrow, modifier = Modifier.weight(1f)) { a.player.play(ar.tracks, source = source) }
                                Pill("Shuffle", Icons.Rounded.Shuffle, modifier = Modifier.weight(1f)) { a.player.play(ar.tracks, shuffle = true, source = source) }
                                Pill("Mix", MixIcon, modifier = Modifier.weight(1f)) { a.playStation(id, ar.artist.title) }
                            }
                        }
                    }
                }
                if (ar.albums.isNotEmpty()) {
                    item(key = "albums") {
                        SectionHeader("Albums")
                        // Under each album its year, not this artist's name again (other artists' names stay).
                        val cards = remember(ar) { ar.albums.map { m -> if (m.subtitle == ar.artist.title) m.copy(subtitle = m.year?.toString().orEmpty()) else m } }
                        Shelf(cards, a::open, { a.mediaMenu = it })
                    }
                }
                if (ar.tracks.isNotEmpty()) {
                    item(key = "songs") { SectionHeader("Songs") }
                    itemsIndexed(ar.tracks, key = { i, t -> "t$i-${t.id}" }) { i, t ->
                        TrackRow(
                            t, p.trackId == t.id, p.isPlaying, { click(i) }, { a.trackMenu = TrackMenu(t) },
                            subtitle = listOf(t.artist.takeIf { it != ar.artist.title }.orEmpty(), t.album).filter { it.isNotEmpty() }.joinToString(" · "),
                        )
                    }
                } else if (ar.albums.isEmpty()) {
                    item { Dim("No songs by this artist", Modifier.padding(Gutter)) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- similar

@Composable
fun SimilarScreen(id: String, title: String) {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val disliked by a.app.disliked.collectAsStateWithLifecycle()
    // A MĒDU Server matches by sound (or genre, and says which); otherwise Jellyfin's Instant Mix.
    val (state, retry) = load("similar:$id:$medu") {
        if (medu) {
            val picks = runCatching { a.b.similar(id, 50) }.onFailure { android.util.Log.w("MEDU", "MĒDU Server: similar failed", it) }.getOrNull()
            if (picks != null && picks.tracks.isNotEmpty()) return@load picks.tracks to picks.bySound
        }
        a.b.instantMix(id) to null
    }
    val p = playerState()
    Column(Modifier.fillMaxSize()) {
        TopBar("Similar to $title", a.nav::back)
        Loaded(state, retry) { (all, bySound) ->
            val list = all.filter { it.id !in disliked }
            if (list.isEmpty()) Message(MixIcon, "No similar tracks found")
            else LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                if (bySound != null) item {
                    Dim(if (bySound) "Sounds like “$title”" else "Same genre as “$title”", Modifier.padding(horizontal = Gutter, vertical = Space.xxs))
                }
                item {
                    PlayShuffle({ a.player.play(list, source = PlaybackSource("Similar to", title)) }, { a.player.play(list, shuffle = true, source = PlaybackSource("Similar to", title)) }, Modifier.padding(Gutter, Space.s, Gutter, Space.s))
                }
                itemsIndexed(list, key = { i, t -> "$i-${t.id}" }) { i, t ->
                    TrackRow(t, p.trackId == t.id, p.isPlaying, { a.player.play(list, i, source = PlaybackSource("Similar to", title)) }, { a.trackMenu = TrackMenu(t) })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- search

@Composable
fun SearchScreen() {
    val a = LocalActions.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<Load<SearchResults>?>(null) }
    // Descriptions ("calm instrumental piano") also go to a MĒDU Server's vibe search.
    var vibe by remember { mutableStateOf<List<Track>>(emptyList()) }
    val medu by a.app.medu.collectAsStateWithLifecycle()
    // For a search's alternative radios: radios you'd like, and the words vibe search knows (fetched once).
    val tasteList = (tasteRadios(a, medu).first as? Load.Ready)?.value.orEmpty()
    val vocabulary = (load("vibe-terms:$medu") {
        if (medu) runCatching { a.b.vibeTerms() }.getOrDefault(emptyList()) else emptyList()
    }.first as? Load.Ready)?.value.orEmpty()
    // Each library has its own recent searches.
    val searchLibrary = a.app.store.settings.collectAsStateWithLifecycle().value.libraryId
    var recent by remember(searchLibrary) { mutableStateOf(a.app.store.recentSearches(searchLibrary)) }
    val focus = remember { FocusRequester() }
    val p = playerState()
    LaunchedEffect(a.nav.searchFocus) {
        if (query.isEmpty() || a.nav.searchFocus > 0) runCatching { focus.requestFocus() }
    }
    // One request round per query: the regular search and (on a MĒDU Server, for every query) the
    // vibe search. The vibe results always go after the regular ones, so nothing already on screen
    // moves when they answer (UI-SPEC V9).
    LaunchedEffect(query, medu) {
        val q = query.trim()
        if (q.length < 2) {
            results = null
            vibe = emptyList()
            return@LaunchedEffect
        }
        delay(300) // wait for typing to pause
        if (results !is Load.Ready) results = Load.Loading
        kotlinx.coroutines.coroutineScope {
            // Not ready (409/503) or failed: the section just stays hidden.
            val sounds: kotlinx.coroutines.Deferred<List<Track>>? =
                if (medu) async { runCatching { a.b.vibe(q, 12).tracks }.getOrDefault(emptyList()) } else null
            val found: Load<SearchResults> = try {
                Load.Ready(a.b.search(q))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Load.Failed(e.message ?: "Search failed")
            }
            val nothingElse = (found as? Load.Ready)?.value?.isEmpty == true
            if (sounds != null && nothingElse) {
                // Nothing else to show: wait for the vibe search rather than flash "No matches".
                vibe = kotlinx.coroutines.withTimeoutOrNull(15_000) { sounds.await() }.orEmpty()
                results = found
            } else {
                vibe = emptyList()
                results = found
                // "Sounds like" goes after the regular results, so its arrival moves nothing on screen.
                if (sounds != null) vibe = sounds.await()
            }
            // Tracks already found by name are not repeated under "Sounds like".
            val named = (found as? Load.Ready)?.value?.tracks.orEmpty().mapTo(HashSet()) { it.id }
            vibe = vibe.filterNot { it.id in named }
        }
    }
    fun saveRecent(q: String) {
        val t = q.trim()
        if (t.length < 2) return
        recent = (listOf(t) + recent.filterNot { it.equals(t, true) }).take(8)
        a.app.store.saveRecentSearches(searchLibrary, recent)
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Search", null)
        FilterField(query, "Tracks, albums, artists, playlists", { query = it }, Modifier.padding(horizontal = Gutter), focus) { saveRecent(query) }
        Spacer(Modifier.height(Space.xs))
        when (val r = results) {
            null -> if (recent.isNotEmpty()) LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                item { SectionHeader("Recent Searches", first = true) }
                items(recent, key = { it }) { q ->
                    ListRow(
                        q, height = Leading.art,
                        leading = { RowIcon(Icons.Rounded.History, C.p.textFaint) },
                        endPadding = IconButtonEdge,
                        trailing = {
                            IconButton(onClick = {
                                recent = recent.filterNot { it == q }
                                a.app.store.saveRecentSearches(searchLibrary, recent)
                            }) {
                                Icon(Icons.Rounded.Close, "Remove recent search: $q", tint = C.p.textFaint,
                                    modifier = Modifier.size(20.dp))
                            }
                        },
                    ) { query = q }
                }
            } else Message(Icons.Rounded.Search, "Search your whole library")
            Load.Loading -> Spinner()
            is Load.Failed -> Message(Icons.Rounded.Refresh, r.message)
            is Load.Ready -> {
                val s = r.value
                fun androidx.compose.foundation.lazy.LazyListScope.vibeSection(first: Boolean) {
                    val list = vibe
                    item(key = "vibe") { SectionHeader("Sounds like “${query.trim()}”", first = first) }
                    itemsIndexed(list, key = { _, t -> "v" + t.id }) { i, t ->
                        TrackRow(t, p.trackId == t.id, p.isPlaying, { saveRecent(query); a.player.play(list, i, source = PlaybackSource("Search", query.trim())) }, { a.trackMenu = TrackMenu(t) })
                    }
                }
                // On a MĒDU Server every search is also a radio (whatever sounds like the words), with
                // matching artists, radios you'd like and sounds the server knows as alternatives.
                val own = if (medu && query.isNotBlank()) stationFromSearch(query).copy(imageUrl = vibe.firstOrNull()?.imageUrl) else null
                val stations = if (own == null) emptyList() else listOf(own) + stationAlternatives(query, s.artists, vocabulary, tasteList)
                val covers = radioCovers(a, stations)
                val radios = stations.map { it.copy(imageUrl = it.imageUrl ?: covers[it.key]) }
                if (s.isEmpty && vibe.isEmpty() && radios.isEmpty()) Message(Icons.Rounded.Search, "No matches for “${query.trim()}”")
                else LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                    if (radios.isNotEmpty()) item(key = "search-radios") {
                        SectionHeader("Mixes", first = true)
                        // Played from a search, any of them is yours.
                        RadioStrip(radios) { saveRecent(query); a.playRadio(it.copy(mine = true)) }
                    }
                    // The first section sits right under the search box, the rest a full section gap apart.
                    val order = listOf(false, s.artists.isNotEmpty(), s.albums.isNotEmpty(), s.playlists.isNotEmpty(), s.tracks.isNotEmpty())
                    val lead = if (radios.isNotEmpty()) -2 else order.indexOf(true)
                    if (s.artists.isNotEmpty()) item { SectionHeader("Artists", first = lead == 1); Shelf(s.artists, { saveRecent(query); a.open(it) }, { a.mediaMenu = it }, Card.smallArtist) }
                    if (s.albums.isNotEmpty()) item { SectionHeader("Albums", first = lead == 2); Shelf(s.albums, { saveRecent(query); a.open(it) }, { a.mediaMenu = it }, Card.small) }
                    if (s.playlists.isNotEmpty()) item { SectionHeader("Playlists", first = lead == 3); Shelf(s.playlists, { saveRecent(query); a.open(it) }, { a.mediaMenu = it }, Card.small) }
                    if (s.tracks.isNotEmpty()) {
                        item { SectionHeader("Tracks", first = lead == 4) }
                        itemsIndexed(s.tracks, key = { _, t -> "t" + t.id }) { i, t ->
                            TrackRow(t, p.trackId == t.id, p.isPlaying, { saveRecent(query); a.player.play(s.tracks, i, source = PlaybackSource("Search", query.trim())) }, { a.trackMenu = TrackMenu(t) })
                        }
                    }
                    // Descriptions on a MĒDU Server: tracks that sound like it, after the regular matches (UI-SPEC V9).
                    if (vibe.isNotEmpty()) vibeSection(first = lead == -1)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- favorites / history

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FavoritesScreen() {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val (state, retry) = load("favorites:$medu") { a.b.favorites() }
    val p = playerState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Favorites", a.nav::back) {
            IconButton(onClick = retry) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
        }
        Row(Modifier.padding(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            listOf("Tracks", "Albums", "Artists", "Playlists").forEachIndexed { i, label ->
                Chip(label, tab == i) { tab = i }
            }
        }
        Spacer(Modifier.height(Space.s))
        Loaded(state, retry) { f ->
            when (tab) {
                0 -> if (f.tracks.isEmpty()) Message(Icons.Rounded.FavoriteBorder, "Tracks you favorite appear here")
                else LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                    item { PlayShuffle({ a.player.play(f.tracks, source = PlaybackSource("Library", "Favorites")) }, { a.player.play(f.tracks, shuffle = true, source = PlaybackSource("Library", "Favorites")) }, Modifier.padding(Gutter, Space.s, Gutter, Space.s)) }
                    itemsIndexed(f.tracks, key = { _, t -> t.id }) { i, t ->
                        TrackRow(t, p.trackId == t.id, p.isPlaying, { a.player.play(f.tracks, i, source = PlaybackSource("Library", "Favorites")) }, { a.trackMenu = TrackMenu(t) { retry() } })
                    }
                }
                else -> {
                    val list = when (tab) { 1 -> f.albums; 2 -> f.artists; else -> f.playlists }
                    if (list.isEmpty()) Message(Icons.Rounded.FavoriteBorder, "Nothing here yet")
                    else MediaGrid(list)
                }
            }
        }
    }
}

@Composable
private fun MediaGrid(list: List<Media>) {
    val a = LocalActions.current
    BoxWithConstraints {
        val cols = gridColumns(maxWidth)
        val size = gridCard(maxWidth, cols)
        LazyVerticalGrid(
            GridCells.Fixed(cols),
            contentPadding = PaddingValues(start = Gutter, end = Gutter, top = Space.s, bottom = Space.xl + LocalChromePad.current),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            items(list, key = { it.id }) { m -> MediaCard(m, size, { a.open(m) }, { a.mediaMenu = m }) }
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (selected) C.p.onAccent else C.p.text,
        style = Typo.labelLarge,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) C.p.accent else C.p.raised)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.m + Space.xxs, vertical = Space.s),
    )
}

/** Radios you'd like: what the server says this listener is into (a failure just leaves none). */
@Composable
private fun tasteRadios(a: Actions, medu: Boolean) = load("taste:$medu") {
    if (medu) runCatching { a.b.taste().map(::stationFromPill) }
        .onFailure { android.util.Log.w("MEDU", "MĒDU Server: taste failed", it) }.getOrDefault(emptyList())
    else emptyList()
}

/** The cover of the best match for each sound radio without one, fetched in the background. */
@Composable
private fun radioCovers(a: Actions, stations: List<SavedStation>): Map<String, String> {
    val covers = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    val missing = stations.filter { it.kind == "vibe" && it.imageUrl == null }.map { it.key }
    LaunchedEffect(missing) {
        kotlinx.coroutines.coroutineScope {
            for (st in stations.filter { it.kind == "vibe" && it.imageUrl == null && it.key !in covers }) launch {
                runCatching { a.b.vibeSteered(st.query, st.steering, 1).tracks.firstOrNull()?.imageUrl }
                    .getOrNull()?.let { covers[st.key] = it }
            }
        }
    }
    return covers
}

/**
 * Radios you made (from a search) and ones from what you're into, then songs to start a radio
 * from, as on the desktop app's Radio page.
 */
@Composable
fun RadioScreen() {
    val a = LocalActions.current
    val medu by a.app.medu.collectAsStateWithLifecycle()
    val disliked by a.app.disliked.collectAsStateWithLifecycle()
    val radios by a.app.store.radios.collectAsStateWithLifecycle()
    val library = a.app.store.settings.collectAsStateWithLifecycle().value.libraryId
    // Only the selected library's radios (All Libraries: every one, from every library).
    val ownRadios = stationsIn(radios[a.app.activityScope()].orEmpty(), library)
    val mineNow = if (medu) ownRadios.filter { it.mine && it.visible } else emptyList()
    // My radios keep the order they had when the page opened: playing one doesn't jump it to the front
    // under your finger. It moves when the page is opened again or refreshed. A radio added or removed
    // (here or on another device) changes which are shown, so the order is taken again then.
    var refreshes by remember { mutableIntStateOf(0) }
    val mineKeys = mineNow.map { it.key }.toSet()
    val mineOrder = remember(a.app.activityScope(), mineKeys, refreshes) { mineNow.map { it.key } }
    val mine = mineOrder.mapNotNull { k -> mineNow.find { it.key == k } }
    LaunchedEffect(medu) { if (medu) a.app.syncRadios() }
    // Retrying refetches, so Refresh gives a new shuffle and new picks.
    val (state, retry) = load("radio:$medu") {
        kotlinx.coroutines.coroutineScope {
            val picks = async {
                val p = if (medu) runCatching { a.b.forYou(12).tracks }.getOrDefault(emptyList()) else emptyList()
                p.ifEmpty { runCatching { a.b.home().suggestions }.getOrDefault(emptyList()) }
            }
            val favorites = async { runCatching { a.b.favorites().tracks.shuffled() }.getOrDefault(emptyList()) }
            // As on desktop, only a failed history load fails the page.
            val recent = async { a.b.history().take(40).shuffled() }
            Triple(picks.await(), favorites.await(), recent.await())
        }
    }
    // Your radios: what the server says this listener is into (its own failure hides just them).
    val (tasteState, retryTaste) = tasteRadios(a, medu)
    val tasteLoaded = (tasteState as? Load.Ready)?.value.orEmpty()
    val saved = ownRadios.filter { it.visible }
    // Sound radios not played yet show the cover of their best match.
    val previews = radioCovers(a, tasteLoaded)
    // Played ones keep the cover of the first song they played.
    val played = saved.associateBy { it.key }
    val taste = tasteLoaded.map { st -> st.copy(imageUrl = played[st.key]?.imageUrl ?: st.imageUrl ?: previews[st.key]) }
    // Saved radios from before covers were kept get one now.
    LaunchedEffect(medu) {
        if (!medu) return@LaunchedEffect
        for (st in saved.filter { it.imageUrl == null }) launch {
            val url = runCatching {
                if (st.kind == "artist") a.b.artist(st.query).artist.imageUrl
                else a.b.vibeSteered(st.query, st.steering, 1).tracks.firstOrNull()?.imageUrl
            }.getOrNull() ?: return@launch
            a.app.store.updateRadios(a.app.activityScope()) { list -> updateStation(list, st) { if (it.imageUrl == null) it.copy(imageUrl = url) else it } }
            a.app.syncRadios()
        }
    }
    val p = playerState()
    Column(Modifier.fillMaxSize()) {
        TopBar("Mix", a.nav::back) {
            IconButton(onClick = { retry(); retryTaste(); refreshes++ }) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
        }
        Dim(
            if (medu) "Mixes keep going as long as you listen. Tap a song to start one from it." else "Tap a song to start a mix from it.",
            Modifier.padding(horizontal = Gutter),
        )
        Spacer(Modifier.height(Space.xs))
        Loaded(state, retry) { (picks, favorites, recent) ->
            fun ok(l: List<Track>) = l.filter { it.id !in disliked }
            val sections = radioSections(medu, ok(picks), ok(favorites), ok(recent))
            if (sections.isEmpty() && mine.isEmpty() && taste.isEmpty()) Message(MixIcon, "No mixes yet: play or favourite some songs")
            else LazyColumn(Modifier.testTag("radio-list"), contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                if (mine.isNotEmpty()) item(key = "my-radios") {
                    SectionHeader("My mixes", first = true)
                    RadioGrid(mine, a::playRadio) { a.forgetRadio(it) }
                }
                if (medu) item(key = "radios-you-d-like") {
                    SectionHeader("Mixes you'd like", first = mine.isEmpty())
                    when {
                        taste.isNotEmpty() -> RadioGrid(taste, a::playRadio)
                        tasteState is Load.Loading -> Dim("Finding what you're into…", Modifier.padding(horizontal = Gutter))
                        else -> Dim("Listen to and like some songs, and mixes for what you're into appear here.", Modifier.padding(horizontal = Gutter))
                    }
                }
                for (s in sections) {
                    item(key = "title-${s.title}") { SectionHeader(s.title, first = s === sections.first() && !medu && mine.isEmpty()) }
                    items(s.tracks, key = { t -> "${s.title}-${t.id}" }) { t ->
                        TrackRow(t, p.trackId == t.id, p.isPlaying, { a.playStation(t.id, t.title, seed = t) }, { a.trackMenu = TrackMenu(t) })
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryScreen() {
    val a = LocalActions.current
    val (state, retry) = load("history") { a.b.history() }
    val p = playerState()
    Column(Modifier.fillMaxSize()) {
        TopBar("History", a.nav::back) {
            IconButton(onClick = retry) { Icon(Icons.Rounded.Refresh, "Refresh", tint = C.p.textDim) }
        }
        Loaded(state, retry) { list ->
            if (list.isEmpty()) Message(Icons.Rounded.History, "Tracks you play appear here")
            else LazyColumn(contentPadding = PaddingValues(bottom = Space.xl + LocalChromePad.current)) {
                itemsIndexed(list, key = { i, t -> "$i-${t.id}" }) { i, t ->
                    TrackRow(t, p.trackId == t.id, p.isPlaying, { a.player.play(list, i, source = PlaybackSource("Library", "History")) }, { a.trackMenu = TrackMenu(t) })
                }
            }
        }
    }
}
