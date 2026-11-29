package pe.boniface.medu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import pe.boniface.medu.connect.RemoteState
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.LastState
import pe.boniface.medu.data.Track
import pe.boniface.medu.player.PlayerUi

/** Fake data for the golden screenshot tests (docs/UI-SPEC.md "States to screenshot"). */
object Fixtures {
    val song = Track(id = "t1", title = "Time To Reboot", artist = "Lazer Boomerang", album = "Time To Reboot", durationMs = 214_000, imageUrl = "art:E91E63")
    val noArt = song.copy(id = "t0", imageUrl = null)
    val noArtist = song.copy(id = "t4", artist = "")
    val long = Track(
        id = "t2", title = "Tum Hi Ho (From \"Aashiqui 2\") — Extended Unplugged Version With Strings",
        artist = "Arijit Singh, Mithoon, Shreya Ghoshal, Jeet Gannguli, Ankit Tiwari", album = "Aashiqui 2 (Original Motion Picture Soundtrack)",
        durationMs = 262_000,
    )
    val next = Track(id = "t3", title = "Kesariya", artist = "Arijit Singh", durationMs = 268_000)

    val desktop = Device(
        id = "pc", sessionId = "s", name = "Desktop", client = "MEDU", online = true, controllable = true, current = false,
        lastSeen = 0.0, playing = null, resume = null, volume = 40, muted = false,
    )

    fun local(t: Track = song, playing: Boolean = true, buffering: Boolean = false, quality: String? = "FLAC · 24-bit · 96 kHz", error: String? = null) =
        PlayerUi(track = t, isPlaying = playing, buffering = buffering, durationMs = t.durationMs, queue = listOf(t, next), index = 0, quality = quality, error = error)

    fun following(t: Track = song, playing: Boolean = true, name: String = "Desktop") = PlayerUi(
        track = t, isPlaying = playing, durationMs = t.durationMs, queue = listOf(t), index = 0,
        remote = RemoteState(desktop.copy(name = name), t, playing, 71_000, 0, 40, false, 5),
    )

    fun lastState(t: Track = song, resuming: Boolean = false) = PlayerUi(
        track = t, isPlaying = false, buffering = resuming, durationMs = t.durationMs, queue = listOf(t), index = 0,
        resume = LastState("pc", "Desktop", t, 95_000, true, 12),
    )
}

/** Every cover loads as a fixed two-tone picture (no network in tests); "art:<hex>" picks its colour. */
fun fakeCovers(context: android.content.Context) {
    coil.Coil.setImageLoader(
        coil.ImageLoader.Builder(context).components {
            add(coil.intercept.Interceptor { chain ->
                // "broken:…" stands for a link with no picture behind it (an album without art).
                if ((chain.request.data as? String)?.startsWith("broken:") == true) {
                    return@Interceptor coil.request.ErrorResult(null, chain.request, IllegalStateException("no art"))
                }
                val hex = (chain.request.data as? String)?.removePrefix("art:") ?: "E91E63"
                val bmp = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(bmp)
                c.drawColor(android.graphics.Color.parseColor("#$hex"))
                c.drawRect(0f, 48f, 96f, 96f, android.graphics.Paint().apply { color = android.graphics.Color.parseColor("#3F51B5") })
                coil.request.SuccessResult(android.graphics.drawable.BitmapDrawable(context.resources, bmp), chain.request, coil.decode.DataSource.MEMORY)
            })
        }.build()
    )
}

/** The app's theme around [content], on the page background. */
@Composable
fun Themed(dark: Boolean, content: @Composable () -> Unit) {
    MeduTheme(theme = if (dark) 2 else 1, accent = 0) {
        Box(Modifier.fillMaxWidth().background(C.p.bg)) { content() }
    }
}
