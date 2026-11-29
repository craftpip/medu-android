package pe.boniface.medu.connect

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.JfItem
import pe.boniface.medu.data.PartyAction
import pe.boniface.medu.data.Track

/*
 * Plain Jellyfin (no MĒDU Server): the user's devices are its `/Sessions`, controlled with
 * Jellyfin's own session commands ([pe.boniface.medu.api.JellyfinConnect]).
 */

@Serializable
internal data class JfPlayState(
    @SerialName("PositionTicks") val positionTicks: Long? = null,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("VolumeLevel") val volumeLevel: Int? = null,
    @SerialName("IsMuted") val isMuted: Boolean = false,
)

@Serializable
internal data class JfQueueEntry(@SerialName("Id") val id: String = "", @SerialName("PlaylistItemId") val playlistItemId: String? = null)

@Serializable
internal data class JfSession(
    @SerialName("Id") val id: String = "",
    @SerialName("DeviceId") val deviceId: String = "",
    @SerialName("DeviceName") val deviceName: String? = null,
    @SerialName("Client") val client: String? = null,
    @SerialName("UserId") val userId: String? = null,
    @SerialName("SupportsRemoteControl") val supportsRemoteControl: Boolean = false,
    @SerialName("NowPlayingItem") val nowPlayingItem: JfItem? = null,
    @SerialName("PlayState") val playState: JfPlayState? = null,
    @SerialName("NowPlayingQueue") val queue: List<JfQueueEntry> = emptyList(),
    @SerialName("PlaylistItemId") val playlistItemId: String? = null,
)

/** Devices from Jellyfin's `GET Sessions`, for servers without MĒDU Party. */
internal fun sessionDevices(sessions: List<JfSession>, userId: String, ownDeviceId: String, track: (JfItem) -> Track): List<Device> {
    fun same(a: String?, b: String) = a?.replace("-", "")?.lowercase() == b.replace("-", "").lowercase()
    return sessions
        .filter { it.id.isNotEmpty() && it.deviceId.isNotEmpty() && same(it.userId, userId) }
        .filter { it.supportsRemoteControl || it.nowPlayingItem != null }
        .map { s ->
            val item = s.nowPlayingItem
            Device(
                id = s.deviceId,
                sessionId = s.id,
                name = s.deviceName?.ifBlank { null } ?: s.deviceId,
                client = s.client.orEmpty(),
                online = true,
                controllable = s.supportsRemoteControl,
                current = s.deviceId == ownDeviceId,
                lastSeen = null,
                playing = item?.let {
                    DevicePlayback(track(it), s.playState?.isPaused == true, (s.playState?.positionTicks ?: 0) / 10_000, s.queue.size.takeIf { n -> n > 0 })
                },
                resume = null,
                volume = s.playState?.volumeLevel,
                muted = s.playState?.isMuted == true,
            )
        }
        .sortedWith(compareBy({ !it.current }, { it.playing == null }))
}

/** A session's queue and where it is in it, for moving it to another device. */
internal fun sessionQueue(s: JfSession): Pair<List<String>, Int>? {
    val item = s.nowPlayingItem ?: return null
    val ids = s.queue.map { it.id }.filter { it.isNotEmpty() }
    val byEntry = s.playlistItemId?.let { pid -> s.queue.indexOfFirst { it.playlistItemId == pid } }?.takeIf { it >= 0 }
    val index = byEntry ?: ids.indexOf(item.id).takeIf { it >= 0 }
    return if (index == null) listOf(item.id) to 0 else ids to index
}

/** Jellyfin's Playstate command names for the actions that map onto one. */
internal val PLAYSTATE_COMMANDS = mapOf(
    PartyAction.PLAY_PAUSE to "PlayPause",
    PartyAction.PAUSE to "Pause",
    PartyAction.RESUME to "Unpause",
    PartyAction.NEXT to "NextTrack",
    PartyAction.PREVIOUS to "PreviousTrack",
    PartyAction.STOP to "Stop",
    PartyAction.SEEK to "Seek",
)

internal val PLAY_COMMANDS = mapOf(
    PartyAction.PLAY to "PlayNow",
    PartyAction.PLAY_NEXT to "PlayNext",
    PartyAction.PLAY_LAST to "PlayLast",
)

