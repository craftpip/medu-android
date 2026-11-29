package pe.boniface.medu.player

import java.nio.ByteBuffer
import kotlin.math.abs
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * MĒDU Echo wire format (medu-server/plans/echo.md §3), with the details that plan leaves open
 * fixed here and in docs/ECHO-PLAN.md "Wire details":
 *  - all integers are big-endian;
 *  - the 12-byte GCM nonce is: tag (4) | type (1) | direction (1: 0 = from the sender, 1 = from a receiver) | 0 0 | seq (4),
 *    so the sender's and a receiver's counters never share a nonce;
 *  - a silence AUDIO frame's body is just the u32 timestamp;
 *  - PONG body: u64 echoed sender clock | u16 jitter-buffer depth ms | u16 output latency ms.
 */

object EchoType {
    const val PROBE = 1
    const val AUDIO = 2
    const val PING = 3
    const val PONG = 4
    const val BYE = 5
    const val AUDIO_REPEAT = 6
}

const val ECHO_HEADER = 12
const val ECHO_GCM_TAG = 16

data class EchoPacket(val tag: Int, val type: Int, val flags: Int, val seq: Long, val body: ByteArray) {
    val silence: Boolean get() = (type == EchoType.AUDIO || type == EchoType.AUDIO_REPEAT) && flags and 1 != 0
}

/** AES-128-GCM for one stream; [fromSender] is which side this end is. */
class EchoCipher(key: ByteArray, private val tag: Int, private val fromSender: Boolean) {
    private val spec = SecretKeySpec(key, "AES")
    private var seq = 0L

    private fun nonce(type: Int, sender: Boolean, seq: Long): ByteArray =
        ByteBuffer.allocate(12).putInt(tag).put(type.toByte()).put(if (sender) 0 else 1).put(0).put(0).putInt(seq.toInt()).array()

    private fun header(type: Int, flags: Int, seq: Long): ByteArray =
        ByteBuffer.allocate(ECHO_HEADER).putInt(tag).put(type.toByte()).put(flags.toByte()).putShort(0).putInt(seq.toInt()).array()

    /** Build a packet from this end, with the next sequence number. */
    @Synchronized
    fun seal(type: Int, body: ByteArray, flags: Int = 0): ByteArray {
        val n = seq++
        val h = header(type, flags, n)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(128, nonce(type, fromSender, n)))
        c.updateAAD(h)
        return h + c.doFinal(body)
    }

    /** Decrypt a packet from the other end; null when it isn't ours, was tampered with or is malformed. */
    fun open(data: ByteArray, length: Int = data.size): EchoPacket? {
        if (length < ECHO_HEADER + ECHO_GCM_TAG) return null
        val b = ByteBuffer.wrap(data, 0, length)
        if (b.int != tag) return null
        val type = b.get().toInt() and 0xff
        val flags = b.get().toInt() and 0xff
        b.short
        val seq = b.int.toLong() and 0xffffffffL
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(128, nonce(type, !fromSender, seq)))
            c.updateAAD(data, 0, ECHO_HEADER)
            EchoPacket(tag, type, flags, seq, c.doFinal(data, ECHO_HEADER, length - ECHO_HEADER))
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }
}

/** Drops replays: anything seen already, or more than 64 packets older than the newest (per type, as nonces are). */
class ReplayWindow {
    private val newest = HashMap<Int, Long>()
    private val seen = HashMap<Int, Long>() // bit i = newest - i was seen

    @Synchronized
    fun accept(type: Int, seq: Long): Boolean {
        val top = newest[type]
        if (top == null) {
            newest[type] = seq
            seen[type] = 1L
            return true
        }
        if (seq > top) {
            val shift = seq - top
            seen[type] = if (shift >= 64) 1L else (seen.getValue(type) shl shift.toInt()) or 1L
            newest[type] = seq
            return true
        }
        val back = top - seq
        if (back >= 64) return false
        val bit = 1L shl back.toInt()
        val mask = seen.getValue(type)
        if (mask and bit != 0L) return false
        seen[type] = mask or bit
        return true
    }
}

/** An AUDIO frame's sample timestamp and its PCM (empty for silence). */
fun audioBody(p: EchoPacket): Pair<Long, ByteArray>? {
    if (p.body.size < 4) return null
    val ts = ByteBuffer.wrap(p.body).int.toLong() and 0xffffffffL
    return ts to if (p.silence) ByteArray(0) else p.body.copyOfRange(4, p.body.size)
}

fun pongBody(ping: ByteArray, bufferMs: Int, outputMs: Int): ByteArray {
    val b = ByteBuffer.allocate(12)
    b.put(ping.copyOf(8))
    b.putShort(bufferMs.coerceIn(0, 65535).toShort())
    b.putShort(outputMs.coerceIn(0, 65535).toShort())
    return b.array()
}

// ------------------------------------------------------------------ jitter buffer

