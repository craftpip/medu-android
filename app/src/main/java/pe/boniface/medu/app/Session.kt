package pe.boniface.medu.app

import pe.boniface.medu.api.JellyfinAuth
import pe.boniface.medu.data.Account
import pe.boniface.medu.data.ServerKind

/**
 * Who is signed in where, and what they browse: one immutable value. Changing the library,
 * the device name or learning that the server is a MĒDU Server makes a new [Session];
 * nothing mutates a shared backend.
 */
data class Session(
    val kind: ServerKind = ServerKind.Jellyfin,
    val server: String,
    val serverName: String = "",
    val userId: String,
    val userName: String,
    val token: String,
    val deviceId: String,
    /** The name other devices see; goes out in every request's Authorization header. */
    val deviceName: String,
    /** Music library to browse, or null for all of them. */
    val libraryId: String? = null,
    /** The server answered as a MĒDU Server: radio, For you, vibe search and its device endpoints. */
    val isMedu: Boolean = false,
) {
    val account: Account get() = Account(kind, server, serverName, userId, userName, token, deviceId)

    /** Server and user: activity and anything else that must never mix between accounts. */
    val accountKey: String get() = "${server.trimEnd('/')}|$userId"

    /** Server, user and library: what cached pages are valid for. */
    val key: String get() = "$accountKey|${libraryId.orEmpty()}"

    /** `Authorization: MediaBrowser …` for this session's requests. */
    val authHeader: String get() = JellyfinAuth.header(deviceName, deviceId, token)

    /** Same account and sign-in (the token), whatever the library or device name. */
    fun sameSignIn(other: Session?): Boolean =
        other != null && other.accountKey == accountKey && other.token == token

    fun withLibrary(id: String?): Session = copy(libraryId = id)
    fun withDeviceName(name: String): Session = copy(deviceName = name)
    fun withMedu(on: Boolean): Session = copy(isMedu = on)

    // The token stays out of logs.
    override fun toString(): String =
        "Session($kind, $server, user=$userName, device=$deviceName, library=$libraryId, medu=$isMedu)"

    companion object {
        fun of(account: Account, deviceName: String, libraryId: String? = null, isMedu: Boolean = false) = Session(
            kind = account.kind,
            server = account.server,
            serverName = account.serverName,
            userId = account.userId,
            userName = account.userName,
            token = account.token,
            deviceId = account.deviceId,
            deviceName = deviceName,
            libraryId = libraryId,
            isMedu = isMedu,
        )
    }
}
