// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/scene.rs).
package pe.boniface.medu.orbits

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

/** Colours, 0..1. */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    companion object {
        val Black = Rgb(0f, 0f, 0f)
    }
}

/** Where the colours come from. */
sealed interface OrbitColors {
    /** The cover's accent and backdrop colours (the default). */
    data object Cover : OrbitColors
    /** Every hue, drifting slowly round (AudiOrbits' own default). */
    data object Rainbow : OrbitColors
    /** One hue throughout. */
    data class One(val color: Rgb) : OrbitColors
}

/**
 * The listener's choices (Settings → Orbits). The defaults are its usual look; none of them
 * loosens the limits on how fast brightness may change.
 */
data class SceneSettings(
    val colors: OrbitColors = OrbitColors.Cover,
    /** How strongly it answers the music: a multiplier on AudiOrbits' audio multiplier. */
    val reaction: Float = 1f,
    /** Lightness of the points, quiet or not. */
    val brightness: Float = 1f,
    /** How fast it flies in. */
    val speed: Float = 1f,
    /** How fast it turns; 0 is still. */
    val rotation: Float = 1f,
    val glow: Boolean = true,
    /** Points in each subset. */
    val points: Int = Scene.POINTS,
)

/** What the picture is drawn from each frame. */
class SceneInput(
    val playing: Boolean,
    /** The newest samples from the tap, when there are new ones, and their rate. */
    val samples: FloatArray?,
    val rate: Int,
    /** The cover's colours (the player's accent, backdrop top and deep tones). */
    val accent: Rgb,
    val bg: Rgb,
    val deep: Rgb,
)

/** One subset: a flat plane of points at one depth. */
class Child(val level: Int, val subset: Int, var z: Float, val points: FloatArray) {
    var hue = 0f
    var sat = Scene.DEF_SAT
    var light = 0f
    /** Bumped whenever [points] get a new shape (the renderer uploads them again). */
    var shape = 0
}

/** How a subset is drawn at a depth, for a picture [h] pixels high. */
class DrawParams(
    /** Distance from the viewer. */
    val d: Float,
    /** Point radius in pixels (AudiOrbits' point size, capped). */
    val radius: Float,
    /** Light of each point at its centre, per channel, before the soft clip (1 = white). */
    val r: Float, val g: Float, val b: Float,
    /** Projection: screen pixels per unit at this depth. */
    val k: Float,
)

/**
 * The Orbits picture: levels of orbits flying towards the viewer, lit by the music.
 *
 * Based on AudiOrbits by Hexxon (GPLv3): its camera, level layout, speeds and colour maths
 * (js/audiOrbits.js, animateFrame), through the desktop app's Rust port. Here it only moves and
 * colours the subsets; the GPU draws them ([OrbitsRenderer]).
 */
class Scene private constructor(settings: SceneSettings, internal val rng: Rng) {
    var settings: SceneSettings = settings
        private set
    val children = ArrayList<Child>(LEVELS * SUBSETS)
    /** Each level's next shapes, taken up subset by subset as they go round to the back. */
    private val next = Array(LEVELS) { FloatArray(SUBSETS * settings.points * 2) }
    private val moveBacks = IntArray(LEVELS)
    internal var spectrum = Spectrum(48_000)
    internal var speed = ZOOM / 1.5f
    /** The picture's turn, radians. */
    var turn = (-PI / 4).toFloat()
        internal set
    /** Each subset's hue from the cover's colours, gliding when the song changes. */
    internal val hues = FloatArray(SUBSETS)
    private val hueTargets = FloatArray(SUBSETS)
    private var paletteFrom: Triple<Rgb, Rgb, OrbitColors>? = null
    /** The backdrop, top and bottom, gliding with the cover too. */
    var top = Rgb.Black
        private set
    var bottom = Rgb.Black
        private set

    /** Take up new settings. Only a change of detail makes new orbits; the rest applies as it goes. */
    fun setSettings(new: SceneSettings): Scene {
        val s = new.copy(points = max(new.points, 1))
        if (s == settings) return this
        if (s.points != settings.points) {
            val seed = (rng.next().toDouble() * 4294967295.0).toLong()
            val fresh = with(seed, s)
            fresh.speed = speed
            fresh.turn = turn
            hues.copyInto(fresh.hues)
            fresh.top = top
            fresh.bottom = bottom
            fresh.spectrum = spectrum
            return fresh
        }
        settings = s
        // The colours are worked out again on the next step.
        paletteFrom = null
        return this
    }

