package pe.boniface.medu.player

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pe.boniface.medu.data.SavedFm
import pe.boniface.medu.data.Track
import pe.boniface.medu.data.TunedStation

/** A station's songs never stay on the player as ordinary songs once the station is left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FmQueueTest {
    private fun track(id: String) = Track(id = id, title = "Song $id", durationMs = 200_000)
    private fun song(id: String) = PlayerConnection.item(track(id), "http://localhost/$id.mp3")
    private fun aired(id: String) = Fm.onAir(song(id))

    private fun ids(p: ExoPlayer) = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }

    @Test
    fun leavingAStationTakesAllItsSongsOut() {
        val p = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        try {
            p.setMediaItems(listOf(aired("a"), aired("b"), aired("c")), 1, 3_600_000)
            p.prepare()
            assertTrue(Fm.fromStation(p.currentMediaItem!!))
            assertEquals(3, Fm.removeStationSongs(p))
            // Nothing left to "play here" later: the 5.5 h file of 2026-12-07 can't come back as a song with a seek bar.
            assertEquals(0, p.mediaItemCount)
            assertNull(p.currentMediaItem)
        } finally {
            p.release()
        }
    }

    @Test
    fun leavingAStationIsHeardAsTheSongStopping() {
        // Stopped from elsewhere, or moved to another device: the player tells its listeners the
        // song went (the playback reporter sends Stopped for it), so the server doesn't go on
        // showing this phone as playing.
        val p = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        try {
            p.setMediaItems(listOf(aired("a"), aired("b")), 0, 30_000)
            p.prepare()
            val went = ArrayList<String?>()
            p.addListener(object : androidx.media3.common.Player.Listener {
                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                    went += mediaItem?.mediaId
                }
            })
            Fm.removeStationSongs(p)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertEquals(listOf<String?>(null), went)
        } finally {
            p.release()
        }
    }

    @Test
    fun whatElseIsQueuedStaysInOrder() {
        val p = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        try {
            // Songs added from another device while live (play next, play last) stay; the station's go.
            p.setMediaItems(listOf(aired("a"), song("x"), aired("b"), aired("c"), song("y"), aired("d")), 0, 0)
            assertEquals(4, Fm.removeStationSongs(p))
            assertEquals(listOf("x", "y"), ids(p))
            assertTrue((0 until p.mediaItemCount).none { Fm.fromStation(p.getMediaItemAt(it)) })
            // An ordinary queue is left alone.
            assertEquals(0, Fm.removeStationSongs(p))
            assertEquals(listOf("x", "y"), ids(p))
        } finally {
            p.release()
        }
    }

    @Test
    fun aStationIsKeptForARestartAsAStationNeverAsSongs() {
        val items = listOf(aired("a"), aired("b"))
        val tag = TunedStation("fm1", "Honey FM", "98.3")
        val live = Fm.savedQueue(items, 1, 3_600_000, tag, null, PlayerConnection::trackOf)
        assertEquals(SavedFm("fm1", "Honey FM", "98.3"), live.fm)
        assertEquals(listOf("a", "b"), live.tracks.map { it.id })
        // The station's clock decides where it plays: no place in the song is kept.
        assertEquals(0L, live.positionMs)

        // Left between stations: what is left of the last one is not kept at all.
        val left = Fm.savedQueue(items, 1, 3_600_000, null, null, PlayerConnection::trackOf)
        assertNull(left.fm)
        assertTrue(left.tracks.isEmpty())

        // Mixed with ordinary songs: only those, the current one kept where it was.
        val mixed = Fm.savedQueue(listOf(aired("a"), song("x"), song("y")), 2, 61_000, null, null, PlayerConnection::trackOf)
        assertEquals(listOf("x", "y"), mixed.tracks.map { it.id })
        assertEquals(1, mixed.index)
        assertEquals(61_000L, mixed.positionMs)
        // On a station's song, the place in it is not kept either.
        val onAired = Fm.savedQueue(listOf(aired("a"), song("x")), 0, 61_000, null, null, PlayerConnection::trackOf)
        assertEquals(0L, onAired.positionMs)
    }
}
