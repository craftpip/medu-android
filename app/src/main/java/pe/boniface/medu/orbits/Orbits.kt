// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/mod.rs).
package pe.boniface.medu.orbits

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * The player's Orbits picture, as Settings keeps it; the same options and defaults as the
 * desktop app's (config.rs, OrbitsPrefs). The defaults are its usual look.
 */
@Serializable
data class OrbitsPrefs(
    /** 0 = from the cover, 1 = rainbow, 2 = one colour */
    val colors: Int = 0,
    /** The one colour: an index into the accents (ui.Accents, the desktop's list). */
    val color: Int = 5,
    /** How strongly it answers the music, 0.25..2 (1 = usual). */
    val reaction: Float = 1f,
    /** 0.5..1.5 (1 = usual). */
    val brightness: Float = 1f,
    /** 0.25..3 (1 = usual). */
    val speed: Float = 1f,
    /** 0 = still .. 5 (1 = usual). */
    val rotation: Float = 1f,
    val glow: Boolean = true,
    /** 0 = low, 1 = medium, 2 = high */
    val detail: Int = 1,
    /** 0 = 30, 1 = 60, 2 = 120 frames a second, 3 = the display's own rate */
    val frameRate: Int = 1,
)

object Orbits {
    /** Points in a subset for Settings' Low, Medium (the usual) and High detail. */
    val DETAIL = intArrayOf(512, 1024, 2048)
    /** The most pixels it draws; a larger view shows it scaled up (as the desktop does). */
    const val MAX_PIXELS = 300_000

    /** The scene's settings from the saved ones; [accent] is the accent at [OrbitsPrefs.color]. */
    fun sceneSettings(p: OrbitsPrefs, accent: Rgb?): SceneSettings = SceneSettings(
        colors = when {
            p.colors == 1 -> OrbitColors.Rainbow
            p.colors == 2 && accent != null -> OrbitColors.One(accent)
            else -> OrbitColors.Cover
        },
        reaction = p.reaction.coerceIn(0.25f, 2f),
        brightness = p.brightness.coerceIn(0.5f, 1.5f),
        speed = p.speed.coerceIn(0.25f, 3f),
        rotation = p.rotation.coerceIn(0f, 5f),
        glow = p.glow,
        points = DETAIL[p.detail.coerceIn(0, 2)],
    )

    /** One frame in nanoseconds at Settings' frame rate (0 = 30, 1 = 60, 2 = 120 a second), or 0 for every frame the display shows. */
    fun frameNanos(frameRate: Int): Long = when (frameRate) {
        0 -> 33_333_333L
        2 -> 8_333_333L
        3 -> 0L
        else -> 16_666_667L
    }

    /** The size it draws at for a view of [w] × [h] pixels: at most [MAX_PIXELS], the same shape. */
    fun renderSize(w: Int, h: Int): Pair<Int, Int> {
        val ww = maxOf(w, 2)
        val hh = maxOf(h, 2)
        val px = ww.toLong() * hh
        if (px <= MAX_PIXELS) return ww to hh
        val k = sqrt(MAX_PIXELS.toDouble() / px)
        return maxOf((ww * k).toInt(), 2) to maxOf((hh * k).toInt(), 2)
    }
}