    /** Move on by [dt] seconds. */
    fun step(dtIn: Float, input: SceneInput) {
        val dt = dtIn.coerceIn(0.001f, 0.25f)
        val delta = dt * 60f
        val samples = input.samples
        if (samples != null && input.playing) spectrum.update(samples, input.rate, dt) else spectrum.quiet(dt)
        val hasAudio = input.playing && !spectrum.silent
        palette(input, dt)

        // Speed: AudiOrbits' formula, per 1/60 s, eased (so pausing slows to a drift).
        val set = settings
        val flmult = (15f + AUDIO_MULTIPLIER) * 0.02f * set.reaction.coerceIn(0f, 4f)
        val boost = spectrum.intensity * flmult
        var v = ZOOM / 1.5f
        if (hasAudio) v += AUDIO_ZOOM / 3f + ZOOM * boost * 0.01f + boost * AUDIO_ZOOM * 0.03f
        v *= set.speed.coerceIn(0f, 5f)
        val keep = SPEED_SMOOTHING.pow(delta)
        speed = v - (v - speed) * keep
        val travel = speed * delta
        turn -= TURN * set.rotation.coerceIn(0f, 10f) * dt
        val bright = set.brightness.coerceIn(0f, 2f)
        val points = set.points

        val step = (LEVELS * LEVEL_DEPTH * 1.2f) / Spectrum.BANDS
        val most = max(spectrum.max, 1e-3f)
        for (c in children) {
            c.z += travel
            if (c.z > CAM_Z) {
                // Past the viewer: round to the back, with its level's next shape.
                c.z -= LEVELS * LEVEL_DEPTH
                val k = c.level
                val s = c.subset
                next[k].copyInto(c.points, 0, s * points * 2, (s + 1) * points * 2)
                c.shape++
                moveBacks[k]++
                if (moveBacks[k] == SUBSETS) {
                    moveBacks[k] = 0
                    Gen.level(rng, SUBSETS, points, next[k])
                }
            }
            val base = hues[c.subset]
            val hue: Float
            val sat: Float
            val light: Float
            if (hasAudio) {
                // The band for this depth: nearer is lower.
                val band = (((CAM_Z - c.z) / step).roundToInt() + 2).coerceIn(0, Spectrum.BANDS - 1)
                val f = spectrum.data[band]
                val lvl = (f * flmult / 3f) / most
                hue = base + lvl * 0.25f
                sat = (MIN_SAT + lvl + lvl * boost * 0.07f).coerceIn(0f, 1f)
                light = min(min(MIN_BRI + lvl + lvl * boost * 0.01f, 0.7f) * bright, MAX_LIGHT)
            } else {
                hue = base
                sat = DEF_SAT
                light = min(DEF_BRI * bright, MAX_LIGHT)
            }
            c.hue = towardsHue(c.hue, hue, MAX_HUE_RATE * dt)
            c.sat = towards(c.sat, sat, MAX_SAT_RATE * dt)
            c.light = towards(c.light, light, MAX_LIGHT_RATE * dt)
        }
    }

    /** The subsets' hues come from the cover's accent and backdrop colours, and glide to the next cover's. */
    private fun palette(input: SceneInput, dt: Float) {
        val colors = settings.colors
        val from = Triple(input.accent, input.bg, colors)
        if (paletteFrom != from) {
            paletteFrom = from
            val (ha, sa, _) = hsl(input.accent)
            val (hb, sb, _) = hsl(input.bg)
            for (s in 0 until SUBSETS) {
                val t = s.toFloat() / SUBSETS
                hueTargets[s] = when {
                    colors == OrbitColors.Rainbow -> rng.next()
                    colors is OrbitColors.One -> hsl(colors.color).first
                    // A grey cover has no hue to give: a gentle spread of cool tones.
                    sa < 0.12f -> fract(0.55f + t * 0.25f)
                    else -> {
                        // From the accent towards the backdrop's hue, never all one colour.
                        var range = hueDiff(ha, if (sb < 0.12f) ha + 0.15f else hb)
                        if (kotlin.math.abs(range) < 0.08f) range = Math.copySign(0.12f, if (range == 0f) 1f else range)
                        remEuclid(ha + t * range)
                    }
                }
            }
        }
        if (colors == OrbitColors.Rainbow) {
            for (s in 0 until SUBSETS) hueTargets[s] = remEuclid(hueTargets[s] + RAINBOW_DRIFT * dt)
        }
        for (s in 0 until SUBSETS) hues[s] = towardsHue(hues[s], hueTargets[s], 0.3f * dt)
        val k = 1f - exp(-dt * 1.5f)
        fun mix(a: Rgb, b: Rgb) = Rgb(a.r + (b.r - a.r) * k, a.g + (b.g - a.g) * k, a.b + (b.b - a.b) * k)
        top = mix(top, scale(input.bg, 0.30f))
        bottom = mix(bottom, scale(input.deep, 0.45f))
    }

    /**
     * How [c] is drawn in a picture [h] pixels high, or null when it is out of sight (behind the
     * viewer, too far, or too faint to give any light). The same sums as the desktop's CPU drawing.
     */
    fun drawParams(c: Child, h: Int): DrawParams? {
        val d = CAM_Z - c.z
        if (d < 1f || d >= FAR) return null
        val halfH = h / 2f
        val fog = exp(-(FOG * d) * (FOG * d))
        val size = POINT_SIZE * halfH / d
        val rgb = hslToRgb(c.hue, c.sat, c.light)
        // Far points are smaller than a pixel: they give less light.
        val energy = fog * POINT_GAIN * min(size, 1.5f) / 1.5f
        if (energy * ONE < 1f) return null
        val focal = halfH / tan(Math.toRadians(FOV / 2.0).toFloat())
        val maxRadius = max(h * 0.012f, 2f)
        return DrawParams(d, min(size * 0.5f, maxRadius), rgb.r * energy, rgb.g * energy, rgb.b * energy, focal / d)
    }

