package pe.boniface.medu.api

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pe.boniface.medu.app.Session
import pe.boniface.medu.data.Http
import pe.boniface.medu.data.Net

/**
 * Authorised requests for one [Session]. Every API class goes through here, so the
 * Authorization header is built once and every 401 reaches [Http]'s hook.
 */
class Requests(val http: Http, val session: Session) {
    val base: HttpUrl = requireNotNull(Net.normalizeBase(session.server)) { "Unusable server address" }
    val auth: String = session.authHeader
    val host: String = base.host

    fun url(path: String, query: Map<String, Any?> = emptyMap()): HttpUrl = Net.url(base, path, query)

    suspend fun get(path: String, query: Map<String, Any?> = emptyMap()): String =
        http.call(Request.Builder().url(url(path, query)).header("Authorization", auth).build(), session)

    suspend fun send(method: String, path: String, query: Map<String, Any?> = emptyMap(), body: JsonElement? = null): String {
        val rb = body?.toString()?.toRequestBody(JSON) ?: ByteArray(0).toRequestBody(null)
        return http.call(Request.Builder().url(url(path, query)).header("Authorization", auth).method(method, rb).build(), session)
    }

    /** A MĒDU Server address under `/backend/v1`. */
    fun backendUrl(path: String, query: Map<String, Any?> = emptyMap()): HttpUrl = url("backend/v1/$path", query)

    suspend fun backend(method: String, path: String, query: Map<String, Any?> = emptyMap(), body: JsonElement? = null): String {
        val rb = body?.toString()?.toRequestBody(JSON) ?: if (method == "GET") null else ByteArray(0).toRequestBody(null)
        return http.call(Request.Builder().url(backendUrl(path, query)).header("Authorization", auth).method(method, rb).build(), session)
    }

    companion object {
        val JSON = "application/json".toMediaType()
    }
}

/** http(s)://… → ws(s)://… */
internal fun webSocket(url: HttpUrl): String = url.toString().replaceFirst(Regex("^http"), "ws")
