package pe.boniface.medu.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * FM static: the hiss heard while a station comes in, made here, as on the desktop app
 * (src/audio/noise.rs). It plays on its own AudioTrack and thread rather than inside
 * ExoPlayer's audio chain: an AudioProcessor there only runs while ExoPlayer renders audio,
 * and the static matters most while it doesn't (a station tuning in, its song buffering).
 */

/** The static's RMS at full level, relative to full scale: about -32 dBFS, whatever the app's volume. */
const val STATIC_RMS = 0.025f
/** How long a level takes to go all the way from 0 to 1 (seconds). */
const val RAMP_SECS = 0.2f
/** Below this the hiss is rumble an FM set never passed on (Hz). */
private const val LOW_CUT = 600f
/** Above this it rolls off, as after a receiver's de-emphasis: a rush, not a sizzle (Hz). */
private const val HIGH_CUT = 7000f
/** Crackles a second, on average. */
private const val POPS_PER_SEC = 5f
/** How long a crackle rings (seconds). */
private const val POP_SECS = 0.0004f

/** A level that moves to its target by a fixed step per sample, so a change never clicks. */
class Ramp(var now: Float, rate: Int) {
    private val step = 1f / (RAMP_SECS * rate.coerceAtLeast(1))

    fun next(target: Float): Float {
        if (now < target) now = minOf(now + step, target)
        else if (now > target) now = maxOf(now - step, target)
        return now
    }
}

/**
 * White noise from a xorshift generator, band-limited to an FM hiss by a one-pole high-pass and
 * low-pass per channel, with a faint crackle now and then. Plain arithmetic on its own state:
 * nothing here allocates, locks or calls the system once made.
 */
class StaticNoise(rate: Int) {
    private val r = rate.coerceAtLeast(1).toFloat()
    private val level = Ramp(0f, rate)
    private var rng = 0x9E3779B9u
    private val high: Float
    private var low: Float
    private var gain = 1f
    // Per channel: the last input and output of the high-pass, and the low-pass's output.
    private val x1 = FloatArray(2)
    private val h1 = FloatArray(2)
    private val y1 = FloatArray(2)
    private var pop = 0f
    private val popDecay = exp(-1f / (POP_SECS * r))
    /** A crackle starts when a random number falls under this. */
    private val popOdds: UInt = (POPS_PER_SEC / r * UInt.MAX_VALUE.toFloat()).toLong().toUInt()
    // The needle's doing: the low-pass the hiss is heading for (it wanders along the band), and
    // the stir a moving needle makes (more crackle, a swell), which dies away.
    private var lowTo: Float
    private var stir = 0f
    private val stirDecay = exp(-1f / (0.25f * r))
    private var left = 0f
    private var right = 0f
    /**
     * The gain that keeps the hiss at [STATIC_RMS] for each low-pass the needle can set (by its
     * coefficient, rising): a duller place on the band passes less of the noise, and without this
     * the static came out 4 dB quieter there than promised.
     */
    private val gains: List<Pair<Float, Float>>

    init {
        val dt = 1f / r
        val rc = 1f / (2f * PI.toFloat() * LOW_CUT)
        high = rc / (rc + dt)
        low = 1f - exp(-2f * PI.toFloat() * minOf(HIGH_CUT, r * 0.45f) / r)
        lowTo = low
        // The filters pass a different share of the noise at each sample rate: measure what comes
        // out (here, not while playing) and scale it to the level we promise.
        val n = 32_768
        var sum = 0.0
        repeat(n) {
            raw()
            sum += (left * left + right * right).toDouble()
        }
        gain = STATIC_RMS / sqrt(sum / (2 * n)).toFloat().coerceAtLeast(1e-6f)
        val cuts = (0..12).map { minOf(1800f + 600f * it, r * 0.45f) } + minOf(HIGH_CUT, r * 0.45f)
        gains = cuts.distinct().map { cut -> 1f - exp(-2f * PI.toFloat() * cut / r) }.sorted().map { c -> c to STATIC_RMS / passed(c) }
    }