    companion object {
        const val LEVELS = 6
        const val SUBSETS = 12
        /** Points in a subset (AudiOrbits draws 4096 on a GPU; the desktop's usual is 1024). */
        const val POINTS = 1024
        const val LEVEL_DEPTH = 1200f
        const val SUBSET_DIST = LEVEL_DEPTH / SUBSETS
        const val CAM_Z = Gen.SCALE / 2f
        const val FAR = 3f * Gen.SCALE
        /** Vertical field of view, degrees. */
        const val FOV = 70.0
        /** Exponential-squared fog to black (its `fog_thickness` 3). */
        const val FOG = 3f / 10_000f
        /** Point size at one unit away, in fractions of half the picture's height (`texture_size` 6). */
        const val POINT_SIZE = 6f
        // Settings from AudiOrbits' defaults.
        const val ZOOM = 1f
        const val AUDIO_ZOOM = 2f
        const val AUDIO_MULTIPLIER = 35f
        const val SPEED_SMOOTHING = 0.65f
        /** Turning, radians a second: AudiOrbits stands still by default; a slow turn suits a small view. */
        const val TURN = 0.012f
        const val MIN_SAT = 0.05f
        const val MIN_BRI = 0.10f
        const val DEF_SAT = 0.90f
        const val DEF_BRI = 0.60f
        /** Seizure safety: the most a subset's lightness may change in a second, its saturation and its hue. */
        const val MAX_LIGHT_RATE = 0.9f
        const val MAX_SAT_RATE = 1.5f
        const val MAX_HUE_RATE = 0.25f
        /** How bright one point is at full lightness, before fog (1.0 = white in one pass). */
        const val POINT_GAIN = 0.9f
        /** However bright it is set, no subset goes past this lightness. */
        const val MAX_LIGHT = 0.8f
        /** Rainbow colours drift round this much a second (AudiOrbits' `color_fade_speed` 2). */
        const val RAINBOW_DRIFT = 0.03f
        /** The desktop's fixed point for full brightness: a subset giving less than 1/ONE is skipped. */
        private const val ONE = 1024f

        fun with(seed: Long, settings: SceneSettings = SceneSettings()): Scene {
            val points = max(settings.points, 1)
            val s = Scene(settings.copy(points = points), Rng(seed))
            val level = FloatArray(SUBSETS * points * 2)
            for (k in 0 until LEVELS) {
                Gen.level(s.rng, SUBSETS, points, level)
                for (sub in 0 until SUBSETS) {
                    // AudiOrbits' "level shifting": odd levels sit between the even ones' subsets.
                    var z = -LEVEL_DEPTH * k - sub * SUBSET_DIST * 2f + CAM_Z
                    if (k % 2 == 1) z -= SUBSET_DIST
                    s.children.add(Child(k, sub, z, level.copyOfRange(sub * points * 2, (sub + 1) * points * 2)))
                }
                Gen.level(s.rng, SUBSETS, points, s.next[k])
            }
            for (i in 0 until SUBSETS) s.hues[i] = s.rng.next() * 0.1f + i.toFloat() / SUBSETS * 0.2f
            s.hues.copyInto(s.hueTargets)
            return s
        }

        private fun scale(c: Rgb, k: Float) = Rgb(c.r * k, c.g * k, c.b * k)
        internal fun towards(from: Float, to: Float, most: Float) = from + (to - from).coerceIn(-most, most)
        internal fun remEuclid(x: Float): Float { val r = x % 1f; return if (r < 0f) r + 1f else r }
        private fun fract(x: Float) = x - kotlin.math.floor(x)
        /** The shorter way round from hue [a] to hue [b] (-0.5..0.5). */
        internal fun hueDiff(a: Float, b: Float) = remEuclid(b - a + 0.5f) - 0.5f
        internal fun towardsHue(from: Float, to: Float, most: Float) = remEuclid(from + hueDiff(from, to).coerceIn(-most, most))

        fun hsl(c: Rgb): Triple<Float, Float, Float> {
            val (r, g, b) = c
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val l = (max + min) / 2f
            val d = max - min
            if (d < 1e-6f) return Triple(0f, 0f, l)
            val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
            val h = when (max) {
                r -> (g - b) / d + if (g < b) 6f else 0f
                g -> (b - r) / d + 2f
                else -> (r - g) / d + 4f
            }
            return Triple(h / 6f, s, l)
        }

        fun hslToRgb(h: Float, s: Float, l: Float): Rgb {
            if (s <= 0f) return Rgb(l, l, l)
            val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
            val p = 2f * l - q
            fun f(tIn: Float): Float {
                val t = remEuclid(tIn)
                return when {
                    t < 1f / 6f -> p + (q - p) * 6f * t
                    t < 0.5f -> q
                    t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
                    else -> p
                }
            }
            return Rgb(f(h + 1f / 3f), f(h), f(h - 1f / 3f))
        }
    }
}
