package pe.boniface.medu.api

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pe.boniface.medu.data.ApiException
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.DeviceQueue
import pe.boniface.medu.data.DeviceQueueBody
import pe.boniface.medu.data.deviceQueueOf
import pe.boniface.medu.connect.JfSession
import pe.boniface.medu.data.Net
import pe.boniface.medu.connect.PLAYSTATE_COMMANDS
import pe.boniface.medu.connect.PLAY_COMMANDS
import pe.boniface.medu.data.Party
import pe.boniface.medu.data.PartyAction
import pe.boniface.medu.data.commandBody
import pe.boniface.medu.data.parseDeviceList
import pe.boniface.medu.data.parseDevicesMessage
import pe.boniface.medu.data.playWindow
import pe.boniface.medu.data.repeatName
import pe.boniface.medu.connect.sessionDevices
import pe.boniface.medu.connect.sessionQueue

/**
 * MĒDU Connect: the user's devices, what plays on them, and moving or controlling playback.
 * [MeduConnect] uses the MĒDU Server's `/backend/v1/devices` endpoints; [JellyfinConnect]
 * is the plain-Jellyfin fallback built on `/Sessions`.
 */
interface ConnectApi : Party {
    /** `WS /backend/v1/devices/socket`, or null when the server has none (plain Jellyfin). */
    fun devicesSocketUrl(): String?
}

/** `GET/POST /backend/v1/devices…` (medu_server/api.py). */
class MeduConnect(private val req: Requests, private val map: Mappers = Mappers(req.base)) : ConnectApi {
    override fun devicesSocketUrl(): String = webSocket(req.backendUrl("devices/socket"))

    override suspend fun devices(): List<Device> = deviceList().devices

    override suspend fun deviceList(): DeviceList = parseDeviceList(req.backend("GET", "devices"), map::coverFor)

    override fun parseDeviceMessage(text: String): DeviceList? = parseDevicesMessage(text, map::coverFor)

    override suspend fun transfer(to: Device, from: Device?) {
        moveTo(to, from)
    }

    override suspend fun moveTo(to: Device, from: Device?): pe.boniface.medu.data.Moved {
        val m = linkedMapOf<String, JsonElement>("to" to JsonPrimitive(to.id))
        if (from != null) m["from"] = JsonPrimitive(from.id)
        val body = req.backend("POST", "devices/transfer", body = JsonObject(m))
        return pe.boniface.medu.data.movedOf(body)
    }

    override suspend fun tune(device: Device, stationId: String) {
        req.backend("POST", "devices/command", body = commandBody(device, PartyAction.TUNE, null, null, emptyList(), 0, stationId = stationId))
    }

    override suspend fun deviceQueue(device: Device): DeviceQueue {
        val body = Net.json.decodeFromString<DeviceQueueBody>(req.backend("GET", "devices/${device.id}/queue", mapOf("limit" to 100)))
        return deviceQueueOf(body, device, map::track)
    }

    override suspend fun queueJump(device: Device, index: Int) {
        req.backend("POST", "devices/command", body = commandBody(device, PartyAction.QUEUE_JUMP, null, null, emptyList(), 0, index = index))
    }

    override suspend fun forget(device: Device) {
        req.backend("DELETE", "devices/${device.id}")
    }

    override suspend fun command(
        device: Device, action: String, positionMs: Long?, volume: Int?, itemIds: List<String>, startIndex: Int,
        on: Boolean?, repeatMode: Int?,
    ) {
        req.backend("POST", "devices/command", body = commandBody(device, action, positionMs, volume, itemIds, startIndex, on, repeatMode))
    }
}

/** Plain Jellyfin: devices are this user's `/Sessions`, controlled through Jellyfin's session commands. */
class JellyfinConnect(private val req: Requests, private val map: Mappers = Mappers(req.base)) : ConnectApi {
    private val session get() = req.session

    override fun devicesSocketUrl(): String? = null

    private suspend fun sessions(): List<JfSession> =
        Net.json.decodeFromString(req.get("Sessions", mapOf("activeWithinSeconds" to 960)))

    override suspend fun devices(): List<Device> = deviceList().devices

    override suspend fun deviceList(): DeviceList = DeviceList(sessionDevices(sessions(), session.userId, session.deviceId, map::track))

    override fun parseDeviceMessage(text: String): DeviceList? = parseDevicesMessage(text, map::coverFor)

    override suspend fun transfer(to: Device, from: Device?) {
        // Play the source's queue on the target, then stop the source.
        val all = sessions()
        val source = all.firstOrNull { s -> if (from != null) s.deviceId == from.id else s.deviceId != to.id && s.nowPlayingItem != null }
            ?: throw ApiException("Nothing is playing to move")
        val (ids, index) = sessionQueue(source) ?: throw ApiException("Nothing is playing on that device")
        val (window, start) = playWindow(ids, index)
        command(to, PartyAction.PLAY, (source.playState?.positionTicks ?: 0) / 10_000, itemIds = window, startIndex = start)
        runCatching { req.send("POST", "Sessions/${source.id}/Playing/Stop") }
    }

    // Jellyfin can't say what another session has queued.
    override suspend fun deviceQueue(device: Device): DeviceQueue? = null

    override suspend fun command(
        device: Device, action: String, positionMs: Long?, volume: Int?, itemIds: List<String>, startIndex: Int,
        on: Boolean?, repeatMode: Int?,
    ) {
        val sid = device.sessionId ?: throw ApiException("That device is offline")
        PLAYSTATE_COMMANDS[action]?.let { cmd ->
            val q = if (action == PartyAction.SEEK) mapOf("seekPositionTicks" to (positionMs ?: 0) * 10_000) else emptyMap()
            req.send("POST", "Sessions/$sid/Playing/$cmd", q)
            return
        }
        PLAY_COMMANDS[action]?.let { cmd ->
            val q = mutableMapOf<String, Any?>("playCommand" to cmd, "itemIds" to itemIds.joinToString(","))
            if (cmd == "PlayNow") {
                q["startIndex"] = startIndex
                q["startPositionTicks"] = (positionMs ?: 0) * 10_000
            }
            req.send("POST", "Sessions/$sid/Playing", q)
            return
        }
        val general = when (action) {
            PartyAction.VOLUME -> JsonObject(mapOf("Name" to JsonPrimitive("SetVolume"), "Arguments" to JsonObject(mapOf("Volume" to JsonPrimitive((volume ?: 0).toString())))))
            PartyAction.TOGGLE_MUTE -> JsonObject(mapOf("Name" to JsonPrimitive("ToggleMute"), "Arguments" to JsonObject(emptyMap())))
            PartyAction.SHUFFLE -> JsonObject(mapOf("Name" to JsonPrimitive("SetShuffleQueue"), "Arguments" to JsonObject(mapOf("ShuffleMode" to JsonPrimitive(if (on == true) "Shuffle" else "Sorted")))))
            PartyAction.REPEAT -> JsonObject(mapOf("Name" to JsonPrimitive("SetRepeatMode"), "Arguments" to JsonObject(mapOf("RepeatMode" to JsonPrimitive(repeatName(repeatMode ?: 0))))))
            else -> throw ApiException("Unknown action")
        }
        req.send("POST", "Sessions/$sid/Command", body = general)
    }
}