    /** The RMS of full-scale white noise through the high-pass and a low-pass of coefficient [c], from fresh filters. */
    private fun passed(c: Float): Float {
        var seed = 0x2545F491u
        var x1 = 0f
        var h1 = 0f
        var y1 = 0f
        var sum = 0.0
        val n = 24_576
        for (i in 0 until n + 2_048) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed shr 17)
            seed = seed xor (seed shl 5)
            val x = seed.toInt() * UNIT
            val h = high * (h1 + x - x1)
            x1 = x
            h1 = h
            y1 += c * (h - y1)
            // The first moments, while the filters settle, are not counted.
            if (i >= 2_048) sum += (y1 * y1).toDouble()
        }
        return sqrt(sum / n).toFloat().coerceAtLeast(1e-6f)
    }

    /** The gain for the low-pass the hiss has now. */
    private fun gainNow(): Float {
        val c = low
        if (c <= gains.first().first) return gains.first().second
        for (i in 1 until gains.size) {
            val (c1, g1) = gains[i]
            if (c <= c1) {
                val (c0, g0) = gains[i - 1]
                return g0 + (g1 - g0) * ((c - c0) / (c1 - c0).coerceAtLeast(1e-9f))
            }
        }
        return gains.last().second
    }

    private fun rand(): UInt {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x shr 17)
        x = x xor (x shl 5)
        rng = x
        return x
    }

    private fun shape(ch: Int, x: Float): Float {
        val h = high * (h1[ch] + x - x1[ch])
        x1[ch] = x
        h1[ch] = h
        y1[ch] += low * (h - y1[ch])
        return y1[ch]
    }

    /** One stereo frame at full level, before [gain], into [left] and [right]. */
    private fun raw() {
        val trigger = rand()
        // Sweeping the dial crackles: up to twenty times as often while the needle moves.
        val odds = minOf(popOdds.toULong() * (1u + (stir * 19f).toUInt()).toULong(), UInt.MAX_VALUE.toULong()).toUInt()
        if (trigger < odds) {
            // Either way up, two to four times the noise's peak: a tick, not a bang.
            val size = 2f + (trigger and 0xffu).toFloat() / 128f
            pop = if ((trigger and 0x100u) == 0u) size else -size
        }
        pop *= popDecay
        stir *= stirDecay
        low += (lowTo - low) * 0.002f
        val l = rand().toInt() * UNIT + pop
        val rr = rand().toInt() * UNIT + pop
        left = shape(0, l)
        right = shape(1, rr)
    }

    /** Nothing to add: the player can rest. */
    fun silent(target: Float): Boolean = target <= 0f && level.now <= 0f

    val levelNow: Float get() = level.now

    /**
     * Where the needle is on the band (0 to 1) and how far it has just moved. The hiss is duller
     * in some places and sharper in others, as the band is, and a moving needle stirs it up.
     */
    fun tune(place: Float, moved: Float) {
        // A slow wander with a quicker ripple on it: no two places sound quite alike.
        val t = 0.5f + 0.32f * sin(place * 23f) + 0.18f * sin(place * 71f)
        val cut = minOf(1800f + 7200f * t.coerceIn(0f, 1f), r * 0.45f)
        lowTo = 1f - exp(-2f * PI.toFloat() * cut / r)
        stir = minOf(stir + moved * 12f, 1f)
    }

    /** Fill [out] with [frames] interleaved stereo frames, the level moving towards [target]. */
    fun fill(out: FloatArray, frames: Int, target: Float) {
        // As loud wherever the needle is (the low-pass moves slowly: once a block is enough).
        val g0 = gainNow()
        for (i in 0 until frames) {
            // A stirred needle swells the hiss by up to a third.
            val g = g0 * level.next(target) * (1f + 0.35f * stir)
            raw()
            out[2 * i] = left * g
            out[2 * i + 1] = right * g
        }
    }

    private companion object {
        const val UNIT = 1f / 2_147_483_648f
    }
}

/**
 * Plays [StaticNoise] on its own AudioTrack, on its own thread, at the level last asked for. The
 * track is stopped while there is nothing to hear, so it costs nothing between stations.
 */
class StaticPlayer(private val log: Boolean) {
    @Volatile private var target = 0f
    @Volatile private var place = 0.5f
    @Volatile private var closed = false
    /** How far the needle has moved since the thread last looked (thousandths of the band). */
    private val stirred = AtomicInteger(0)
    @Volatile private var device: android.media.AudioDeviceInfo? = null
    private val lock = Object()
    private val thread = Thread(::run, "MEDU static").apply { isDaemon = true; start() }

