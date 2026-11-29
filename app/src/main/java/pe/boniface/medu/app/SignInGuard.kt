package pe.boniface.medu.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one place that hears the server reject this sign-in (HTTP 401). Every request made with
 * a [Session] reports here (see [pe.boniface.medu.data.Http]); the first rejection of the
 * current sign-in raises [expired] once, and the UI asks the user to sign in again. Later
 * rejections of the same sign-in, and rejections of a session that is no longer current
 * (signed out or into another account meanwhile), are ignored.
 */
class SignInGuard(private val current: () -> Session?) {
    private val _expired = MutableStateFlow<Session?>(null)
    /** The sign-in the server rejected, while the user hasn't answered; null otherwise. */
    val expired: StateFlow<Session?> = _expired

    /** Server|user|token of the last sign-in reported, so it is asked about only once. */
    private var reported: String? = null

    /** A request made with [session] got a 401. True when this raised [expired]. */
    @Synchronized
    fun unauthorized(session: Session): Boolean {
        val now = current() ?: return false
        if (!now.sameSignIn(session)) return false
        val id = "${session.accountKey}|${session.token}"
        if (id == reported) return false
        reported = id
        _expired.value = now
        return true
    }

    /** The user answered (signed in again or chose later): stop asking about this sign-in. */
    @Synchronized
    fun dismiss() {
        _expired.value = null
    }

    /** A new sign-in starts with a clean slate. */
    @Synchronized
    fun reset() {
        reported = null
        _expired.value = null
    }
}
