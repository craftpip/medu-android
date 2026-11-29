package pe.boniface.medu.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import pe.boniface.medu.player.SquareCrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The cover's main colour, toned for the current theme; null while loading or without artwork. */
@Composable
fun artworkColor(url: String?, dark: Boolean): Color? =
    coverPixels(url) { dominantColor(it) }?.let { Color(tone(it, dark)) }

/**
 * The desktop mini player's colours for this cover (`src/art_color.rs` in the desktop app): two deep
 * background tones that white text reads on, and a bright accent. Null while loading or without artwork.
 */
@Composable
fun artworkTones(url: String?): ArtTones? = coverPixels(url, failed = ArtTones.Neutral) { artTones(it) }

/** Samples the shown part of cover [url] (the centre square of wide covers) and computes [f] from its pixels. */
@Composable
private fun <T : Any> coverPixels(url: String?, failed: T? = null, f: (IntArray) -> T): T? {
    val context = LocalContext.current
    var result by remember(url) { mutableStateOf<T?>(null) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val request = ImageRequest.Builder(context).data(url).transformations(SquareCrop()).size(SAMPLE).allowHardware(false).build()
        // No picture behind the link (an album without art): [failed], so nothing keeps the last cover's look.
        val bitmap = (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap(SAMPLE, SAMPLE)
            ?: return@LaunchedEffect run { result = failed }
        result = withContext(Dispatchers.Default) {
            val pixels = IntArray(SAMPLE * SAMPLE)
            bitmap.getPixels(pixels, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
            f(pixels)
        }
    }
    return result
}

private const val SAMPLE = 32

/** The player backdrop's colours: [bg] at the top, [deep] at the bottom, [accent] for highlights. */
data class ArtTones(val bg: Color, val deep: Color, val accent: Color) {
    companion object {
        /** No cover yet: neutral warm greys, as on the desktop. */
        val Neutral = ArtTones(hsvColor(25f, 0.10f, 0.25f), hsvColor(25f, 0.10f, 0.09f), hsvColor(40f, 0.70f, 0.96f))
    }
}

/**
 * The same rules as the desktop: pixels go into 24 hue bins weighted towards vivid, mid-bright
 * colour; the strongest bin (helped by its neighbours) gives the hue. Grey covers stay grey.
 */
fun artTones(pixels: IntArray): ArtTones {
    val bins = 24
    val weight = FloatArray(bins)
    val sum = Array(bins) { FloatArray(3) }
    val all = FloatArray(3)
    var n = 0f
    val hsv = FloatArray(3)
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        all[0] += r / 255f; all[1] += g / 255f; all[2] += b / 255f; n++
        rgbToHsv(r, g, b, hsv)
        val s = hsv[1]
        val v = hsv[2]
        if (s < 0.15f || v < 0.08f) continue
        val w = s * s * v * (1f - (v - 0.7f).coerceAtLeast(0f))
        val i = ((hsv[0] / 360f) * bins).toInt().coerceIn(0, bins - 1)
        weight[i] += w
        sum[i][0] += r / 255f * w; sum[i][1] += g / 255f * w; sum[i][2] += b / 255f * w
    }
    if (n == 0f) return ArtTones.Neutral
    var best = 0
    var score = 0f
    for (i in 0 until bins) {
        val sc = weight[i] + 0.5f * (weight[(i + 1) % bins] + weight[(i + bins - 1) % bins])
        if (sc > score) { best = i; score = sc }
    }
    if (score / n < 0.006f || weight[best] == 0f) {
        rgbToHsv((all[0] / n * 255).toInt(), (all[1] / n * 255).toInt(), (all[2] / n * 255).toInt(), hsv)
        val s = hsv[1].coerceAtMost(0.12f)
        return ArtTones(hsvColor(hsv[0], s, 0.26f), hsvColor(hsv[0], s, 0.08f), hsvColor(hsv[0], s * 0.5f, 0.94f))
    }
    val w = weight[best]
    rgbToHsv((sum[best][0] / w * 255).toInt(), (sum[best][1] / w * 255).toInt(), (sum[best][2] / w * 255).toInt(), hsv)
    val h = hsv[0]
    val s = hsv[1]
    return ArtTones(
        bg = hsvColor(h, (s * 0.85f).coerceIn(0.30f, 0.75f), 0.42f),
        deep = hsvColor(h, (s * 0.80f).coerceIn(0.30f, 0.70f), 0.10f),
        accent = hsvColor(h, s.coerceIn(0.40f, 0.80f), 0.97f),
    )
}

private fun hsvColor(h: Float, s: Float, v: Float) = Color(hsvToRgb(floatArrayOf(h, s, v)))

/**
 * The most common colourful hue of an image (ARGB pixels), averaged within that hue.
 * Mostly grey images return their average colour.
 */
fun dominantColor(pixels: IntArray): Int {
    val buckets = 12
    val weight = DoubleArray(buckets)
    val r = DoubleArray(buckets)
    val g = DoubleArray(buckets)
    val b = DoubleArray(buckets)
    var ar = 0.0
    var ag = 0.0
    var ab = 0.0
    var count = 0
    val hsv = FloatArray(3)
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        val pr = (p shr 16) and 0xFF
        val pg = (p shr 8) and 0xFF
        val pb = p and 0xFF
        ar += pr; ag += pg; ab += pb; count++
        rgbToHsv(pr, pg, pb, hsv)
        // Saturated, reasonably bright pixels say most about the cover's colour.
        val w = hsv[1] * hsv[2]
        if (hsv[1] < 0.2f || hsv[2] < 0.15f) continue
        val i = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
        weight[i] += w; r[i] += pr * w; g[i] += pg * w; b[i] += pb * w
    }
    if (count == 0) return 0xFF808080.toInt()
    val best = weight.indices.maxBy { weight[it] }
    // Fewer than ~10% colourful pixels: treat the image as grey.
    if (weight[best] < count * 0.05) return rgb(ar / count, ag / count, ab / count)
    return rgb(r[best] / weight[best], g[best] / weight[best], b[best] / weight[best])
}

