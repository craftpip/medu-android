package pe.boniface.medu.player

import pe.boniface.medu.ui.stationUi

import android.net.Uri
import android.os.Looper
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Stands in for the ExoPlayer in the media session while this phone controls another device
 * (MĒDU Party, phase 3): the notification, lock screen, Bluetooth buttons and the volume keys
 * then show and drive that device, as with Spotify Connect.
 *
 * It also stands in while the account's last state is shown and nothing plays anywhere (G2/G3):
 * the notification shows that track, paused at its position, and Play continues it on this phone
 * ([PlayerConnection.resumeHere], the mini player's path), never the phone's own old queue.
 */
@UnstableApi
class RemoteDevicePlayer(private val connection: PlayerConnection) : SimpleBasePlayer(Looper.getMainLooper()) {

    /** The device's state changed (a poll or a command): show it. */
    fun refresh() = invalidateState()

    override fun getState(): State {
        val ui = connection.state.value
        ui.resume?.takeIf { ui.remote == null }?.let { return lastState(ui, it) }
        val r = ui.remote
        val t = r?.track
        val commands = Player.Commands.Builder().addAll(
            // No COMMAND_STOP: dismissing the notification (or a "stop" from a car or watch) must not
            // pause music on the other device; it only lets go of this phone's session.
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_REPEAT_MODE,
            // The system volume keys and slider drive the device (absolute 0–100). A key press on a
            // device whose volume isn't known does nothing rather than start from 0.
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        ).build().let { all ->
            // Tuned to an FM station: live, as this phone's own station is; no seeking, shuffle or repeat.
            if (r?.fm == null) all else all.buildUpon().removeAll(
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE,
            ).build()
        }
        val b = State.Builder()
            .setAvailableCommands(commands)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(100).build())
            .setDeviceVolume(r?.volume ?: 0)
            .setIsDeviceMuted(r?.muted == true)
            .setShuffleModeEnabled(r?.shuffle == true)
            .setRepeatMode(r?.repeatMode ?: Player.REPEAT_MODE_OFF)
        if (t == null) return b.setPlaybackState(Player.STATE_IDLE).build()
        val item = MediaItem.Builder()
            .setMediaId(t.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    // On a station, its name under the song too, as the player shows it.
                    .setArtist(r.fm?.let { fm -> stationUi(fm).name.let { n -> if (t.artist.isBlank()) n else "${t.artist} · $n" } } ?: t.artist)
                    .setStation(r.fm?.let { stationUi(it).name })
                    .setAlbumTitle(t.album)
                    // "Living-room PC" under the title, where Android shows the subtitle.
                    .setSubtitle("On ${r.device.name}")
                    .setArtworkUri(t.imageUrl?.let(Uri::parse))
                    .build()
            )
            .build()
        // Tuned to a station: live, with no length (no progress bar in the notification).
        val data = MediaItemData.Builder(t.id)
            .setMediaItem(item)
            .setDurationUs(if (t.durationMs > 0 && r.fm == null) t.durationMs * 1000 else androidx.media3.common.C.TIME_UNSET)
            .setIsSeekable(r.fm == null)
            .apply { if (r.fm != null) setIsDynamic(true).setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build()) }
            .build()
        return b
            .setPlaylist(ImmutableList.of(data))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(r.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs { connection.position() }
            .build()
    }

    /** The account's last state: paused here, on this phone's own volume; Play is the only action. */
    private fun lastState(ui: PlayerUi, last: pe.boniface.medu.data.LastState): State {
        val t = ui.track ?: last.track
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
        ).build()
        val item = MediaItem.Builder()
            .setMediaId(t.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album)
                    .setSubtitle(if (last.deviceName.isEmpty()) "Last played" else "Last played on ${last.deviceName}")
                    .setArtworkUri(t.imageUrl?.let(Uri::parse))
                    .build()
            )
            .build()
        val data = MediaItemData.Builder(t.id)
            .setMediaItem(item)
            .setDurationUs(if (t.durationMs > 0) t.durationMs * 1000 else androidx.media3.common.C.TIME_UNSET)
            .build()
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlaylist(ImmutableList.of(data))
            .setCurrentMediaItemIndex(0)
            // "Continuing here…": the move to this phone is on its way.
            .setPlaybackState(if (ui.buffering) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayWhenReady(ui.buffering, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs { connection.position() }
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val ui = connection.state.value
        if (ui.remote == null && ui.resume != null) {
            // The mini player's Play: move the account's state to this phone.
            if (playWhenReady) connection.resumeHere()
            return Futures.immediateVoidFuture()
        }
        connection.setRemotePlaying(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> connection.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> connection.previous()
            else -> connection.seekTo(positionMs.coerceAtLeast(0))
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        connection.setRemoteVolume(deviceVolume.coerceIn(0, 100))
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = step(+VOLUME_STEP)
    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = step(-VOLUME_STEP)

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        if (muted != (connection.state.value.remote?.muted == true)) connection.toggleRemoteMute()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (shuffleModeEnabled != (connection.state.value.remote?.shuffle == true)) connection.toggleShuffle()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        connection.setRemoteRepeat(repeatMode)
        return Futures.immediateVoidFuture()
    }

    private fun step(by: Int): ListenableFuture<*> {
        connection.stepRemoteVolume(by)
        return Futures.immediateVoidFuture()
    }

    companion object {
        /** One press of a volume key on the other device's 0–100 scale. */
        const val VOLUME_STEP = pe.boniface.medu.ui.VOLUME_KEY_STEP
    }
}