/** How much the jitter buffer may hold, in 5 ms frames: Lowest delay / Balanced / Smooth. */
fun jitterRange(setting: Int): IntRange = when (setting) {
    // In 5 ms frames. A phone's Wi-Fi sleeps between beacons and then delivers in bursts (measured:
    // 2–680 ms ping to a phone with its screen off), so the buffer must be able to grow well past that.
    // The buffer tunes itself (see JitterBuffer); the setting only sets how far it may go.
    0 -> 1..40
    2 -> 8..200
    else -> 2..200
}

/** Frames quieter than this (about −40 dBFS) can be skipped without anyone hearing it. */
private const val QUIET = 330

/**
 * The adaptive jitter buffer (server plan §5). Frames are numbered by timestamp / samples-per-frame.
 *
 * It tunes itself to whatever network it is on, with no settings needed:
 *  - Jitter: the target follows the 95th percentile of lateness over the last 2 s, plus one frame.
 *  - Stalls (a Wi-Fi radio waking up, a VPN, a relay over TCP): every gap in playback is measured,
 *    and the target is raised to cover a gap that long next time. That memory decays only after
 *    15 s without a stall, an eighth every 3 s, so a network that stalls every few seconds stays covered.
 *  - Delay: when more is buffered than the target needs, quiet frames are skipped (inaudible), so
 *    the delay comes back down after a burst; it only cuts a loud frame when far over.
 * A missing frame is replaced by its repeat if that arrived, else the last frame 6 dB down once, then silence.
 * Not thread-safe; callers synchronise.
 */
class JitterBuffer(private val frameMs: Int = 5, private val range: IntRange = 1..6) {
    private val frames = java.util.TreeMap<Long, ByteArray>()
    private var next: Long? = null
    /** After an underrun the buffer restarts, but frames before this one have had their turn. */
    private var floor: Long? = null
    /** Per packet in the last 2 s: arrival time and arrival ms − frame index × frameMs. */
    private val arrivals = ArrayDeque<Pair<Long, Double>>()
    var target = range.first
        private set
    private var lastShrink = 0L
    private var started = false
    private var everStarted = false
    private var last: ByteArray? = null
    private var concealed = 0
    /** What the stalls seen so far call for, in frames. */
    var stallFloor = range.first
        private set
    /** Frames of the gap in progress (pops with nothing real to play). */
    private var gap = 0
    private var lastStall = 0L
    private var lastDecay = 0L
    private var now = 0L

    val depth: Int get() = frames.size
    val depthMs: Int get() = frames.size * frameMs

    /** True when frame [index] comes after its turn to play (it would be dropped). */
    fun isLate(index: Long): Boolean = (next ?: floor)?.let { index < it } ?: false

    /** Returns false for duplicates and frames that are already too late. */
    fun push(index: Long, pcm: ByteArray, arrivalMs: Long): Boolean {
        now = arrivalMs
        val n = next ?: floor
        if (n != null && index < n) return false
        if (frames.containsKey(index)) return false
        frames[index] = pcm
        arrivals.addLast(arrivalMs to arrivalMs - index.toDouble() * frameMs)
        while (arrivals.isNotEmpty() && arrivalMs - arrivals.first().first > 2_000) arrivals.removeFirst()
        adapt(arrivalMs)
        return true
    }

    private fun adapt(now: Long) {
        // A gap just ended: next time, have that much in hand (and a little more).
        if (gap > 0) {
            stallFloor = maxOf(stallFloor, (gap + gap / 4 + 2).coerceAtMost(range.last))
            gap = 0
            lastStall = now
            lastDecay = now
        } else if (stallFloor > range.first && now - lastStall >= 15_000 && now - lastDecay >= 3_000) {
            stallFloor = (stallFloor - maxOf(1, stallFloor / 8)).coerceAtLeast(range.first)
            lastDecay = now
        }
        // Lateness against the best-timed packet of the window: a steady offset isn't jitter.
        val offsets = arrivals.map { it.second }
        val best = offsets.min()
        val sorted = offsets.map { it - best }.sorted()
        val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
        val want = maxOf(Math.ceil(p95 / frameMs).toInt() + 1, stallFloor).coerceIn(range)
        if (want > target) {
            target = want
            lastShrink = now
        } else if (want < target && now - lastShrink >= 2_000) {
            target--
            lastShrink = now
        }
    }

    /** The next frame to play, or null for silence (not started yet, or nothing to conceal with). */
    fun pop(): ByteArray? {
        if (!started) {
            if (frames.size < target) {
                if (everStarted) gap++
                return null
            }
            started = true
            everStarted = true
            next = frames.firstKey()
        }
        // Far behind (a big burst): catch up now, even through sound.
        while (frames.size > target * 2 + 4) {
            val k = frames.firstKey()
            frames.remove(k)
            next = k + 1
        }
        // Somewhat behind: drop quiet frames only, so the delay drains without a click.
        while (frames.size > target + 4) {
            val k = frames.firstKey()
            if (k != next || peakOf(frames.getValue(k)) > QUIET) break
            frames.remove(k)
            next = k + 1
        }
        val n = next ?: return null
        next = n + 1
        val f = frames.remove(n)
        if (f != null) {
            last = f
            concealed = 0
            return f
        }
        // A stall is running dry; one lost frame with later ones already here is loss, not lateness,
        // and a bigger buffer wouldn't help it (it would only add delay).
        if (frames.isEmpty()) gap++
        if (frames.isEmpty() && concealed > 0) {
            // Nothing coming: wait for the stream to refill before playing again.
            started = false
            next = null
            // A late copy of a frame already played (or concealed) must not restart playback in the past.
            floor = n + 1
            return null
        }
        concealed++
        return if (concealed == 1) last?.let(::attenuate6dB) else null
    }

