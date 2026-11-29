package pe.boniface.medu.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Where this phone's own commands go (the 2026-11-20 play/stop loop): while the media session shows
 * the account's last state through the stand-in, a "play here" must reach the ExoPlayer, never the
 * stand-in, whose Play means "resume the last state" and would send it round again.
 */
class LocalCommandsTest {
    @Test
    fun theLastStateStandInNeverGetsThisPhonesOwnCommands() {
        assertEquals("exo", localCommandTarget(following = false, standIn = true, controller = "controller", exo = "exo"))
    }

    @Test
    fun otherwiseTheControllerAsBefore() {
        // This phone's player is the session's player.
        assertEquals("controller", localCommandTarget(following = false, standIn = false, controller = "controller", exo = "exo"))
        // Following another device: the stand-in is that device, and local commands keep going to the controller.
        assertEquals("controller", localCommandTarget(following = true, standIn = true, controller = "controller", exo = "exo"))
        // The service isn't up yet: only the controller.
        assertEquals("controller", localCommandTarget(following = false, standIn = true, controller = "controller", exo = null))
    }
}
