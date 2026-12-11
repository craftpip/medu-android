package pe.boniface.medu.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Android's media controls (the notification, lock screen, Bluetooth) are given. */
// Player.Commands keeps its flags in Android's SparseBooleanArray: Robolectric, not plain JVM stubs.
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SystemControlsTest {
    @Test fun systemControlsShowALineWithNoDotButKeepTheButtons() {
        val c = systemControlsCommands()
        assertFalse(c.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertFalse(c.contains(Player.COMMAND_SEEK_BACK))
        assertFalse(c.contains(Player.COMMAND_SEEK_FORWARD))
        for (k in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
            assertTrue("keeps $k", c.contains(k))
        // The app's own controller is given everything, seeking included.
        assertTrue(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }

    @Test fun aSongKeepsItsLengthWhileTheNextLoads() {
        // The player's own length wins once it knows it.
        assertEquals(213_950L, sessionDuration(null, 213_950L, 214_000L))
        // Skipped: the player doesn't know the new song's length yet; its known length stands in.
        assertEquals(185_000L, sessionDuration(null, C.TIME_UNSET, 185_000L))
        assertEquals(C.TIME_UNSET, sessionDuration(null, C.TIME_UNSET, 0L))
        assertEquals(1_000L, sessionPosition(null, 1_000L))
    }

    @Test fun aLiveStationShowsTheItemOnAirByTheClock() {
        val start = 1_000_000L
        val p = onAirProgress(start, 200.0, start + 50_000)!!
        assertEquals(200_000L, sessionDuration(p, 260_000L, 260_000L))
        assertEquals(50_000L, sessionPosition(p, 48_000L))
        // Heard a second behind the clock: the bar matches what is heard.
        assertEquals(49_000L, onAirProgress(start, 200.0, start + 50_000, lagS = 1.0)!!.positionMs)
        // Never before its start or past its end.
        assertEquals(0L, onAirProgress(start, 200.0, start - 3_000)!!.positionMs)
        assertEquals(200_000L, onAirProgress(start, 200.0, start + 999_000)!!.positionMs)
        assertNull(onAirProgress(start, 0.0, start))
    }

    @Test fun tuningInShowsNoBar() {
        val none = OnAirProgress(-1L, 0L)
        assertEquals(C.TIME_UNSET, sessionDuration(none, 200_000L, 200_000L))
        assertEquals(12_000L, sessionPosition(none, 12_000L))
    }
}
