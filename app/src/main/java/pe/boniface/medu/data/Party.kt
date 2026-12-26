package pe.boniface.medu.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * MĒDU Party: see and control every device you play on (docs/PARTY-PLAN.md).
 * On a MĒDU Server this uses /backend/v1/devices*; on plain Jellyfin the same calls go to
 * Jellyfin's own session remote control.
 */

/** One of the user's devices, as the Devices sheet shows it. */
data class Device(
    val id: String,
    /** Jellyfin's session id; null when the device is offline. */
    val sessionId: String?,
    val name: String,
    val client: String,
    val online: Boolean,
    val controllable: Boolean,
    /** This phone. */
    val current: Boolean,
    /** Epoch seconds. */
    val lastSeen: Double?,
    val playing: DevicePlayback?,
    /** What an idle or offline device last played. */
    val resume: DevicePlayback?,
    /** 0–100, or null when the device doesn't say. */
    val volume: Int?,
    val muted: Boolean,
    /** The account's active device, as the server marks it (one player per account). */
    val active: Boolean = false,
    /** Shuffle on that device, when the server knows it. */
    val shuffle: Boolean? = null,
    /** Player.REPEAT_MODE_* on that device, when the server knows it. */
    val repeatMode: Int? = null,
    /** A MĒDU FM station this device has been asked to tune in to (for 60 s after the ask), or null. */
    val tune: TuneRequest? = null,
    /** The endless mix that came with music moved to this device (for 60 s after the move), or null. */
    val mix: MixSent? = null,
) {
    val kind: DeviceKind get() = deviceKind(client)
}

enum class DeviceKind { Phone, Computer, Web, Other }

