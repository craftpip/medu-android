package pe.boniface.medu.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.foundation.layout.padding
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.player.PlayerUi

/** Now Playing and its queue in the states of docs/UI-SPEC.md, and its alignment rules. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-hdpi", application = android.app.Application::class)
class NowPlayingScreenshotTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: AppContainer
    private lateinit var actions: Actions

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        fakeCovers(ctx)
        app = AppContainer(ctx)
        // A MĒDU Server, as in the app whenever it follows or shows the last state (Devices button,
        // device line and volume slots); plain Jellyfin has its own goldens.
        app.showBackendForTests(null, medu = true)
    }

    @Composable
    private fun WithApp(dark: Boolean, content: @Composable () -> Unit) {
        val scope = rememberCoroutineScope()
        val currentActions = androidx.compose.runtime.remember { Actions(Nav(), app, scope, SnackbarHostState()).also { actions = it } }
        CompositionLocalProvider(LocalActions provides currentActions) { Themed(dark, content) }
    }

    private fun shot(dir: String, name: String, dark: Boolean = true, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(dark, content) }
        compose.mainClock.advanceTimeBy(800)
        compose.onRoot().captureRoboImage("src/test/screenshots/$dir/$name.png")
    }

    private fun np(name: String, state: PlayerUi, dark: Boolean = true) = shot("now-playing", name, dark) { NowPlaying(state) {} }
    private fun queue(name: String, state: PlayerUi, dark: Boolean = true) = shot("queue", name, dark) {
        // Inside Now Playing's gutter, as in the app.
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(horizontal = pe.boniface.medu.ui.design.Gutter)) { QueueView(state) }
    }

    /** Dragging a song's grip down past the next song puts it under that song, there and then. */
    @Test fun draggingAGripMovesTheSong() {
        compose.setContent { WithApp(true) { QueueView(Fixtures.local().copy(queue = listOf(Fixtures.song, Fixtures.next, Fixtures.long, Fixtures.noArt))) } }
        fun top(text: String) = compose.onNodeWithText(text, substring = true).getBoundsInRoot().top
        assertTrue(top("Kesariya") < top("Tum Hi Ho"))
        val row = top("Tum Hi Ho") - top("Kesariya")
        // While a song is held the list checks its edges every frame: the clock is stepped by hand.
        compose.mainClock.autoAdvance = false
        compose.onAllNodesWithTag("queue-grip", useUnmergedTree = true)[0].performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f, viewConfiguration.touchSlop + 2f))
            moveBy(androidx.compose.ui.geometry.Offset(0f, row.toPx() * 0.8f))
        }
        compose.mainClock.advanceTimeBy(400)
        assertTrue("the dragged song did not go under the next one", top("Kesariya") > top("Tum Hi Ho"))
    }

    @Test fun playlistSource() = np("playlist-source", Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Playlist", "Evening favorites", "p1")))
    @Test fun albumSource() = np("album-source", Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Album", "Time To Reboot", "a1")))
    @Test fun radioSource() = np("radio-source", Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Mix", "Late night"), radio = true))

    @Test fun sourceReplacesDeviceAndAlbumInHeader() {
        val shown = mutableStateOf(Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Playlist", "Evening favorites", "p1")))
        compose.setContent { WithApp(true) { NowPlaying(shown.value) {} } }
        compose.onNodeWithTag("np-source").assertExists()
        compose.onNodeWithText("Evening favorites").assertExists()
        shown.value = shown.value.copy(track = Fixtures.long, index = 1)
        compose.waitForIdle()
        compose.onNodeWithText("Evening favorites").assertExists()
        shown.value = Fixtures.following()
        compose.waitForIdle()
        compose.onNodeWithText("PLAYING ON DESKTOP").assertDoesNotExist()
        compose.onNodeWithTag("np-source").assertDoesNotExist()
    }

    @Test fun destinationUsesTwoThirdsAndOpensCombinedPicker() {
        compose.setContent { WithApp(true) { NowPlaying(Fixtures.following()) {} } }
        val destination = compose.onNodeWithTag("playback-destination", useUnmergedTree = true).getBoundsInRoot()
        val queue = compose.onNodeWithTag("queue-action", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(kotlin.math.abs(((destination.right - destination.left) + pe.boniface.medu.ui.design.Space.s - (queue.right - queue.left) * 2).value) < 1f)
        compose.onNodeWithText("Desktop").assertExists()
        compose.onNodeWithText("Phone speaker").assertDoesNotExist()
        compose.onNodeWithTag("playback-destination").performClick()
        compose.runOnIdle {
            assertTrue(actions.devices?.includeOutputs == true)
            val sheet = actions.devices!!.palette!!
            assertEquals(androidx.compose.ui.graphics.Color.White, sheet.text)
            assertEquals(androidx.compose.ui.graphics.lerp(sheet.bg, androidx.compose.ui.graphics.Color.White, 0.06f), sheet.menu)
        }
    }

    @Test fun titleAndArtistStartAtTheLeftGutter() {
        compose.setContent { WithApp(true) { NowPlaying(Fixtures.local()) {} } }
        val title = compose.onNodeWithTag("np-title", useUnmergedTree = true).getBoundsInRoot()
        val artist = compose.onNodeWithTag("np-artist", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(pe.boniface.medu.ui.design.Gutter, title.left)
        assertEquals(title.left, artist.left)
        val volumeSlot = compose.onNodeWithTag("np-volume-space", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(36f, (volumeSlot.bottom - volumeSlot.top).value, 0.1f)
        compose.onNodeWithTag("destination-volume").assertDoesNotExist()
    }

    /**
     * The bar and the line under it never change height between a song (playing, buffering, with
     * an error) and a station, so switching never moves the title or the buttons.
     */
    @Test fun barBlockKeepsItsHeightInEveryState() = barBlockSteady()

    /** The same with large text, where a line of times is taller than at the default size. */
    @Test @Config(fontScale = 1.3f) fun barBlockKeepsItsHeightWithLargeText() = barBlockSteady()

    private fun barBlockSteady() {
        val station = Fixtures.following().let { it.copy(remote = it.remote!!.copy(fm = pe.boniface.medu.data.TunedStation("fm1", "Bravo", "88.8"))) }
        val states = listOf(
            Fixtures.local(),
            Fixtures.local(playing = false, buffering = true),
            Fixtures.local(playing = false, error = "Can't play this track (io network connection failed)"),
            station,
            Fixtures.following(),
        )
        // Every state side by side, each a whole screen, so they are measured in one layout.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WithApp(true) {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.wrapContentWidth(unbounded = true)) {
                    for (s in states) androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.requiredSize(400.dp, 860.dp)) { NowPlaying(s) {} }
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
        fun tops(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
            .map { with(compose.density) { it.boundsInRoot.top.toDp() to it.boundsInRoot.height.toDp() } }
        assertEquals(1, tops("np-live").size)
        for (tag in listOf("np-bar-block", "np-controls", "np-title")) {
            val all = tops(tag)
            assertEquals(states.size, all.size)
            assertEquals("$tag moved or changed height between states", 1, all.distinct().size)
        }
    }

    @Test fun queueFadeNeverMovesThePlayer() {
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(true) { NowPlaying(Fixtures.local()) {} } }
        compose.mainClock.advanceTimeBy(800)
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
        val body = bounds("np-body")
        val controls = bounds("np-controls")
        val art = bounds("np-art")
        compose.onNodeWithTag("queue-action").performClick()
        for (step in listOf(16L, 64L, 64L)) {
            compose.mainClock.advanceTimeBy(step)
            assertEquals("queue opening changed the artwork area", body, bounds("np-body"))
            assertEquals("queue opening moved the controls", controls, bounds("np-controls"))
            assertEquals("outgoing artwork moved before fading", art, bounds("np-art"))
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("queue-action").performClick()
        for (step in listOf(16L, 64L, 300L)) {
            compose.mainClock.advanceTimeBy(step)
            assertEquals("queue closing changed the artwork area", body, bounds("np-body"))
            assertEquals("queue closing moved the controls", controls, bounds("np-controls"))
            assertEquals("returning artwork moved", art, bounds("np-art"))
        }
    }

    @Test fun localPlaying() = np("local-playing", Fixtures.local())
    @Test fun localNoAlbum() = np("local-no-album", Fixtures.local(Fixtures.song.copy(album = "", albumId = null)))
    @Test @Config(qualifiers = "w360dp-h640dp-hdpi") fun smallPhone() = np("small-phone", Fixtures.local())
    @Test @Config(qualifiers = "w360dp-h640dp-hdpi") fun smallPhoneFollowing() = np("small-phone-following", Fixtures.following(Fixtures.long))
    @Test @Config(qualifiers = "w412dp-h960dp-hdpi") fun tallPhone() = np("tall-phone", Fixtures.local())
    @Test fun localPausedNoBadge() = np("local-paused-no-badge", Fixtures.local(playing = false, quality = null))
    @Test fun localBuffering() = np("local-buffering", Fixtures.local(playing = false, buffering = true, quality = null))
    @Test fun localError() = np("local-error", Fixtures.local(playing = false, error = "Can't play this track (io network connection failed)"))
    @Test fun localLongNoArt() = np("local-long-no-art", Fixtures.local(Fixtures.long))
    @Test fun following() = np("following", Fixtures.following())
    @Test fun followingLongName() = np("following-long-name", Fixtures.following(Fixtures.long, name = "Living-room PC with a very long name"))
    /** A station (here the one another device is on): the station under the top line, no heart, no menu. */
    @Test fun station() = np("station", Fixtures.following().let { it.copy(remote = it.remote!!.copy(fm = pe.boniface.medu.data.TunedStation("fm1", "Bravo", "92.3"))) })
    @Test fun lastState() = np("last-state", Fixtures.lastState())
    @Test fun lastStateResuming() = np("last-state-resuming", Fixtures.lastState(resuming = true))
    @Test fun localLight() = np("local-playing-light", Fixtures.local(), dark = false)
    @Test fun followingLight() = np("following-light", Fixtures.following(), dark = false)
    /** Plain Jellyfin: no Devices button, no reserved device line or volume row (UI-SPEC V3). */
    @Test fun jellyfinLocal() { app.showBackendForTests(null, medu = false); np("jellyfin-local-playing", Fixtures.local()) }
    @Test fun jellyfinLocalLight() { app.showBackendForTests(null, medu = false); np("jellyfin-local-playing-light", Fixtures.local(), dark = false) }

    @Test fun fmQueueHidesTrackLength() {
        val fm = mutableStateOf(pe.boniface.medu.player.FmUi())
        compose.setContent { WithApp(true) { QueueView(Fixtures.local(), fm.value) } }
        compose.onNodeWithText(formatTime(Fixtures.song.durationMs)).assertExists()
        fm.value = pe.boniface.medu.player.FmUi(liveId = "fm1", name = "Honey FM")
        compose.waitForIdle()
        compose.onNodeWithTag("on-air").assertExists()
        compose.onNodeWithText(formatTime(Fixtures.song.durationMs)).assertDoesNotExist()
    }

    @Test fun queueLocal() = queue("local", Fixtures.local().copy(queue = listOf(Fixtures.song, Fixtures.next, Fixtures.long, Fixtures.noArt)))
    @Test fun queueLocalOnlyCurrent() = queue("local-only-current", Fixtures.local().copy(queue = listOf(Fixtures.song)))
    @Test fun queueFollowingBeforeFetch() = queue("following-before-fetch", Fixtures.following())
    /** More than fits: the rows fade out at the bottom instead of being cut off. */
    @Test fun queueLong() = queue("local-long", Fixtures.local().copy(queue = listOf(Fixtures.song) + List(16) { i -> listOf(Fixtures.next, Fixtures.long, Fixtures.noArt)[i % 3] }))
    @Test fun queueLight() = queue("local-light", Fixtures.local().copy(queue = listOf(Fixtures.song, Fixtures.next)), dark = false)

    /** The heart is centred on title + artist, and art, title and heart stay put in every state. */
    @Test
    fun titleBlockAndHeartNeverMove() {
        val shown = mutableStateOf(Fixtures.local())
        compose.setContent { WithApp(true) { NowPlaying(shown.value) {} } }
        fun b(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
        val states = listOf(Fixtures.local(), Fixtures.following(), Fixtures.lastState(), Fixtures.local(quality = null, buffering = true, playing = false))
        val all = states.map { s ->
            shown.value = s
            compose.waitForIdle()
            Triple(b("np-art"), b("np-title"), b("np-heart"))
        }
        for ((i, r) in all.withIndex()) {
            val (_, title, heart) = r
            val off = (heart.top + heart.bottom) / 2 - (title.top + title.bottom) / 2
            assertTrue("state $i: heart is $off off the title block's centre", off.value in -1f..1f)
            assertEquals("state $i: art moved", all[0].first, r.first)
            assertEquals("state $i: title moved", all[0].second, r.second)
            assertEquals("state $i: heart moved", all[0].third, r.third)
        }
    }

    // ------------------------------------------------------------ Orbits (a still in place of the GPU picture)

    private fun orbits(state: PlayerUi, dark: Boolean = true) {
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(dark) { CompositionLocalProvider(LocalOrbitsStill provides true) { NowPlaying(state) {} } } }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("np-art").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test fun orbitsSong() {
        orbits(Fixtures.local())
        compose.onRoot().captureRoboImage("src/test/screenshots/now-playing/orbits-song.png")
    }

    @Test fun orbitsPaused() {
        orbits(Fixtures.local(playing = false, quality = null))
        compose.onRoot().captureRoboImage("src/test/screenshots/now-playing/orbits-paused.png")
    }

    @Test fun orbitsStation() {
        orbits(Fixtures.following().let { it.copy(remote = it.remote!!.copy(fm = pe.boniface.medu.data.TunedStation("fm1", "Bravo", "92.3"))) })
        compose.onRoot().captureRoboImage("src/test/screenshots/now-playing/orbits-station.png")
    }

    /** The title never jumps: it glides down in small steps to its place over the bar, and back up exactly where it was. */
    @Test fun orbitsTitleGlidesAndComesBack() {
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(true) { CompositionLocalProvider(LocalOrbitsStill provides true) { NowPlaying(Fixtures.local()) {} } } }
        compose.mainClock.advanceTimeBy(800)
        fun title() = compose.onNodeWithTag("np-title", useUnmergedTree = true).getBoundsInRoot()
        fun b(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
        val start = title()
        val barStart = b("np-bar-motion")
        val playStart = b("np-play")
        compose.onNodeWithTag("np-art").performTouchInput { doubleClick() }
        val tops = mutableListOf(start.top.value)
        repeat(60) {
            compose.mainClock.advanceTimeBy(16)
            tops += title().top.value
        }
        val target = compose.onNodeWithTag("np-orbits-title", useUnmergedTree = true).getBoundsInRoot()
        assertEquals("ends over the bar", target.top.value, tops.last(), 1f)
        assertEquals("stays at the left gutter", start.left, title().left)
        assertTrue("glides down", tops.last() > start.top.value + 100f)
        for (k in 1 until tops.size) {
            assertTrue("moved up at frame $k", tops[k] >= tops[k - 1] - 0.5f)
            assertTrue("jumped ${tops[k] - tops[k - 1]}dp at frame $k", tops[k] - tops[k - 1] < 40f)
        }
        compose.onNodeWithTag("np-orbits").assertExists()
        // The seek bar's line band lies on the thin bar, and the play button on the round one.
        fun near(what: String, want: Float, got: Float) = assertEquals(what, want, got, 1f)
        val bar = b("np-bar-motion")
        val thin = b("np-orbits-bar")
        near("bar left", thin.left.value, bar.left.value)
        near("bar right", thin.right.value, bar.right.value)
        near("bar top", thin.top.value, bar.top.value)
        val play = b("np-play")
        val round = b("np-orbits-play")
        near("play left", round.left.value, play.left.value)
        near("play top", round.top.value, play.top.value)
        near("play size", round.right.value - round.left.value, play.right.value - play.left.value)
        // Double-tap the picture to go back: all three come back exactly where they were.
        compose.onRoot().performTouchInput { doubleClick(center.copy(y = height * 0.3f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(start, title())
        assertEquals(barStart, b("np-bar-motion"))
        assertEquals(playStart, b("np-play"))
        compose.onNodeWithTag("np-orbits").assertDoesNotExist()
    }

    /** A queue row part way through a swipe (past the line), and the Undo left in a removed one's place. */
    @Test fun queueSwipe() = shot("queue", "swipe") {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(horizontal = pe.boniface.medu.ui.design.Gutter)) {
            SwipeRemoveRow({}, previewOffset = -560f) { QueueRowPreview(Fixtures.next) }
            SwipeRemoveRow({}, previewOffset = 180f) { QueueRowPreview(Fixtures.long) }
            QueueUndo(Fixtures.noArt.title, {})
            QueueRowPreview(Fixtures.song)
        }
    }

    /** A title in another script (Japanese here) sits exactly where a Latin one does, in the player and in Orbits. */
    @Test fun aJapaneseTitleSitsWhereALatinOneDoes() {
        val latin = Fixtures.local()
        val mixed = Fixtures.local(Fixtures.song.copy(title = "Illusionary Daytime 幻想の昼下がり", album = "幻想の昼下がり", artist = "ユリカ & Lazer"))
        val shown = mutableStateOf(latin)
        compose.mainClock.autoAdvance = false
        compose.setContent { WithApp(true) { CompositionLocalProvider(LocalOrbitsStill provides true) { NowPlaying(shown.value) {} } } }
        compose.mainClock.advanceTimeBy(800)
        fun b(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
        val tags = listOf("np-title", "np-play", "np-bar-motion", "np-orbits-title", "np-orbits-play", "np-orbits-bar")
        fun both(): List<Map<String, DpRect>> = listOf(latin, mixed).map { s ->
            shown.value = s
            compose.mainClock.advanceTimeBy(1_000)
            tags.filter { compose.onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.associateWith { b(it) }
        }
        val player = both()
        assertEquals("in the player", player[0], player[1])
        compose.onNodeWithTag("np-art").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(1_000)
        // Title, play button and bar: the same places whatever the title's script.
        val orbits = both()
        assertEquals("in Orbits", orbits[0], orbits[1])
        assertEquals(orbits[1]["np-orbits-title"]!!.top.value, orbits[1]["np-title"]!!.top.value, 0.5f)
        assertEquals(orbits[1]["np-orbits-play"]!!.top.value, orbits[1]["np-play"]!!.top.value, 0.5f)
        // And back.
        compose.onRoot().performTouchInput { doubleClick(center.copy(y = height * 0.3f)) }
        compose.mainClock.advanceTimeBy(1_000)
        val back = both()
        assertEquals("back in the player", back[0], back[1])
        assertEquals(player[0], back[0])
    }
}
