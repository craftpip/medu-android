package pe.boniface.medu.player

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Net
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EchoTest {
    private val key = ByteArray(16) { it.toByte() }
    private val tag = 0x1234ABCD
    private fun sender() = EchoCipher(key, tag, fromSender = true)
    private fun receiver() = EchoCipher(key, tag, fromSender = false)

    private fun audio(ts: Int, pcm: ByteArray) = ByteBuffer.allocate(4 + pcm.size).putInt(ts).put(pcm).array()

    @Test
    fun gcmRoundTrip() {
        val pcm = ByteArray(960) { (it % 251).toByte() }
        val wire = sender().seal(EchoType.AUDIO, audio(240, pcm))
        // About 1 KB, under a 1472-byte UDP payload.
        assertEquals(ECHO_HEADER + 4 + 960 + ECHO_GCM_TAG, wire.size)
        val p = receiver().open(wire)!!
        assertEquals(EchoType.AUDIO, p.type)
        assertEquals(0L, p.seq)
        val (ts, body) = audioBody(p)!!
        assertEquals(240L, ts)
        assertArrayEquals(pcm, body)
    }

    @Test
    fun rejectsTamperingOtherStreamsAndOurOwnPackets() {
        val wire = sender().seal(EchoType.AUDIO, audio(0, ByteArray(960)))
        val body = wire.copyOf().also { it[ECHO_HEADER + 10] = (it[ECHO_HEADER + 10].toInt() xor 1).toByte() }
        assertNull(receiver().open(body))
        val header = wire.copyOf().also { it[7] = 9 } // seq, authenticated as associated data
        assertNull(receiver().open(header))
        assertNull(EchoCipher(key, tag + 1, false).open(wire))
        assertNull(EchoCipher(ByteArray(16), tag, false).open(wire))
        // A receiver's own packets use the other direction in the nonce.
        assertNull(receiver().open(receiver().seal(EchoType.PROBE, "phone".toByteArray())))
        assertNull(receiver().open(ByteArray(10)))
    }

    @Test
    fun audioAndRepeatNeverShareANonce() {
        val s = sender()
        val a = s.seal(EchoType.AUDIO, audio(0, ByteArray(8)))
        val r = s.seal(EchoType.AUDIO_REPEAT, audio(0, ByteArray(8)))
        assertFalse(a.copyOfRange(ECHO_HEADER, a.size).contentEquals(r.copyOfRange(ECHO_HEADER, r.size)))
        assertEquals(EchoType.AUDIO_REPEAT, receiver().open(r)!!.type)
    }

    @Test
    fun silenceFramesCarryNoPayload() {
        val wire = sender().seal(EchoType.AUDIO, ByteBuffer.allocate(4).putInt(480).array(), flags = 1)
        val p = receiver().open(wire)!!
        assertTrue(p.silence)
        assertEquals(480L to 0, audioBody(p)!!.let { it.first to it.second.size })
    }

    @Test
    fun replayWindowDropsDuplicatesAndOldPackets() {
        val w = ReplayWindow()
        assertTrue(w.accept(EchoType.AUDIO, 10))
        assertFalse(w.accept(EchoType.AUDIO, 10))
        assertTrue(w.accept(EchoType.AUDIO, 8))
        assertFalse(w.accept(EchoType.AUDIO, 8))
        assertTrue(w.accept(EchoType.AUDIO, 100))
        assertFalse(w.accept(EchoType.AUDIO, 30))  // more than 64 behind
        assertTrue(w.accept(EchoType.AUDIO, 50))
        // The repeat of a frame has its own counter.
        assertTrue(w.accept(EchoType.AUDIO_REPEAT, 10))
    }

    @Test
    fun pongEchoesTheClockWithOurDelays() {
        val ping = ByteBuffer.allocate(8).putLong(123_456_789L).array()
        val pong = ByteBuffer.wrap(pongBody(ping, 15, 12))
        assertEquals(123_456_789L, pong.long)
        assertEquals(15, pong.short.toInt())
        assertEquals(12, pong.short.toInt())
    }

    // ------------------------------------------------------------ jitter buffer

    private fun frame(n: Int) = ByteArray(960) { n.toByte() }

    @Test
    fun jitterStartsAfterOneFrameAndPlaysInOrder() {
        val j = JitterBuffer(5, 1..6)
        assertNull(j.pop())
        j.push(0, frame(0), 1000)
        assertEquals(0, j.pop()!![0].toInt())
        j.push(2, frame(2), 1010)
        j.push(1, frame(1), 1011)
        assertEquals(1, j.pop()!![0].toInt())
        assertEquals(2, j.pop()!![0].toInt())
    }

    @Test
    fun jitterIgnoresDuplicatesAndLateFrames() {
        val j = JitterBuffer(5, 1..6)
        assertTrue(j.push(0, frame(0), 0))
        assertFalse(j.push(0, frame(0), 1))
        j.pop()
        assertFalse(j.push(0, frame(0), 2)) // already played
    }

    @Test
    fun aLateRepeatAfterAnUnderrunIsNotPlayedAgain() {
        val j = JitterBuffer(5, 1..6)
        j.push(0, frame(0), 0)
        j.push(1, frame(1), 5)
        assertEquals(0, j.pop()!![0].toInt())
        assertEquals(1, j.pop()!![0].toInt())
        j.pop()                          // frame 2 missing: concealed
        assertNull(j.pop())              // nothing coming: the buffer restarts
        assertTrue(j.isLate(1))
        assertFalse(j.push(1, frame(1), 40)) // frame 1's late repeat: already played
        assertFalse(j.push(3, frame(3), 41)) // frame 3's turn has passed too
        // After a gap the buffer wants more in hand before it restarts (it learned from the stall).
        for (k in 4..9) assertTrue(j.push(k.toLong(), frame(k), 20L + k))
        assertEquals(4, j.pop()!![0].toInt())
    }

    @Test
    fun underrunsRaiseTheTargetAndItDecaysWhenSmooth() {
        // Perfectly timed packets, but the output takes 4 frames at a time (no fast path).
        val j = JitterBuffer(5, 1..6)
        var i = 0L
        var underruns = 0
        for (burst in 0 until 200) {
            repeat(4) { j.push(i, frame(i.toInt()), i * 5); i++ }
            repeat(4) { if (j.pop() == null) underruns++ }
        }
        // Either it grew, or it kept enough in hand that the bursts never ran it dry.
        assertTrue("target ${j.target}, underruns $underruns", j.target >= 2 || underruns <= 4)
        // Once it has grown, bursts play without gaps.
        var late = 0
        for (burst in 0 until 100) {
            repeat(4) { j.push(i, frame(i.toInt()), i * 5); i++ }
            repeat(4) { if (j.pop() == null) late++ }
        }
        assertEquals(0, late)
        // 20 s of steady 1:1 delivery: the floor steps back down.
        val grown = j.target
        for (k in 0 until 4000) { j.push(i, frame(i.toInt()), i * 5); i++; j.pop() }
        assertTrue("shrank from $grown to ${j.target}", grown == 1 || j.target < grown)
    }

    @Test
    fun jitterGrowsUnderJitterAndShrinksWhenSmooth() {
        val j = JitterBuffer(5, 1..6)
        assertEquals(1, j.target)
        // Every other packet 18 ms late.
        for (i in 0 until 40) j.push(i.toLong(), frame(i), i * 5L + if (i % 2 == 1) 18 else 0)
        assertTrue("grew to ${j.target}", j.target >= 4)
        assertTrue(j.target <= 6)
        // Then 6 s of perfect delivery: the late ones leave the 2 s window and it steps back down.
        val grown = j.target
        for (i in 40 until 1240) j.push(i.toLong(), frame(i), i * 5L + 18)
        assertTrue("shrank from $grown to ${j.target}", j.target < grown)
    }

    /** A sleeping phone's Wi-Fi: packets held back and released together every 300 ms. Balanced must ride it out. */
    @Test
    fun wifiBurstsPlayWithoutGapsOnceSettled() {
        val j = JitterBuffer(5, jitterRange(1))
        val arrivals = (0 until 4000).map { i -> (Math.ceil(i * 5 / 300.0) * 300).toLong() + 2 to i }
        var next = 0
        var gaps = 0
        for (now in 0L until 20_000L step 5) {
            while (next < arrivals.size && arrivals[next].first <= now) {
                val i = arrivals[next].second
                j.push(i.toLong(), frame(i), now)
                next++
            }
            val f = j.pop()
            if (now >= 10_000 && f == null) gaps++
        }
        assertEquals("gaps in the last 10 s", 0, gaps)
    }

    private fun loud(n: Int) = ByteArray(960) { i -> if (i % 2 == 1) 0x40 else n.toByte() }
    private fun quiet() = ByteArray(960)

    /**
     * A stall of 400 ms every 10 s (a VPN, a relay over TCP, a Wi-Fi radio waking). The first one is
     * heard; the buffer learns its length, so the later ones are not.
     */
    @Test
    fun learnsFromAStallAndCoversTheNextOnes() {
        val j = JitterBuffer(5, jitterRange(1))
        val arrivals = (0 until 12_000).map { i ->
            val t = i * 5L
            val inStall = t % 10_000 in 5_000 until 5_400
            (if (inStall) (t / 10_000) * 10_000 + 5_400 else t) to i
        }
        var next = 0
        val gapsPerWindow = IntArray(6)
        for (now in 0L until 60_000L step 5) {
            while (next < arrivals.size && arrivals[next].first <= now) {
                val i = arrivals[next].second
                j.push(i.toLong(), loud(i), now)
                next++
            }
            if (j.pop() == null && now > 1_000) gapsPerWindow[(now / 10_000).toInt()]++
        }
        assertTrue("first stall is heard: ${gapsPerWindow.toList()}", gapsPerWindow[0] > 0)
        for (w in 1 until 6) assertEquals("stall in window $w: ${gapsPerWindow.toList()}", 0, gapsPerWindow[w])
        assertTrue("learned from the stall: ${j.stallFloor} frames", j.stallFloor > jitterRange(1).first)
    }

    /** Scattered loss (7 %, as measured on a phone over Wi-Fi) on a steady network adds no delay: a bigger buffer can't fix loss. */
    @Test
    fun scatteredLossDoesNotGrowTheDelay() {
        val j = JitterBuffer(5, jitterRange(1))
        val rnd = java.util.Random(7)
        for (k in 0 until 6_000) {
            val now = k * 5L
            if (rnd.nextDouble() >= 0.07) j.push(k.toLong(), loud(k), now)
            j.pop()
        }
        assertTrue("target ${j.target} frames, stall floor ${j.stallFloor}", j.target <= 6)
    }

    /** After a long calm the stall memory is let go, a bit at a time, so the delay comes back down. */
    @Test
    fun forgetsStallsAfterALongCalm() {
        val j = JitterBuffer(5, jitterRange(1))
        var i = 0L
        // One 300 ms stall right after it starts.
        for (now in 0L until 1_000L step 5) { j.push(i, loud(i.toInt()), now); i++; j.pop() }
        repeat(60) { j.pop() }
        val t0 = 1_300L
        for (now in t0 until t0 + 300 step 5) { j.push(i, loud(i.toInt()), now); i++ }
        val learned = j.stallFloor
        assertTrue("learned $learned", learned >= 40)
        // 90 s of perfect delivery.
        for (now in t0 + 300 until t0 + 90_000 step 5) { j.push(i, loud(i.toInt()), now); i++; j.pop() }
        assertTrue("forgot: ${j.stallFloor} (was $learned)", j.stallFloor < learned / 2)
    }

    /** A burst leaves more buffered than needed: quiet frames are skipped so the delay drains; loud ones are kept. */
    @Test
    fun drainsExtraDelayThroughQuietFramesOnly() {
        val loudBuf = JitterBuffer(5, 2..200)
        for (k in 0 until 40) loudBuf.push(k.toLong(), loud(k), 0)
        repeat(5) { loudBuf.pop() }
        assertTrue("loud frames are not skipped: depth ${loudBuf.depth}", loudBuf.depth >= 30)
        val quietBuf = JitterBuffer(5, 2..200)
        for (k in 0 until 40) quietBuf.push(k.toLong(), quiet(), 0)
        quietBuf.pop()
        assertTrue("quiet frames drain: depth ${quietBuf.depth} target ${quietBuf.target}", quietBuf.depth <= quietBuf.target + 4)
    }

    @Test
    fun jitterIsCappedBySetting() {
        val lowest = JitterBuffer(5, jitterRange(0))
        for (i in 0 until 50) lowest.push(i.toLong(), frame(i), i * 5L + if (i % 2 == 1) 200 else 0)
        assertTrue("lowest target ${lowest.target}", lowest.target <= 40)
        assertEquals(8..200, jitterRange(2))
        assertEquals(2..200, jitterRange(1))
    }

    @Test
    fun lostFrameIsConcealedOnceThenSilence() {
        val j = JitterBuffer(5, 1..6)
        j.push(0, ByteArray(4) { 0 }.also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(1000).putShort(-1000) }, 0)
        j.push(3, frame(3), 15)
        j.pop()
        // Frame 1 is missing: the last frame 6 dB down.
        val c = ByteBuffer.wrap(j.pop()!!).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(500, c.short.toInt())
        assertEquals(-500, c.short.toInt())
        assertNull(j.pop())              // frame 2: silence
        assertEquals(3, j.pop()!![0].toInt())
    }

    @Test
    fun aRepeatFillsTheGapOfALostOriginal() {
        val j = JitterBuffer(5, 1..6)
        j.push(0, frame(0), 0)
        j.pop()
        // The original of frame 1 was lost; its AUDIO_REPEAT copy arrives 2.5 ms later.
        assertTrue(j.push(1, frame(1), 7))
        assertEquals(1, j.pop()!![0].toInt())
        // And the original arriving after its repeat is a duplicate.
        assertFalse(j.push(1, frame(1), 8))
    }

    @Test
    fun aBurstDoesNotBuildUpDelay() {
        val j = JitterBuffer(5, 1..6)
        for (i in 0 until 20) j.push(i.toLong(), frame(i), 100) // everything at once
        j.pop()
        // Bounded: a burst is kept (it covers the next gap), but never beyond twice the target.
        assertTrue("depth ${j.depth} target ${j.target}", j.depth <= j.target * 2 + 4)
    }

    // ------------------------------------------------------------ audio helpers

    @Test
    fun resamplesTo44100AndKeepsMonoStereoRight() {
        val pcm = ByteArray(240 * 4)
        val out = resampleStereo(pcm, 48_000, 44_100)
        assertEquals(220 * 4, out.size)
        assertArrayEquals(pcm, resampleStereo(pcm, 48_000, 48_000))
        val mono = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(7).putShort(-7).array()
        val st = ByteBuffer.wrap(monoToStereo(mono)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(7, 7, -7, -7), List(4) { st.short.toInt() })
        assertEquals(0.5f, peakLevel(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(16384).putShort(0).array()), 0.001f)
    }

    // ------------------------------------------------------------ control messages

    @Test
    fun parsesOffers() {
        val o = Net.json.parseToJsonElement(
            """{"type":"echo.offer","stream":"S1","key":"000102030405060708090a0b0c0d0e0f","tag":305441741,"from":"work-pc","from_name":"Work PC",
               "kind":"system_audio","format":{"codec":"pcm_s16le","rate":48000,"channels":2,"frame_ms":5},
               "candidates":[{"ip":"192.168.1.20","port":50123},{"ip":"bad"}]}"""
        ).jsonObject
        val offer = parseOffer(o)!!
        assertEquals("S1", offer.stream)
        assertArrayEquals(key, offer.key)
        assertEquals(305441741, offer.tag)
        assertEquals("Work PC", offer.from)
        assertEquals(listOf("192.168.1.20" to 50123), offer.candidates)
        assertEquals(240, offer.rate * offer.frameMs / 1000)
        assertNotNull(decodeKey(java.util.Base64.getEncoder().encodeToString(key)))
        assertNull(decodeKey("short"))
        assertNull(parseOffer(Net.json.parseToJsonElement("""{"type":"echo.offer","stream":"S"}""").jsonObject))
    }

    // ------------------------------------------------------------ Opus (the desktop's Quality tiers)

    @Test
    fun opusOutputsMapBackToTheirFrames() {
        // Outputs come back a call late or nudged by a few µs; each still lands on its own frame.
        for (ms in listOf(5, 10, 20)) {
            for (index in listOf(0L, 1L, 2L, 999L, 4_000_000L)) {
                val pts = opusPtsUs(index, ms)
                assertEquals(index, opusFrameIndex(pts, ms))
                assertEquals(index, opusFrameIndex(pts + 7, ms))
                assertEquals(index, opusFrameIndex(pts - 7, ms))
            }
        }
        // 20 ms packets: the frame index the AUDIO branch computes from the timestamp (960 samples each).
        val offer = parseOffer(Net.json.parseToJsonElement(
            """{"type":"echo.offer","stream":"S","key":"000102030405060708090a0b0c0d0e0f","tag":1,
               "format":{"codec":"opus","rate":48000,"channels":2,"frame_ms":20,"bitrate":96000}}"""
        ).jsonObject)!!
        assertEquals("opus", offer.codec)
        assertEquals(20, offer.frameMs)
        val samplesPerFrame = offer.rate * offer.frameMs / 1000
        assertEquals(960, samplesPerFrame)
        assertEquals(7L, 7L * samplesPerFrame / samplesPerFrame)
    }
}