    private fun peakOf(pcm: ByteArray): Int {
        var peak = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val v = abs((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8))
            if (v > peak) peak = v
            i += 2
        }
        return peak
    }

    private fun attenuate6dB(pcm: ByteArray): ByteArray {
        val out = pcm.copyOf()
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until out.size / 2) b.putShort(i * 2, (b.getShort(i * 2) / 2).toShort())
        return out
    }
}

/** Linear resampling of interleaved s16le stereo, for phones whose output isn't 48 kHz. */
fun resampleStereo(pcm: ByteArray, from: Int, to: Int): ByteArray {
    if (from == to || pcm.isEmpty()) return pcm
    val inFrames = pcm.size / 4
    val outFrames = ((inFrames.toLong() * to) / from).toInt().coerceAtLeast(1)
    val src = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
    val out = ByteBuffer.allocate(outFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until outFrames) {
        val pos = i.toDouble() * from / to
        val a = pos.toInt().coerceAtMost(inFrames - 1)
        val b2 = (a + 1).coerceAtMost(inFrames - 1)
        val t = pos - a
        for (ch in 0..1) {
            val s0 = src.getShort(a * 4 + ch * 2)
            val s1 = src.getShort(b2 * 4 + ch * 2)
            out.putShort((s0 + (s1 - s0) * t).toInt().toShort())
        }
    }
    return out.array()
}

/** Peak level of interleaved s16le, 0–1, for the banner's meter. */
fun peakLevel(pcm: ByteArray): Float {
    if (pcm.size < 2) return 0f
    val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
    var peak = 0
    for (i in 0 until pcm.size / 2) peak = maxOf(peak, kotlin.math.abs(b.getShort(i * 2).toInt()))
    return (peak / 32768f).coerceIn(0f, 1f)
}

// ------------------------------------------------------------------ control messages

/** An `echo.offer` from the server. */
data class EchoOffer(
    val stream: String,
    val key: ByteArray,
    val tag: Int,
    val from: String,
    val kind: String,
    val codec: String,
    val rate: Int,
    val channels: Int,
    val frameMs: Int,
    val candidates: List<Pair<String, Int>>,
)

/** The key arrives as hex or base64; either way 16 bytes. */
fun decodeKey(s: String): ByteArray? {
    val t = s.trim()
    if (t.length == 32 && t.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return t.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    return runCatching { java.util.Base64.getDecoder().decode(t) }.recoverCatching { java.util.Base64.getUrlDecoder().decode(t) }
        .getOrNull()?.takeIf { it.size == 16 }
}

fun parseOffer(o: kotlinx.serialization.json.JsonObject): EchoOffer? = runCatching {
    fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
    val f = o["format"] as? kotlinx.serialization.json.JsonObject
    fun fs(k: String) = (f?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content
    val cands = (o["candidates"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { c ->
        val co = c as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        val ip = (co["ip"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
        val port = (co["port"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: return@mapNotNull null
        ip to port
    }
    EchoOffer(
        stream = s("stream") ?: return null,
        key = s("key")?.let(::decodeKey) ?: return null,
        tag = s("tag")?.toLongOrNull()?.toInt() ?: return null,
        from = s("from_name") ?: s("from") ?: "your computer",
        kind = s("kind") ?: "system_audio",
        codec = fs("codec") ?: "pcm_s16le",
        rate = fs("rate")?.toIntOrNull() ?: 48_000,
        channels = fs("channels")?.toIntOrNull() ?: 2,
        frameMs = fs("frame_ms")?.toIntOrNull() ?: 5,
        candidates = cands,
    )
}.getOrNull()

/** Mono s16le → interleaved stereo. */
fun monoToStereo(pcm: ByteArray): ByteArray {
    val out = ByteArray(pcm.size * 2)
    for (i in 0 until pcm.size / 2) {
        out[i * 4] = pcm[i * 2]; out[i * 4 + 1] = pcm[i * 2 + 1]
        out[i * 4 + 2] = pcm[i * 2]; out[i * 4 + 3] = pcm[i * 2 + 1]
    }
    return out
}

/** The MediaCodec timestamp (µs) Opus frame [index] is queued with, for packets of [frameMs]. */
fun opusPtsUs(index: Long, frameMs: Int): Long = index * frameMs * 1000L

/** The frame a decoded output belongs to, from its timestamp (rounded: decoders may nudge it). */
fun opusFrameIndex(ptsUs: Long, frameMs: Int): Long {
    val frameUs = frameMs * 1000L
    return (ptsUs + frameUs / 2) / frameUs
}