/** Keeps the tint visible but calm: not too dark on dark themes, not too loud on light ones. */
fun tone(color: Int, dark: Boolean): Int {
    val hsv = FloatArray(3)
    rgbToHsv((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF, hsv)
    hsv[1] = hsv[1].coerceAtMost(if (dark) 0.65f else 0.55f)
    hsv[2] = if (dark) hsv[2].coerceIn(0.45f, 0.75f) else hsv[2].coerceIn(0.7f, 0.95f)
    return hsvToRgb(hsv)
}

private fun rgb(r: Double, g: Double, b: Double): Int =
    (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)

// Plain Kotlin HSV so the colour logic also runs in unit tests (android.graphics.Color is stubbed there).
private fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
    val rf = r / 255f
    val gf = g / 255f
    val bf = b / 255f
    val max = maxOf(rf, gf, bf)
    val min = minOf(rf, gf, bf)
    val d = max - min
    out[0] = when {
        d == 0f -> 0f
        max == rf -> 60f * (((gf - bf) / d).mod(6f))
        max == gf -> 60f * ((bf - rf) / d + 2f)
        else -> 60f * ((rf - gf) / d + 4f)
    }
    out[1] = if (max == 0f) 0f else d / max
    out[2] = max
}

private fun hsvToRgb(hsv: FloatArray): Int {
    val c = hsv[2] * hsv[1]
    val x = c * (1 - kotlin.math.abs((hsv[0] / 60f).mod(2f) - 1))
    val m = hsv[2] - c
    val (r, g, b) = when ((hsv[0] / 60f).toInt().coerceIn(0, 5)) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return rgb(((r + m) * 255.0), ((g + m) * 255.0), ((b + m) * 255.0))
}
