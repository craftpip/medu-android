package pe.boniface.medu.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.DpRect
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pe.boniface.medu.app.AppContainer

/** The sign-in screen, and UI-SPEC V17: a sign-in error never moves the fields. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-hdpi", application = android.app.Application::class)
class LoginScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val app by lazy { AppContainer(ApplicationProvider.getApplicationContext()) }

    private fun shot(name: String, error: String?, dark: Boolean = true) {
        compose.mainClock.autoAdvance = false
        compose.setContent { MeduTheme(if (dark) 2 else 1, 0) { LoginScreen(app, error) } }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/login/$name.png")
    }

    @Test fun empty() = shot("empty", null)
    @Test fun emptyLight() = shot("empty-light", null, dark = false)
    @Test fun error() = shot("error", "Couldn't reach music.example.com: the server took too long to answer.")
    @Test fun errorLong() = shot("error-long", "Sign-in failed: the server answered 500 Internal Server Error while checking your user name and password, please try again later.")

    @Test
    fun anErrorDoesNotMoveTheFields() {
        val error = mutableStateOf<String?>(null)
        compose.setContent { MeduTheme(2, 0) { key(error.value) { LoginScreen(app, error.value) } } }
        compose.mainClock.advanceTimeBy(1_000)
        fun fields(): List<DpRect> = listOf("Server", "Username", "Password").map {
            compose.onNodeWithTag("login-field-$it", useUnmergedTree = true).getBoundsInRoot()
        }
        val before = fields()
        error.value = "Couldn't reach the server: it took too long to answer, so check the address."
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(before, fields())
    }
}
