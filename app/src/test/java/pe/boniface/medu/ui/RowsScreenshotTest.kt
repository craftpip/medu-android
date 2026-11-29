package pe.boniface.medu.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pe.boniface.medu.ui.design.IconButtonEdge
import pe.boniface.medu.ui.design.ListRow
import pe.boniface.medu.ui.design.SectionHeader
import pe.boniface.medu.ui.design.SubHeader

/** The shared rows (docs/UI-SPEC.md "Shared rows") in their states, stacked so edges can be compared. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-hdpi", application = android.app.Application::class)
class RowsScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @Before fun covers() = fakeCovers(ApplicationProvider.getApplicationContext())

    private fun shot(name: String, dark: Boolean = true, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Themed(dark) { Column { content() } } }
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage("src/test/screenshots/rows/$name.png")
    }

    @Composable
    private fun all() {
        SectionHeader("For you", first = true)
        TrackRow(Fixtures.song, current = false, playing = false, onClick = {}, onMore = {})
        TrackRow(Fixtures.next.copy(imageUrl = "art:009688"), current = true, playing = true, onClick = {}, onMore = {})
        TrackRow(Fixtures.long, current = false, playing = false, onClick = {}, onMore = {})
        TrackRow(Fixtures.noArt, current = false, playing = false, onClick = {}, onMore = {})
        SectionHeader("Recently Played Playlists", onMore = {})
        TrackRow(Fixtures.song, current = false, playing = false, onClick = {}, onMore = {}, number = 1, showArt = false)
        TrackRow(Fixtures.next, current = true, playing = true, onClick = {}, onMore = {}, number = 2, showArt = false)
        TrackRow(Fixtures.long, current = false, playing = false, onClick = {}, onMore = {}, number = 12, showArt = false, subtitle = "")
        SubHeader("Select another device")
        ListRow("Single line row")
        ListRow("Row with a subtitle", subtitle = "Subtitle text")
        ListRow("Row ending in an icon button", subtitle = "endPadding = IconButtonEdge", endPadding = IconButtonEdge, trailing = {
            IconButton(onClick = {}) { Icon(Icons.Rounded.MoreVert, null) }
        })
        ListRow("Disabled row", subtitle = "can't be controlled", enabled = false)
    }

    @Test fun dark() = shot("rows-dark") { all() }

    /** Home's Recent radios: short names in narrow columns, one gutter apart, the next column peeking in. */
    @Test fun recentRadios() = shot("recent-radios") {
        SectionHeader("Recent radios", first = true, onMore = {})
        val names = listOf("Chill", "Phonk", "Linkin Park", "Lo-fi beats", "Arijit Singh", "Sad songs", "Gym", "Drake")
        pe.boniface.medu.ui.RecentRadios(
            names.mapIndexed { i, n ->
                pe.boniface.medu.data.SavedStation(
                    key = "vibe:$n", title = n, kind = if (i % 3 == 2) "artist" else "vibe",
                    tags = listOf(if (i % 3 == 2) "Artist" else "Sound"), lastPlayed = 1,
                    imageUrl = if (i % 2 == 0) "art:${listOf("e91e63", "3f51b5", "009688", "ff9800")[i % 4]}" else null,
                )
            },
        ) {}
    }
    /** Starting a radio: the snackbar's pill with a spinner, "Starting radio…" over the radio's name. */
    @Test fun startingRadio() = shot("starting-radio") {
        pe.boniface.medu.ui.BusyPill(pe.boniface.medu.ui.BusyNote("Starting radio…", pe.boniface.medu.ui.radioName("Rainy evening")))
    }
    @Test fun light() = shot("rows-light", dark = false) { all() }
}
