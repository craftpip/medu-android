package pe.boniface.medu.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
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
        val actions = androidx.compose.runtime.remember { Actions(Nav(), app, scope, SnackbarHostState()) }
        CompositionLocalProvider(LocalActions provides actions) { Themed(dark, content) }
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

    @Test fun queueLocal() = queue("local", Fixtures.local().copy(queue = listOf(Fixtures.song, Fixtures.next, Fixtures.long, Fixtures.noArt)))
    @Test fun queueLocalOnlyCurrent() = queue("local-only-current", Fixtures.local().copy(queue = listOf(Fixtures.song)))
    @Test fun queueFollowingBeforeFetch() = queue("following-before-fetch", Fixtures.following())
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
}
