package pe.boniface.medu.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Moving playback between devices while one is on a MĒDU FM station: the station moves, never
 * its song. A station's songs are its plan, not something to play from a seek bar, so the device
 * the music goes to tunes in to the station itself (a `tune` command, or the tune request the
 * server sets when a station's device is moved), and joins it where it has got to.
 */

/** Selecting a station changes what the current destination plays; it never moves playback. */
suspend fun tuneFmAtDestination(
    stationId: String,
    destination: Device?,
    tuneHere: (String) -> Unit,
    tuneThere: suspend (Device, String) -> Result<Unit>,
): Result<Unit> = if (destination == null || destination.current) {
    tuneHere(stationId)
    Result.success(Unit)
} else {
    tuneThere(destination, stationId)
}

/** [Moved] from a `POST /devices/transfer` answer: `station_id` when a station moved. */
internal fun movedOf(body: String): Moved = runCatching {
    val o = Net.json.parseToJsonElement(body) as? JsonObject
    Moved((o?.get("station_id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() })
}.getOrDefault(Moved())

/**
 * The station [d] is on: this phone's own ([localTuned], what it is tuned to now), or another
 * device's as the devices snapshot says (what it plays; what it last played when it plays nothing).
 */
fun stationOn(d: Device?, localTuned: TunedStation?): TunedStation? = when {
    d == null -> null
    d.current -> localTuned
    else -> d.playing?.fm ?: d.resume?.fm?.takeIf { d.playing == null }
}

/** How playback moves when its source is on a station. */
sealed interface FmMove {
    val stationId: String

    /** Tune this phone in; [pause] the device it came from first (null: nothing to pause there). */
    data class TuneHere(override val stationId: String, val pause: Device?) : FmMove

    /**
     * Ask [to] to tune in. Once it has the ask: this phone leaves the station ([leaveHere]: it was
     * the source), or [pause] the device it came from.
     */
    data class TuneThere(override val stationId: String, val to: Device, val leaveHere: Boolean, val pause: Device?) : FmMove
}

/**
 * Moving playback from [from] to [to]: an [FmMove] when [from] is on a station ([localTuned]:
 * the station this phone is tuned to), null for an ordinary move (or nowhere to move it).
 */
fun planFmMove(from: Device?, to: Device, localTuned: TunedStation?): FmMove? {
    if (from != null && from.id == to.id) return null
    val station = stationOn(from, localTuned) ?: return null
    val pause = from?.takeIf { !it.current && it.playing != null }
    return if (to.current) FmMove.TuneHere(station.id, pause)
    else FmMove.TuneThere(station.id, to, leaveHere = from?.current == true, pause = pause)
}

/**
 * Carries out an [FmMove]. The effects are passed in, so the order of things is tested without
 * the app: a station is asked for on the other device before this phone lets go of it, and if
 * the ask fails the station plays on here (tuned in again if it had stopped), with a message.
 */
class FmMoves(
    /** Send the `tune` command. */
    private val tuneThere: suspend (Device, String) -> Result<Unit>,
    /** Pause another device. */
    private val pause: (Device) -> Unit,
    /** Tune this phone in (showing the dial when the app is on screen). */
    private val tuneHere: (String) -> Unit,
    /** This phone leaves the station: its songs go with it, and nothing is left to play. */
    private val leaveHere: () -> Unit,
    /** Control [Device] from now on; null: this phone. */
    private val follow: (Device?) -> Unit,
    /** The station this phone is on now, or null. */
    private val liveHere: () -> String?,
    private val message: (String) -> Unit,
) {
    suspend fun run(m: FmMove) {
        when (m) {
            is FmMove.TuneHere -> {
                follow(null)
                m.pause?.let(pause)
                tuneHere(m.stationId)
            }
            is FmMove.TuneThere -> {
                val sent = tuneThere(m.to, m.stationId)
                if (sent.isFailure) {
                    message("Couldn't move the radio to ${m.to.name}")
                    // The station was this phone's: it plays on here, never as an ordinary song.
                    if (m.leaveHere && liveHere() != m.stationId) tuneHere(m.stationId)
                    return
                }
                if (m.leaveHere) leaveHere()
                m.pause?.let(pause)
                follow(m.to)
                message("Playing on ${m.to.name}")
            }
        }
    }
}

/**
 * Tune requests addressed to this phone (its own entry in the devices snapshot, `current`), each
 * acted on once: a request seen again, or one older than [windowSec] by [nowSec] (the server's
 * clock as near as this phone knows it), is passed over.
 */
class TuneRequests(private val windowSec: Double = 60.0, private val kept: Int = 32) {
    private val handled = LinkedHashSet<String>()
    private var current: TuneRequest? = null

    /**
     * The request last taken is gone from this phone's entry while it was still fresh: something
     * else was put on here after it. Commands and the device list come over two connections, so a
     * list from before a song was sent here can arrive after the song (2026-12-17 22:53:51: the
     * station then came in over it). True once.
     */
    fun calledOff(list: DeviceList?, nowSec: Double): Boolean {
        val t = current ?: return false
        val me = list?.me ?: return false
        if (me.tune?.request == t.request) return false
        current = null
        // The server forgets a request after a minute by itself: that calls nothing off.
        return me.tune == null && nowSec - t.at < windowSec - 10
    }

    /**
     * The request last taken has since been paused (true) or played on (false), or null when
     * nothing changed. The pause itself comes over another connection and may have been here
     * before the request it was for (2026-12-17 23:51:57, by 25 ms, and was lost).
     */
    fun pausedSince(list: DeviceList?, nowSec: Double): Boolean? {
        val t = current ?: return null
        val now = list?.me?.tune?.takeIf { it.request == t.request } ?: return null
        if (now.paused == t.paused) return null
        current = now
        return now.paused.takeIf { nowSec - t.at < 6 }
    }

    /** The station to tune in to, or null. */
    fun take(list: DeviceList?, nowSec: Double): String? {
        val t = list?.me?.tune ?: return null
        if (!handled.add(t.request)) return null
        while (handled.size > kept) handled.remove(handled.first())
        if (nowSec - t.at > windowSec) return null
        current = t
        return t.stationId
    }
}
