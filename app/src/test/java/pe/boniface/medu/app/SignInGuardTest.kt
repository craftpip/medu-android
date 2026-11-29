package pe.boniface.medu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.data.Account
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SignInGuardTest {
    private val a = Session.of(Account(server = "https://h", userId = "u", userName = "me", token = "t1", deviceId = "d"), "Pixel")
    private var current: Session? = a
    private val guard = SignInGuard { current }

    @Test
    fun manyRejectionsAskOnce() {
        val raised = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(50) { i ->
            // Requests from screens that saw different libraries: still one sign-in.
            pool.execute { start.await(); if (guard.unauthorized(if (i % 2 == 0) a else a.withLibrary("x"))) raised.incrementAndGet() }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, raised.get())
        assertEquals(a, guard.expired.value)
    }

    @Test
    fun afterAnAnswerTheSameSignInIsNotAskedAgain() {
        assertTrue(guard.unauthorized(a))
        guard.dismiss()
        assertNull(guard.expired.value)
        assertFalse(guard.unauthorized(a))
        assertNull(guard.expired.value)
    }

    @Test
    fun aStaleSessionIsIgnored() {
        current = a.copy(token = "t2")
        assertFalse(guard.unauthorized(a))
        assertNull(guard.expired.value)
        current = null
        assertFalse(guard.unauthorized(a))
    }

    @Test
    fun aNewSignInIsAskedAboutAgain() {
        assertTrue(guard.unauthorized(a))
        guard.dismiss()
        val b = a.copy(token = "t2")
        current = b
        assertTrue(guard.unauthorized(b))
        assertEquals(b, guard.expired.value)
    }
}