    /** Static at [level] (0 to 1); it ramps there over [RAMP_SECS]. */
    fun setLevel(level: Float) {
        target = level.coerceIn(0f, 1f)
        if (target > 0f) synchronized(lock) { lock.notifyAll() }
    }

    /** The needle moved to [p] (0 to 1 along the band). */
    fun setPlace(p: Float) {
        val was = place
        place = p.coerceIn(0f, 1f)
        stirred.addAndGet((kotlin.math.abs(place - was) * 1000f).toInt())
    }

    /** Where music plays (the output the listener picked), so the static is heard there too. */
    fun setDevice(d: android.media.AudioDeviceInfo?) { device = d }

    @Volatile private var gain = 1f
    /** The picked output's own volume (see OutputVolume), on top of the level. */
    fun setGain(g: Float) { gain = g.coerceIn(0f, 1f) }

    fun close() {
        closed = true
        synchronized(lock) { lock.notifyAll() }
    }

    /** A fresh track for [rate] Hz, or null (said in the log: it means no static at all). */
    private fun build(rate: Int): AudioTrack? {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                // Short enough that a level change is heard at once, long enough not to stutter.
                .setBufferSizeInBytes(maxOf(min, rate / 10 * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.onFailure { android.util.Log.w("MEDU-FM", "static: no audio track", it) }.getOrNull() ?: return null
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            android.util.Log.w("MEDU-FM", "static: the audio track didn't initialise (state ${track.state})")
            track.release()
            return null
        }
        return track
    }

    private fun run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48_000
        var track: AudioTrack? = build(rate)
        val noise = StaticNoise(rate)
        // 10 ms at a time.
        val frames = rate / 100
        val block = FloatArray(frames * 2)
        var playing = false
        var usedDevice: android.media.AudioDeviceInfo? = null
        var usedGain = -1f
        var sum = 0.0
        var counted = 0
        var failures = 0
        try {
            while (!closed) {
                val want = target
                if (noise.silent(want)) {
                    if (playing) {
                        track?.let { runCatching { it.pause(); it.flush() } }
                        playing = false
                        if (log) android.util.Log.d("MEDU-FM", "static: silent, track paused")
                    }
                    synchronized(lock) { if (target <= 0f && !closed) lock.wait(1000) }
                    continue
                }
                val t = track ?: build(rate).also { track = it; usedDevice = null; usedGain = -1f }
                if (t == null) {
                    // No track to play on (the audio server restarting, say): try again shortly.
                    Thread.sleep(500)
                    continue
                }
                if (usedDevice !== device) {
                    usedDevice = device
                    t.preferredDevice = usedDevice
                }
                if (usedGain != gain) {
                    usedGain = gain
                    t.setVolume(usedGain)
                }
                noise.tune(place, stirred.getAndSet(0) / 1000f)
                noise.fill(block, frames, want)
                if (!playing) {
                    t.play()
                    playing = true
                    if (log) android.util.Log.d("MEDU-FM", "static: playing at $rate Hz (track state ${t.playState})")
                }
                val wrote = t.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
                if (wrote < 0) {
                    // A dead track (the output changed, a headset came or went, the audio server
                    // restarted) never plays again: the static would be gone for good. Make a new one.
                    android.util.Log.w("MEDU-FM", "static: the audio track failed ($wrote); making a new one")
                    runCatching { t.release() }
                    track = null
                    playing = false
                    if (++failures > 3) Thread.sleep(500)
                    continue
                }
                failures = 0
                if (log) {
                    for (v in block) sum += v * v
                    counted += block.size
                    if (counted >= rate * 2) {
                        // A second of what was really written: the level heard, in dB of full scale,
                        // and that the track is playing it (its head moving on).
                        val rms = sqrt(sum / counted)
                        android.util.Log.d(
                            "MEDU-FM",
                            "static: rms=%.4f (%.1f dBFS) level=%.2f target=%.2f track=%s head=%d".format(
                                java.util.Locale.US, rms, 20 * kotlin.math.log10(rms.coerceAtLeast(1e-9)), noise.levelNow, want,
                                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) "playing" else "state ${t.playState}", t.playbackHeadPosition,
                            ),
                        )
                        sum = 0.0
                        counted = 0
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            track?.let {
                runCatching { it.stop() }
                it.release()
            }
        }
    }
}
