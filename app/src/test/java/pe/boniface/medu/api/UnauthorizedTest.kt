package pe.boniface.medu.api

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.app.Session
import pe.boniface.medu.app.SignInGuard
import pe.boniface.medu.data.ApiException
import pe.boniface.medu.data.Http
import pe.boniface.medu.data.SessionBackend

/** A 401 from any of the three APIs ends up in one place, once. */
class UnauthorizedTest {
    private val server = MockWebServer().apply { start() }
    private val session: Session = sessionOn(server, medu = true)
    private val guard = SignInGuard { session }
    private val http = Http { guard.unauthorized(it) }
    private val backend = SessionBackend.of(session, http)

    @After fun stop() = server.shutdown()

    @Test
    fun everyScreenFailingRaisesOnePrompt() = runBlocking {
        server.answer(mapOf(
            "GET /Items" to { MockResponse().setResponseCode(401) },
            "GET /UserViews" to { MockResponse().setResponseCode(401) },
            "GET /backend/v1/recommendations/home" to { MockResponse().setResponseCode(401) },
            "GET /backend/v1/devices" to { MockResponse().setResponseCode(401) },
        ))
        var raised = 0
        val counting = SignInGuard { session }
        val b = SessionBackend.of(session, Http { if (counting.unauthorized(it)) raised++ })
        val failures = listOf(
            async { runCatching { b.albums() } },
            async { runCatching { b.libraries() } },
            async { runCatching { b.forYou(10) } },
            async { runCatching { b.deviceList() } },
            async { runCatching { b.history() } },
        ).awaitAll()
        // Callers still get their error, so a screen shows it as before.
        assertTrue(failures.all { (it.exceptionOrNull() as? ApiException)?.code == 401 })
        assertEquals(1, raised)
        assertEquals(session, counting.expired.value)
    }

    @Test
    fun otherErrorsDontAskToSignIn() = runBlocking {
        server.answer(mapOf(
            "GET /Items" to { MockResponse().setResponseCode(403) },
            "GET /UserViews" to { MockResponse().setResponseCode(500) },
        ))
        runCatching { backend.albums() }
        runCatching { backend.libraries() }
        assertNull(guard.expired.value)
    }

    @Test
    fun aWrongPasswordIsNotAnExpiredSignIn() = runBlocking {
        server.answer(mapOf(
            "GET /System/Info/Public" to { json("""{"Version":"10.10.0","ServerName":"Home"}""") },
            "POST /Users/AuthenticateByName" to { MockResponse().setResponseCode(401) },
        ))
        val e = runCatching { JellyfinAuth.signIn(server.url("/").toString(), "me", "nope", "dev", "Phone") }.exceptionOrNull()
        assertEquals("Wrong username or password", e?.message)
        assertNull(guard.expired.value)
    }
}
