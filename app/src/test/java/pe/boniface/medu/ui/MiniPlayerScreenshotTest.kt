package pe.boniface.medu.ui

import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pe.boniface.medu.player.PlayerUi

/** The mini player in every state of docs/UI-SPEC.md, and its alignment rule. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h120dp-xhdpi", application = android.app.Application::class)
class MiniPlayerScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @org.junit.Before fun covers() = fakeCovers(androidx.test.core.app.ApplicationProvider.getApplicationContext())

    private fun shot(name: String, state: PlayerUi, dark: Boolean = true) {
        // A fixed moment, so animations (the buffering spinner) are drawn the same every run.
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(dark) { MiniPlayerContent(state, { 71_000L }, MiniActions()) } }
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage("src/test/screenshots/mini/$name.png")
    }

    /** As the app shows it: tinted from the cover, in either theme. */
    private fun tinted(name: String, state: PlayerUi, dark: Boolean = true) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(dark) { TintedMiniPlayer(state, { 71_000L }, MiniActions()) } }
        compose.mainClock.advanceTimeBy(1500)
        compose.onRoot().captureRoboImage("src/test/screenshots/mini/$name.png")
    }

    /** A song whose cover link has no picture, after a coloured one: grey, not the last song's colours. */
    @Test fun tintedBrokenArtAfterColour() {
        val state = androidx.compose.runtime.mutableStateOf(Fixtures.local())
        compose.setContent { Themed(true) { TintedMiniPlayer(state.value, { 71_000L }, MiniActions()) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1500)
        state.value = Fixtures.local(Fixtures.song.copy(id = "t9", imageUrl = "broken:t9"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/mini/tinted-broken-after-colour.png")
    }

    @Test fun tintedPlaying() = tinted("tinted-playing", Fixtures.local())
    @Test fun tintedPlayingLight() = tinted("tinted-playing-light", Fixtures.local(), dark = false)
    @Test fun tintedNoArt() = tinted("tinted-no-art", Fixtures.local(Fixtures.noArt))
    @Test fun playlistSource() = shot("playlist-source", Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Playlist", "Evening favorites", "p1")))
    @Test fun localPlaying() = shot("local-playing", Fixtures.local())
    @Test fun localPaused() = shot("local-paused", Fixtures.local(playing = false))
    @Test fun localBuffering() = shot("local-buffering", Fixtures.local(playing = false, buffering = true))
    @Test fun localLongText() = shot("local-long", Fixtures.local(Fixtures.long))
    @Test fun localNoArt() = shot("local-no-art", Fixtures.local(Fixtures.noArt))
    @Test fun localNoArtLight() = shot("local-no-art-light", Fixtures.local(Fixtures.noArt), dark = false)
    @Test fun localNoArtist() = shot("local-no-artist", Fixtures.local(Fixtures.noArtist))
    @Test fun followingNoArtist() = shot("following-no-artist", Fixtures.following(Fixtures.noArtist))
    @Test fun following() = shot("following", Fixtures.following())
    @Test fun followingFmUsesDeviceOnSecondLine() {
        val remote = Fixtures.following().let { it.copy(remote = it.remote!!.copy(
            fm = pe.boniface.medu.data.TunedStation("fm1", "Bravo", "92.3"),
        )) }
        compose.setContent { Themed(true) { MiniPlayerContent(remote, { 71_000L }, MiniActions(), fm = station) } }
        compose.onNodeWithText("Playing on Desktop").assertExists()
        compose.onNodeWithTag("mini-artist").assertDoesNotExist()
        compose.onNodeWithTag("mini-source").assertDoesNotExist()
    }

    @Test fun queueSourceNeverAddsThirdLine() {
        compose.setContent { Themed(true) { MiniPlayerContent(
            Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Playlist", "Evening favorites")),
            { 71_000L }, MiniActions(),
        ) } }
        compose.onNodeWithText(Fixtures.song.artist).assertExists()
        compose.onNodeWithText("Playlist · Evening favorites").assertDoesNotExist()
        compose.onNodeWithTag("mini-source").assertDoesNotExist()
    }

    @Test fun followingPaused() = shot("following-paused", Fixtures.following(playing = false))
    @Test fun followingLong() = shot("following-long", Fixtures.following(Fixtures.long, name = "Living-room PC with a very long name"))
    @Test fun lastState() = shot("last-state", Fixtures.lastState())
    @Test fun lastStateResuming() = shot("last-state-resuming", Fixtures.lastState(resuming = true))
    @Test fun localLight() = shot("local-playing-light", Fixtures.local(), dark = false)
    @Test fun followingLight() = shot("following-light", Fixtures.following(), dark = false)
    @Test fun lastStateLight() = shot("last-state-light", Fixtures.lastState(), dark = false)

    private val station = pe.boniface.medu.player.FmUi(liveId = "fm1", name = "92.3 Bravo", mhz = 92.3f)
    private val marks = listOf(88.9f, 92.3f, 97.5f, 103.1f).map { pe.boniface.medu.player.DialMark(it, it == 92.3f) }

    private fun fmShot(name: String, fm: pe.boniface.medu.player.FmUi, dark: Boolean = true) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(dark) { MiniPlayerContent(Fixtures.local(), { 71_000L }, MiniActions(), fm = fm) } }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/mini/$name.png")
    }

    /** A station on air: "92.3 · LIVE" at the end of the glowing bar, in the bar's own row. */
    @Test fun live() = fmShot("live", station)
    @Test fun liveLight() = fmShot("live-light", station, dark = false)
    /** Scanning: the numbered meter in the bar's place, the needle on the live station. */
    @Test fun liveMeter() = fmShot("live-meter", station.copy(meter = true, needle = 92.3f, marks = marks, station = "Bravo", ready = true))

    /** A station makes the mini player no taller: the same card, with or without the meter, as for a song. */
    @Test
    fun aStationKeepsTheMiniPlayersHeight() {
        val fm = androidx.compose.runtime.mutableStateOf(pe.boniface.medu.player.FmUi())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Themed(true) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("mini")) {
                    MiniPlayerContent(Fixtures.local(), { 71_000L }, MiniActions(), fm = fm.value)
                }
            }
        }
        fun height(): Dp {
            // A change made here, off the composition's thread, is applied before the frames run.
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(1_000)
            return compose.onNodeWithTag("mini", useUnmergedTree = true).getBoundsInRoot().let { it.bottom - it.top }
        }
        val song = height()
        val strip = compose.onNodeWithTag("mini-strip", useUnmergedTree = true).getBoundsInRoot()
        fm.value = station
        assertEquals(song, height())
        // The label sits inside the strip, not under it.
        val label = compose.onNodeWithTag("mini-live", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("label $label outside the strip $strip", label.top >= strip.top && label.bottom <= strip.bottom + 0.5.dp)
        fm.value = station.copy(meter = true, needle = 92.3f, marks = marks, ready = true)
        assertEquals(song, height())
        fm.value = pe.boniface.medu.player.FmUi(meter = true, needle = 95f, marks = marks, ready = true)
        assertEquals(song, height())
    }

    private class Bounds(val art: Pair<Dp, Dp>, val text: Pair<Dp, Dp>, val progress: Dp, val root: Dp)

    private val shown = androidx.compose.runtime.mutableStateOf(Fixtures.local())

    private fun measure(state: PlayerUi): Bounds {
        shown.value = state
        compose.waitForIdle()
        val art = compose.onNodeWithTag("mini-art", useUnmergedTree = true).getBoundsInRoot()
        val text = compose.onNodeWithTag("mini-text", useUnmergedTree = true).getBoundsInRoot()
        val bar = compose.onNodeWithTag("mini-progress", useUnmergedTree = true).getBoundsInRoot()
        val root = compose.onRoot().getBoundsInRoot()
        return Bounds(art.top to art.bottom, text.top to text.bottom, bar.top, root.bottom - root.top)
    }

    private fun centre(p: Pair<Dp, Dp>): Dp = (p.first + p.second) / 2

    /** The text block is centred on the art in every state; the art, bar and card never move. */
    @Test
    fun textBlockIsCentredOnTheArtAndNothingMoves() {
        compose.setContent { Themed(true) { MiniPlayerContent(shown.value, { 71_000L }, MiniActions()) } }
        val states = listOf(Fixtures.local(), Fixtures.local().copy(source = pe.boniface.medu.data.PlaybackSource("Playlist", "Evening favorites")), Fixtures.following(), Fixtures.lastState(), Fixtures.local(buffering = true, playing = false), Fixtures.local(Fixtures.noArtist), Fixtures.following(Fixtures.noArtist))
        val all = states.map(::measure)
        for ((i, b) in all.withIndex()) {
            val off = centre(b.text) - centre(b.art)
            assertTrue("state $i: text centre is $off from the art's", off.value in -1f..1f)
        }
        // Queue sources add no third line; a remote destination replaces the second line.
        assertEquals(all[0].text, all[1].text)
        assertEquals(all[0].text, all[2].text)
        for (b in all.drop(1)) {
            assertEquals(all[0].art, b.art)
            assertEquals(all[0].progress, b.progress)
            assertEquals(all[0].root, b.root)
        }
    }

    /** The left edge of the first song's cover (its pink top half) as drawn, frame by frame; null once it's off screen. */
    private fun coverLefts(frames: Int): List<Int?> = (0 until frames).map {
        compose.mainClock.advanceTimeByFrame()
        coverLeft()
    }

    private fun coverLeft(): Int? {
        // Drawn straight from the view: captureToImage waits for idle, which never comes mid-animation.
        @Suppress("UNCHECKED_CAST")
        val view = (compose as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, androidx.activity.ComponentActivity>).activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        return (0 until bmp.height step 4).mapNotNull { y ->
            (0 until bmp.width).firstOrNull { x ->
                val c = bmp.getPixel(x, y)
                kotlin.math.abs(android.graphics.Color.red(c) - 0xE9) < 12 && kotlin.math.abs(android.graphics.Color.green(c) - 0x1E) < 12 && kotlin.math.abs(android.graphics.Color.blue(c) - 0x63) < 12
            }
        }.minOrNull()
    }

    /** Moves only leftwards (a spring may overshoot a few pixels), and never pops back into view once gone. */
    private fun assertSlidesLeft(start: Int, lefts: List<Int?>) {
        var last = start
        var gone = false
        for ((i, x) in lefts.withIndex()) {
            if (x == null) { gone = true; continue }
            assertTrue("frame $i: the old cover is back after leaving ($lefts)", !gone)
            assertTrue("frame $i jumps right: $last → $x ($lefts)", x <= last + 3)
            last = x
        }
        assertTrue("the old cover never left ($lefts)", gone)
    }

    /** A swipe slides the old track out and the next one in, with no frame jumping back or showing the wrong track. */
    @Test
    fun swipeSlidesWithoutAJump() {
        val state = androidx.compose.runtime.mutableStateOf(Fixtures.local())
        val toNext = { state.value = state.value.copy(track = Fixtures.next, index = 1, durationMs = Fixtures.next.durationMs) }
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(true) { MiniPlayerContent(state.value, { 71_000L }, MiniActions(next = toNext)) } }
        compose.mainClock.advanceTimeBy(100)
        val start = coverLeft()!!
        compose.onNodeWithTag("mini-text", useUnmergedTree = true).performTouchInput { swipeLeft(durationMillis = 120) }
        assertSlidesLeft(start, coverLefts(60))
    }

    /** The Next button (or another device) changing track slides too: the old cover leaves to the left, it isn't swapped in place. */
    @Test
    fun buttonChangeSlidesWithoutAJump() {
        val state = androidx.compose.runtime.mutableStateOf(Fixtures.local())
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(true) { MiniPlayerContent(state.value, { 71_000L }, MiniActions()) } }
        compose.mainClock.advanceTimeBy(100)
        val start = coverLeft()!!
        state.value = state.value.copy(track = Fixtures.next, index = 1, durationMs = Fixtures.next.durationMs)
        val lefts = coverLefts(60)
        assertTrue("first frame: the old cover should still be in place, not swapped (${lefts.first()} vs $start)", lefts.first() != null && lefts.first()!! >= start - 40)
        assertSlidesLeft(start, lefts)
    }
}
