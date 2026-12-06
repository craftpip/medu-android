package pe.boniface.medu.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.findPlace
import pe.boniface.medu.data.notePlace
import pe.boniface.medu.ui.formatTime

/**
 * Places in long tracks: a song over twenty minutes picks up where it was left the next time it
 * plays (persisted). Not while an FM station is live, which has its own clock. As the desktop
 * app's `keep_place` and `place_of`.
 */
class PlaceKeeper(private val app: AppContainer) {
    /** Remember where the current track is, if it is a long one. */
    fun keep(p: Player) {
        if (app.fm.isLive || p.playbackState == Player.STATE_IDLE) return
        val item = p.currentMediaItem ?: return
        note(item, p.currentPosition, p.duration)
    }

    private fun note(item: MediaItem, positionMs: Long, durationMs: Long) {
        // A station's song, even just after the station was left: that place is the station's clock, not the listener's.
        if (Fm.fromStation(item)) return
        val t = PlayerConnection.trackOf(item) ?: return
        val length = durationMs.takeIf { it > 0 } ?: t.durationMs
        app.store.updatePlaces { notePlace(it, t.id, positionMs, length) }
    }

    /** Watches the player: keeps places as tracks are left and picks long ones up where they were. */
    fun watch(p: Player): Player.Listener = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // Moved on to another track (it ended, or Next): where the old one was left.
            if (old.mediaItemIndex != new.mediaItemIndex && !app.fm.isLive) old.mediaItem?.let { note(it, old.positionMs, C_UNSET) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) keep(p)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem == null || app.fm.isLive || Fm.fromStation(mediaItem) || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
            // Only a track starting from its beginning: a restored queue already knows where it was.
            if (p.currentPosition > 1_500) return
            val t = PlayerConnection.trackOf(mediaItem) ?: return
            val at = findPlace(app.store.places(), t.id, t.durationMs) ?: return
            p.seekTo(at)
            app.message("Picking up at ${formatTime(at)}")
        }
    }

    private companion object {
        /** No length known here: the track's own is used. */
        const val C_UNSET = -1L
    }
}