fun deviceKind(client: String): DeviceKind {
    // "MĒDU" → "medu"
    val c = java.text.Normalizer.normalize(client, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()
    return when {
        "android" in c || "ios" in c || "iphone" in c -> DeviceKind.Phone
        "web" in c || "browser" in c -> DeviceKind.Web
        "medu" in c || "desktop" in c || "linux" in c || "windows" in c || "mac" in c -> DeviceKind.Computer
        else -> DeviceKind.Other
    }
}

data class DevicePlayback(
    val track: Track,
    val paused: Boolean,
    val positionMs: Long,
    val queueLength: Int?,
    /** When the server last heard about it (epoch s), when it says. */
    val updated: Double? = null,
    /** The MĒDU FM station the device is tuned to (its [track] is the song on air), or null. */
    val fm: TunedStation? = null,
)

/**
 * A MĒDU FM station a device is tuned to, as playback reports (`MeduFm`) and the devices
 * snapshot (`now_playing.fm`) carry it. [frequency] is as the server gave it ("98.3"; "" = none).
 */
data class TunedStation(val id: String, val name: String, val frequency: String = "")

/**
 * A device asked to tune in to a station (`tune` in the devices snapshot, set by a `tune` command
 * or by moving a device that is on a station): [request] is unique to the ask, [at] its time
 * (epoch s). The MĒDU app on that device tunes in itself, once per request.
 */
data class TuneRequest(val stationId: String, val request: String, val at: Double, /** Paused on its way here: it arrives paused. */ val paused: Boolean = false, /** Only the schedule changed: nothing to start playing for. */ val reread: Boolean = false)

/**
 * An endless mix moved to a device with its music (`mix` in the devices snapshot): the radio
 * [session] its queue was topped up from where it came from, the [library] it plays from
 * (null = All Libraries), and the song that moved ([itemId]). The MĒDU app on that device keeps
 * the mix going, so the music doesn't end with the last song that was queued.
 */
data class MixSent(val session: String, val library: String?, val itemId: String, val request: String, val at: Double)

/** What `POST /devices/transfer` did: [stationId] when the source was on an FM station, which moved as a station (a tune request), not as its song. */
data class Moved(val stationId: String? = null)

/**
 * The account's one player state (`last_state` in `GET /backend/v1/devices`): the active
 * device's, else what any device played last. Shown when nothing is active, and resumed on this
 * phone by `POST /devices/transfer {"to": me}` (no `from`).
 */
data class LastState(
    val deviceId: String,
    val deviceName: String,
    val track: Track,
    val positionMs: Long,
    val paused: Boolean,
    val queueLength: Int?,
    val shuffle: Boolean = false,
    /** Player.REPEAT_MODE_* */
    val repeatMode: Int = 0,
    /** Epoch seconds. */
    val updated: Double? = null,
    /** The MĒDU FM station that state is (its track is only what was on air), or null. */
    val fm: TunedStation? = null,
)

/**
 * Where a remote device's song is now: its reported position, moved on by the time since the
 * report while it plays, and never past the end.
 */
fun extrapolate(positionMs: Long, paused: Boolean, reportedAt: Long, now: Long, durationMs: Long): Long {
    val moved = if (paused) positionMs else positionMs + (now - reportedAt).coerceAtLeast(0)
    return if (durationMs > 0) moved.coerceAtMost(durationMs) else moved
}

/**
 * The account's devices and which one is the active player (plans/one-player.md in medu-server).
 * [reported] says whether the server sent `active_device_id`; when it didn't, the app works the
 * active device out itself ([pe.boniface.medu.connect.deriveActive]).
 */
data class DeviceList(
    val devices: List<Device>,
    val activeId: String? = null,
    val reported: Boolean = false,
    /** The server's `last_state`; null when it has none or doesn't send it ([lastStateReported]). */
    val lastState: LastState? = null,
    val lastStateReported: Boolean = false,
) {
    val me: Device? get() = devices.firstOrNull { it.current }
    fun byId(id: String?): Device? = id?.let { i -> devices.firstOrNull { it.id == i } }
}

/** A volume key press on another device's 0–100 scale; null when its volume isn't known. */
fun stepVolume(current: Int?, by: Int): Int? = current?.let { (it + by).coerceIn(0, 100) }

/** What a MĒDU Server or Jellyfin can do for Party. */
interface Party {
    suspend fun devices(): List<Device>
    /** The devices with the active one; plain Jellyfin has none. */
    suspend fun deviceList(): DeviceList = DeviceList(devices())
    /** A message from `WS /backend/v1/devices/socket`, or null for anything else (pings). */
    fun parseDeviceMessage(text: String): DeviceList? = null
    /** Move what plays on [from] (or whatever plays, or played last) to [to], and stop the source. */
    suspend fun transfer(to: Device, from: Device? = null)
    /** [transfer], saying what moved; servers that don't say: an ordinary move. */
    suspend fun moveTo(to: Device, from: Device? = null): Moved {
        transfer(to, from)
        return Moved()
    }
    /** Ask [device] to tune in to MĒDU FM station [stationId] (`tune`); servers without it refuse. */
    suspend fun tune(device: Device, stationId: String): Unit = throw ApiException("This server can't move radio stations", 501)
    suspend fun command(
        device: Device,
        action: String,
        positionMs: Long? = null,
        volume: Int? = null,
        itemIds: List<String> = emptyList(),
        startIndex: Int = 0,
        /** Shuffle on or off, for [PartyAction.SHUFFLE]. */
        on: Boolean? = null,
        /** Player.REPEAT_MODE_*, for [PartyAction.REPEAT]. */
        repeatMode: Int? = null,
    )
    /** The queue a device is playing (`GET /backend/v1/devices/{id}/queue`); null when the server can't say. */
    suspend fun deviceQueue(device: Device): DeviceQueue? = null
    /** Play [device]'s recorded queue from queue index [index] (`queue_jump`); servers without it refuse. */
    suspend fun queueJump(device: Device, index: Int): Unit = throw ApiException("This server can't jump in another device's queue", 501)
    /** Forget an offline device (`DELETE /backend/v1/devices/{id}`). */
    suspend fun forget(device: Device): Unit = throw ApiException("This server can't forget devices")
}

/**
 * Another device's queue: a window of it, with the current track at [index]. [indexes] (or
 * [start], the queue index of the first entry) place each entry in the device's whole queue, for
 * `queue_jump`; null from servers that don't say.
 */
data class DeviceQueue(
    val deviceId: String,
    val index: Int,
    val tracks: List<Track>,
    val start: Int? = null,
    val indexes: List<Int>? = null,
) {
    /** The device's queue index of entry [i], or null when the server didn't say. */
    fun absoluteIndex(i: Int): Int? =
        indexes?.takeIf { it.size == tracks.size }?.getOrNull(i) ?: start?.let { it + i }
}

/** The server's names for Player.REPEAT_MODE_OFF / ONE / ALL. */
fun repeatWord(mode: Int): String = when (mode) {
    1 -> "one"
    2 -> "all"
    else -> "off"
}

fun repeatFromWord(word: String?): Int? = when (word?.lowercase()) {
    "off", "repeatnone", "none" -> 0
    "one", "repeatone" -> 1
    "all", "repeatall" -> 2
    else -> null
}

object PartyAction {
    const val PLAY_PAUSE = "play_pause"
    const val PAUSE = "pause"
    const val RESUME = "resume"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val STOP = "stop"
    const val SEEK = "seek"
    const val VOLUME = "volume"
    const val TOGGLE_MUTE = "toggle_mute"
    const val PLAY = "play"
    const val PLAY_NEXT = "play_next"
    const val PLAY_LAST = "play_last"
    const val SHUFFLE = "shuffle"
    const val REPEAT = "repeat"
    /** Play the device's recorded queue from a queue index (`{"index": n}`). */
    const val QUEUE_JUMP = "queue_jump"
    /** Tune in to a MĒDU FM station (`{"station_id": id}`): a station moves as a station, never as its song. */
    const val TUNE = "tune"
    /** The server takes at most this many item ids per play command. */
    const val MAX_IDS = 200
}

/** The ids to send for a play command: at most [PartyAction.MAX_IDS] around the start, and the start's index in them. */
fun playWindow(ids: List<String>, start: Int): Pair<List<String>, Int> {
    if (ids.size <= PartyAction.MAX_IDS) return ids to start.coerceIn(0, (ids.size - 1).coerceAtLeast(0))
    val from = (start - 10).coerceIn(0, ids.size - PartyAction.MAX_IDS)
    return ids.subList(from, from + PartyAction.MAX_IDS) to (start - from)
}

// ------------------------------------------------------------------ MĒDU Server wire format

@Serializable
internal data class PartyTrackBody(
    val id: String = "",
    val name: String? = null,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    @SerialName("album_id") val albumId: String? = null,
    @SerialName("image_id") val imageId: String? = null,
    /** The image's tag, from servers that send it: part of the URL, so a changed cover is fetched again. */
    @SerialName("image_tag") val imageTag: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Double? = null,
)

/** `now_playing.fm`: the station the device is tuned to (MĒDU Server; absent from older ones). */
@Serializable
internal data class PartyFmBody(
    val id: String = "",
    val name: String? = null,
    val frequency: String? = null,
)

@Serializable
internal data class PartyPlaybackBody(
    val track: PartyTrackBody? = null,
    val fm: PartyFmBody? = null,
    val paused: Boolean = false,
    @SerialName("position_seconds") val positionSeconds: Double = 0.0,
    @SerialName("queue_length") val queueLength: Int? = null,
    val updated: Double? = null,
)

@Serializable
internal data class LastStateBody(
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("device_name") val deviceName: String? = null,
    val track: PartyTrackBody? = null,
    @SerialName("position_seconds") val positionSeconds: Double = 0.0,
    val paused: Boolean = true,
    @SerialName("queue_length") val queueLength: Int? = null,
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val updated: Double? = null,
    val fm: PartyFmBody? = null,
)

@Serializable
internal data class PartyDeviceBody(
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("session_id") val sessionId: String? = null,
    val name: String? = null,
    val client: String? = null,
    val online: Boolean = false,
    val controllable: Boolean = false,
    val current: Boolean = false,
    @SerialName("last_seen") val lastSeen: Double? = null,
    @SerialName("now_playing") val nowPlaying: PartyPlaybackBody? = null,
    val resume: PartyPlaybackBody? = null,
    /** A number, maybe with a fraction ("80.0" once the server has stored it). */
    val volume: Double? = null,
    val muted: Boolean = false,
    val active: Boolean? = null,
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val tune: PartyTuneBody? = null,
    val mix: PartyMixBody? = null,
)

@Serializable
internal data class PartyMixBody(
    val session: String = "",
    val library: String? = null,
    @SerialName("item_id") val itemId: String = "",
    val request: String = "",
    val at: Double = 0.0,
)

@Serializable
internal data class PartyTuneBody(
    @SerialName("station_id") val stationId: String = "",
    val paused: Boolean = false,
    val reread: Boolean = false,
    val request: String = "",
    val at: Double = 0.0,
)

@Serializable
internal data class PartyDevicesBody(val devices: List<PartyDeviceBody> = emptyList())

/** An image id and its tag (when known) to a cover URL. */
typealias CoverUrl = (id: String, tag: String?) -> String?

/** Devices from `GET /backend/v1/devices`; [image] turns an image id into a cover URL. */
internal fun parseDevices(json: String, image: CoverUrl): List<Device> = parseDeviceList(json, image).devices

/** `GET /backend/v1/devices` with the active device, when the server says which it is. */
internal fun parseDeviceList(json: String, image: CoverUrl): DeviceList =
    deviceListOf(Net.json.parseToJsonElement(json) as JsonObject, image)

/** A devices socket message: `{"type":"devices", ...the GET body...}`; null for pings and anything else. */
internal fun parseDevicesMessage(text: String, image: CoverUrl): DeviceList? = runCatching {
    val m = Net.json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
    if ((m["type"] as? JsonPrimitive)?.content != "devices") return@runCatching null
    deviceListOf(m, image)
}.getOrNull()

private fun deviceListOf(o: JsonObject, image: CoverUrl): DeviceList {
    val devices = deviceBodies(Net.json.decodeFromJsonElement(PartyDevicesBody.serializer(), o), image)
    val reported = "active_device_id" in o
    val id = (o["active_device_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: if (reported) null else devices.firstOrNull { it.active }?.id
    val last = (o["last_state"] as? JsonObject)?.let { j ->
        runCatching { Net.json.decodeFromJsonElement(LastStateBody.serializer(), j) }.getOrNull()
    }?.let { lastStateOf(it, devices, image) }
        // Only what the active device has now: never another device's older music (2026-12-21
        // the phone took the computer's paused station instead of sending its own song there).
        ?.takeIf { it.deviceId == id }
    return DeviceList(devices, id, reported || devices.any { it.active }, last, "last_state" in o)
}

private fun trackOf(t: PartyTrackBody, image: CoverUrl): Track = Track(
    id = t.id,
    title = t.name.orEmpty(),
    artist = t.artists.joinToString(", "),
    album = t.album.orEmpty(),
    albumId = t.albumId,
    durationMs = ((t.durationSeconds ?: 0.0) * 1000).toLong(),
    imageUrl = image(t.imageId ?: t.id, t.imageTag),
)

private fun lastStateOf(b: LastStateBody, devices: List<Device>, image: CoverUrl): LastState? {
    val t = b.track?.takeIf { it.id.isNotEmpty() } ?: return null
    if (b.deviceId.isEmpty()) return null
    return LastState(
        deviceId = b.deviceId,
        deviceName = b.deviceName?.ifBlank { null } ?: devices.firstOrNull { it.id == b.deviceId }?.name ?: b.deviceId,
        track = trackOf(t, image),
        positionMs = (b.positionSeconds.coerceAtLeast(0.0) * 1000).toLong(),
        paused = b.paused,
        queueLength = b.queueLength,
        shuffle = b.shuffle == true,
        repeatMode = repeatFromWord(b.repeat) ?: 0,
        updated = b.updated,
        fm = b.fm?.takeIf { it.id.isNotEmpty() }?.let { TunedStation(it.id, it.name.orEmpty(), it.frequency.orEmpty()) },
    )
}

private fun deviceBodies(body: PartyDevicesBody, image: CoverUrl): List<Device> {
    fun playback(p: PartyPlaybackBody?): DevicePlayback? {
        val t = p?.track ?: return null
        if (t.id.isEmpty()) return null
        return DevicePlayback(
            track = trackOf(t, image),
            paused = p.paused,
            positionMs = (p.positionSeconds * 1000).toLong(),
            queueLength = p.queueLength,
            updated = p.updated,
            fm = p.fm?.takeIf { it.id.isNotEmpty() }?.let { TunedStation(it.id, it.name.orEmpty(), it.frequency.orEmpty()) },
        )
    }
    // Devices that aren't connected aren't listed, and no other device's last music is kept:
    // what another device played before is never shown or brought here (2026-12-21).
    return body.devices.filter { it.deviceId.isNotEmpty() && (it.online || it.current) }.map { d ->
        Device(
            id = d.deviceId,
            sessionId = d.sessionId,
            name = d.name?.ifBlank { null } ?: d.deviceId,
            client = d.client.orEmpty(),
            online = d.online,
            controllable = d.controllable,
            current = d.current,
            lastSeen = d.lastSeen,
            playing = playback(d.nowPlaying),
            resume = if (d.current) playback(d.resume) else null,
            volume = d.volume?.let { Math.round(it).toInt().coerceIn(0, 100) },
            muted = d.muted,
            active = d.active == true,
            shuffle = d.shuffle,
            repeatMode = repeatFromWord(d.repeat),
            tune = d.tune?.takeIf { it.stationId.isNotEmpty() && it.request.isNotEmpty() }?.let { TuneRequest(it.stationId, it.request, it.at, it.paused, it.reread) },
            mix = d.mix?.takeIf { it.itemId.isNotEmpty() && it.request.isNotEmpty() }?.let { MixSent(it.session, it.library, it.itemId, it.request, it.at) },
        )
    }
}

internal fun commandBody(
    device: Device, action: String, positionMs: Long?, volume: Int?, itemIds: List<String>, startIndex: Int,
    on: Boolean? = null, repeatMode: Int? = null, index: Int? = null, stationId: String? = null,
): JsonObject {
    val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
        "device_id" to JsonPrimitive(device.id),
        "action" to JsonPrimitive(action),
    )
    if (positionMs != null) m["position_seconds"] = JsonPrimitive(positionMs / 1000.0)
    if (volume != null) m["volume"] = JsonPrimitive(volume.coerceIn(0, 100))
    if (itemIds.isNotEmpty()) {
        m["item_ids"] = JsonArray(itemIds.map(::JsonPrimitive))
        m["start_index"] = JsonPrimitive(startIndex)
    }
    if (on != null) m["on"] = JsonPrimitive(on)
    if (repeatMode != null) m["mode"] = JsonPrimitive(repeatWord(repeatMode))
    if (index != null) m["index"] = JsonPrimitive(index)
    if (stationId != null) m["station_id"] = JsonPrimitive(stationId)
    return JsonObject(m)
}

// ------------------------------------------------------------------ richer playback reports

/** The player's state that goes with each playback report, so other devices can show and control it. */
data class PlayState(
    /** System media volume, 0–100. */
    val volume: Int,
    val muted: Boolean,
    /** Player.REPEAT_MODE_OFF / ONE / ALL */
    val repeatMode: Int,
    val shuffle: Boolean,
    /** Track ids in play order. */
    val queue: List<String>,
    val index: Int,
    /** The MĒDU FM station this phone is tuned to (the report is for one of its songs), or null. */
    val fm: TunedStation? = null,
    /** The endless mix the queue is topped up from, so it goes on where the music is moved to. */
    val radio: SavedRadio? = null,
)

/** Reports must stay under 64 KB for the server to record them. */
const val REPORT_QUEUE_LIMIT = 500

fun repeatName(mode: Int): String = when (mode) {
    1 -> "RepeatOne"   // Player.REPEAT_MODE_ONE
    2 -> "RepeatAll"   // Player.REPEAT_MODE_ALL
    else -> "RepeatNone"
}

/** The body of a `Sessions/Playing*` report. Queue entries are named "q<index>" so the current one can be found. */
fun reportBody(trackId: String, positionMs: Long, paused: Boolean, state: PlayState?): JsonObject {
    val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
        "ItemId" to JsonPrimitive(trackId),
        "PositionTicks" to JsonPrimitive(positionMs * 10_000),
        "IsPaused" to JsonPrimitive(paused),
        "CanSeek" to JsonPrimitive(true),
        "PlayMethod" to JsonPrimitive("DirectPlay"),
    )
    if (state != null) {
        m["VolumeLevel"] = JsonPrimitive(state.volume.coerceIn(0, 100))
        m["IsMuted"] = JsonPrimitive(state.muted)
        m["RepeatMode"] = JsonPrimitive(repeatName(state.repeatMode))
        m["ShuffleMode"] = JsonPrimitive(if (state.shuffle) "Shuffle" else "Sorted")
        if (state.queue.isNotEmpty()) {
            val half = REPORT_QUEUE_LIMIT / 2
            val from = (state.index - half).coerceIn(0, (state.queue.size - REPORT_QUEUE_LIMIT).coerceAtLeast(0))
            val to = (from + REPORT_QUEUE_LIMIT).coerceAtMost(state.queue.size)
            m["NowPlayingQueue"] = JsonArray((from until to).map { i ->
                JsonObject(mapOf("Id" to JsonPrimitive(state.queue[i]), "PlaylistItemId" to JsonPrimitive("q$i")))
            })
            m["PlaylistItemId"] = JsonPrimitive("q${state.index}")
        }
        // Tuned to a station: other devices show it as live radio rather than as an ordinary song.
        // An endless mix: the device the music is moved to keeps it going.
        state.radio?.let { r ->
            m["MeduRadio"] = JsonObject(
                mapOf(
                    "Session" to JsonPrimitive(r.session),
                    "Title" to JsonPrimitive(""),
                    "Library" to (if (r.libraryId.isEmpty()) kotlinx.serialization.json.JsonNull else JsonPrimitive(r.libraryId)),
                ),
            )
        }
        state.fm?.let { s ->
            m["MeduFm"] = JsonObject(
                mapOf("Id" to JsonPrimitive(s.id), "Name" to JsonPrimitive(s.name), "Frequency" to JsonPrimitive(s.frequency)),
            )
        }
    }
    return JsonObject(m)
}

/** Android's media volume steps ↔ the 0–100 scale other devices use. */
fun volumePercent(step: Int, max: Int): Int = if (max <= 0) 0 else ((step * 100.0) / max).let(Math::round).toInt().coerceIn(0, 100)

fun volumeStep(percent: Int, max: Int): Int = if (max <= 0) 0 else Math.round(percent.coerceIn(0, 100) * max / 100.0).toInt().coerceIn(0, max)
