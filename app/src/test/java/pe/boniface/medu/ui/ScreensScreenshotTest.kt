package pe.boniface.medu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.ArtistPage
import pe.boniface.medu.data.Collection
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind

/**
 * The browsing screens, the Devices sheet and the track menu against [FakeServer], in light and
 * dark (docs/UI-SPEC.md §5–§13). Images: `src/test/screenshots/screens/`.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-hdpi", application = android.app.Application::class)
class ScreensScreenshotTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun themes(): List<Array<Any>> = listOf(arrayOf(true), arrayOf(false))
    }

    @get:Rule val compose = createComposeRule()
    private lateinit var app: AppContainer

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        fakeCovers(ctx)
        Memo.clear()
        app = AppContainer(ctx)
    }

    private fun server(medu: Boolean = true, setup: FakeServer.() -> Unit = {}) = FakeServer(medu).apply(setup).also {
        app.showBackendForTests(it.backend, medu)
    }

    @Composable
    private fun WithApp(dark: Boolean, bg: Boolean = true, content: @Composable () -> Unit) {
        val scope = rememberCoroutineScope()
        val actions = remember { Actions(Nav(), app, scope, SnackbarHostState()) }
        CompositionLocalProvider(LocalActions provides actions) {
            MeduTheme(theme = if (dark) 2 else 1, accent = 0) {
                Column(Modifier.fillMaxSize().then(if (bg) Modifier.background(C.p.bg) else Modifier)) { content() }
            }
        }
    }

    /** One screen in this run's theme: `<name>-dark.png` or `<name>-light.png`. */
    private fun both(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(dark) { content() } }
        compose.mainClock.advanceTimeBy(100)
        before()
        // Past the debounces, the Home settle wait and every fade.
        compose.mainClock.advanceTimeBy(2_500)
        compose.onRoot().captureRoboImage("src/test/screenshots/screens/$name-${if (dark) "dark" else "light"}.png")
    }

    // ------------------------------------------------------------ Home

    @Test fun homeMedu() { server(); both("home-medu") { HomeScreen() } }
    @Test fun homeJellyfin() { server(medu = false); both("home-jellyfin") { HomeScreen() } }

    // ------------------------------------------------------------ Library

    @Test fun libraryMedu() { server(); both("library-medu") { LibraryScreen() } }
    @Test fun libraryJellyfin() { server(medu = false); both("library-jellyfin") { LibraryScreen() } }

    // ------------------------------------------------------------ Artist: albums row, then every song

    @Test fun artist() {
        server {
            artists["ar1"] = ArtistPage(
                ScreenData.artistCards[0], ScreenData.tracks.filter { it.artistId == "ar1" } + ScreenData.tracks.take(3),
                ScreenData.albums.take(4), "Lazer Boomerang is a synthwave duo from Lisbon. Their records mix analog synths with live drums, and every album tells one long night-time story.",
            )
        }
        both("artist") { ArtistScreen("ar1") }
    }

    @Test fun artistNoAlbumsLongName() {
        server {
            artists["ar9"] = ArtistPage(
                Media("ar9", MediaKind.Artist, "The Extraordinarily Long-Named Philharmonic Orchestra of Somewhere"),
                ScreenData.tracks.take(3), emptyList(),
            )
        }
        both("artist-no-albums") { ArtistScreen("ar9") }
    }

    // ------------------------------------------------------------ Album / Playlist

    @Test fun albumCompilation() {
        server {
            // Mixed subtitles (feat. tracks) and two discs: every row is the same height (V8).
            albums["al1"] = Collection(
                ScreenData.albums[0], ScreenData.tracks.mapIndexed { i, t -> t.copy(disc = if (i < 4) 1 else 2, number = i % 4 + 1) },
                genres = listOf("Synthwave", "Electronic"),
            )
        }
        both("album") { CollectionScreen("al1", playlist = false) }
    }

    @Test fun playlist() {
        server {
            albums["pl1"] = Collection(ScreenData.playlists[0], ScreenData.tracks, overview = "Songs for the long drive north.")
        }
        both("playlist") { CollectionScreen("pl1", playlist = true) }
    }

    // ------------------------------------------------------------ Search

    @Test fun searchEmpty() { server(); both("search-empty") { SearchScreen() } }

    @Test fun searchRecents() {
        server()
        app.store.recentSearches = listOf("joji", "calm instrumental piano", "kesariya")
        both("search-recents") { SearchScreen() }
    }

    @Test fun searchRemoveRecent() {
        server()
        app.store.saveRecentSearches(null, listOf("joji", "calm instrumental piano", "kesariya"))
        app.store.saveRecentSearches("other-library", listOf("another search"))
        compose.setContent { WithApp(dark) { SearchScreen() } }
        compose.onNodeWithContentDescription("Remove recent search: joji").performClick()
        compose.onNodeWithText("joji").assertDoesNotExist()
        compose.onNodeWithText("kesariya").assertExists()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(listOf("calm instrumental piano", "kesariya"), app.store.recentSearches(null))
            val restored = pe.boniface.medu.data.Store(ApplicationProvider.getApplicationContext())
            org.junit.Assert.assertEquals(listOf("calm instrumental piano", "kesariya"), restored.recentSearches(null))
            org.junit.Assert.assertEquals(listOf("another search"), restored.recentSearches("other-library"))
        }
        compose.onNodeWithContentDescription("Remove recent search: calm instrumental piano").performClick()
        compose.onNodeWithContentDescription("Remove recent search: kesariya").performClick()
        compose.onNodeWithText("Recent Searches").assertDoesNotExist()
        compose.onNodeWithText("Search your whole library").assertExists()
    }

    @Test fun searchResults() {
        server()
        both("search-results", before = { type("arijit") }) { SearchScreen() }
    }

    @Test fun searchVibe() {
        server()
        both("search-vibe", before = { type("calm music for a rainy night") }) { SearchScreen() }
    }

    /** A description with no title matches: only "Sounds like", right under the search box. */
    @Test fun searchVibeOnly() {
        server { search = { pe.boniface.medu.data.SearchResults() } }
        both("search-vibe-only", before = { type("calm music for a rainy night") }) { SearchScreen() }
    }

    @Test fun searchNoMatches() {
        server { search = { pe.boniface.medu.data.SearchResults() }; vibe = { emptyList() } }
        both("search-no-matches", before = { type("zzqx") }) { SearchScreen() }
    }

    private fun type(q: String) {
        compose.onNode(hasSetTextAction()).performTextInput(q)
        compose.mainClock.advanceTimeBy(400)
    }

    // ------------------------------------------------------------ Settings (tall, to see every group)

    @Config(qualifiers = "w400dp-h2600dp-hdpi")
    @Test fun settingsMedu() {
        server()
        app.store.update { it.copy(deviceName = "Emulator Phone in the living room by the window") }
        both("settings-medu") { SettingsScreen() }
    }

    @Config(qualifiers = "w400dp-h2200dp-hdpi")
    @Test fun settingsJellyfin() { server(medu = false); both("settings-jellyfin") { SettingsScreen() } }

    // ------------------------------------------------------------ Devices sheet

    @Composable
    private fun SheetBody(content: @Composable () -> Unit) {
        Column(Modifier.fillMaxWidth().background(C.p.menu)) { content() }
    }

    private fun devices(name: String, list: List<Device>?, error: String? = null, target: String? = null, active: String? = null, pick: DevicePick = DevicePick()) {
        server()
        both("devices-$name") { SheetBody { DevicesContent(pick, list, error, target, active, {}, {}) } }
    }

    private val all = listOf(ScreenData.desktop, ScreenData.phone, ScreenData.samsung, ScreenData.webOld)

    @Test fun devicesFollowing() = devices("following", all, target = "pc", active = "pc")
    @Test fun devicesLocal() = devices("local", listOf(ScreenData.phone.copy(playing = pe.boniface.medu.data.DevicePlayback(ScreenData.tracks[0], false, 10_000, 5)), ScreenData.desktop.copy(playing = null, active = false), ScreenData.samsung), active = "phone")
    @Test fun devicesLastState() = devices("last-state", listOf(ScreenData.phone, ScreenData.desktop.copy(playing = null, active = false, resume = pe.boniface.medu.data.DevicePlayback(ScreenData.tracks[1], true, 95_000, 12)), ScreenData.samsung))
    @Test fun devicesOnlyThisPhone() = devices("only-phone", listOf(ScreenData.phone))
    @Test fun devicesLoading() = devices("loading", null)
    @Test fun devicesError() = devices("error", null, error = "Couldn't reach music.example.com")
    @Test fun devicesPlayOn() = devices("play-on", all, active = "pc", pick = DevicePick(ScreenData.tracks[2]))

    // ------------------------------------------------------------ Track menu

    @Test fun trackMenuMedu() {
        server()
        both("track-menu-medu") { SheetBody { TrackMenuContent(TrackMenu(ScreenData.tracks[1]), medu = true, done = {}, openPicker = {}, confirmDelete = {}) } }
    }

    @Test fun trackMenuJellyfin() {
        server(medu = false)
        // MĒDU-only rows (Dislike, Play on…) are hidden; from a playlist: Remove from Playlist.
        both("track-menu-jellyfin") {
            SheetBody { TrackMenuContent(TrackMenu(ScreenData.tracks[0].copy(playlistEntryId = "e1"), playlistId = "pl1"), medu = false, done = {}, openPicker = {}, confirmDelete = {}) }
        }
    }

    // ------------------------------------------------------------ Album menu (playlists and artists share it)

    @Test fun albumMenu() {
        server()
        both("album-menu") { SheetBody { MediaMenuContent(ScreenData.albums[0], done = {}, tracks = { emptyList() }) } }
    }
}
