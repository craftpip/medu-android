package pe.boniface.medu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Account

class SessionTest {
    private val account = Account(server = "https://music.example/", userId = "u1", userName = "me", token = "secret-token", deviceId = "dev-1")
    private val session = Session.of(account, "Pixel 9")

    @Test
    fun changesMakeNewSessionsAndLeaveTheOldOneAlone() {
        val lib = session.withLibrary("lib-a")
        val named = lib.withDeviceName("Kitchen")
        val medu = named.withMedu(true)

        assertNull(session.libraryId)
        assertEquals("Pixel 9", session.deviceName)
        assertFalse(session.isMedu)
        assertEquals("lib-a", lib.libraryId)
        assertEquals("Pixel 9", lib.deviceName)
        assertEquals("Kitchen", named.deviceName)
        assertFalse(named.isMedu)
        assertTrue(medu.isMedu)
        assertEquals("lib-a", medu.libraryId)
    }

    @Test
    fun keysScopeCachesAndActivity() {
        assertEquals("https://music.example|u1", session.accountKey)
        assertEquals("https://music.example|u1|", session.key)
        assertEquals("https://music.example|u1|lib-a", session.withLibrary("lib-a").key)
        // Neither the device name nor learning it's a MĒDU Server makes cached pages stale.
        assertEquals(session.key, session.withDeviceName("Kitchen").withMedu(true).key)
        assertNotEquals(session.key, session.copy(userId = "u2").key)
    }

    @Test
    fun theAccountRoundTrips() {
        assertEquals(account, session.account)
        assertEquals(account, session.withLibrary("x").withMedu(true).account)
    }

    @Test
    fun sameSignInIgnoresLibraryAndNameButNotTheToken() {
        assertTrue(session.sameSignIn(session.withLibrary("x").withDeviceName("y")))
        assertFalse(session.sameSignIn(session.copy(token = "other")))
        assertFalse(session.sameSignIn(session.copy(server = "https://elsewhere")))
        assertFalse(session.sameSignIn(null))
    }

    @Test
    fun theHeaderCarriesTheDeviceNameAndToken() {
        val h = session.withDeviceName("Kitchen \"radio\"").authHeader
        assertTrue(h, h.startsWith("MediaBrowser Client=\"MEDU Android\""))
        assertTrue(h, "Device=\"Kitchen 'radio'\"" in h)
        assertTrue(h, "DeviceId=\"dev-1\"" in h)
        assertTrue(h, "Token=\"secret-token\"" in h)
    }

    @Test
    fun theTokenStaysOutOfLogs() {
        assertFalse(session.toString().contains("secret-token"))
    }
}
