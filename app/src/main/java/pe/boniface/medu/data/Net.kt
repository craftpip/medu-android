package pe.boniface.medu.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import pe.boniface.medu.app.Session
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** A failure worth showing to the user as-is. */
class ApiException(message: String, val code: Int = 0) : Exception(message)

object Net {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        encodeDefaults = true
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // Slow or flaky networks: retry once on a dropped pooled connection.
        .retryOnConnectionFailure(true)
        .build()

    /** "music.example.com" → "https://music.example.com"; strips trailing slashes. Null if unusable. */
    fun normalizeBase(input: String, defaultScheme: String = "https"): HttpUrl? {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "$defaultScheme://$s"
        return s.toHttpUrlOrNull()
    }

    /** base + "a/b" keeping any path prefix the base has (e.g. https://host/jellyfin). */
    fun url(base: HttpUrl, path: String, query: Map<String, Any?> = emptyMap()): HttpUrl {
        val b = base.newBuilder()
        path.trim('/').split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
        return b.build()
    }

    suspend fun call(req: Request, client: OkHttpClient = this.client): String = withContext(Dispatchers.IO) {
        try {
            client.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiException(errorText(r.code, body), r.code)
                body
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(friendly(e))
        }
    }

    /** Prefer a server-provided {"error": "..."} message; otherwise describe the status code. */
    fun errorText(code: Int, body: String): String {
        val msg = runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
        if (!msg.isNullOrBlank()) return msg
        return when (code) {
            401 -> "Not signed in (401)"
            403 -> "Not allowed (403)"
            404 -> "Not found (404)"
            in 500..599 -> "Server error ($code)"
            else -> "Request failed ($code)"
        }
    }

    fun friendly(e: IOException): String = when (e) {
        is UnknownHostException -> "Can't find the server — check the address and your network"
        is ConnectException -> "The server isn't answering at that address"
        is SocketTimeoutException -> "The server took too long to answer"
        is SSLException -> "Secure connection failed (${e.message})"
        else -> e.message ?: "Network error"
    }
}

/**
 * Requests on behalf of a signed-in [Session]. A 401 for one of them goes to [onUnauthorized]
 * (the app's [pe.boniface.medu.app.SignInGuard]) before the error reaches the caller, so no
 * caller has to handle an expired sign-in itself.
 */
class Http(
    val client: OkHttpClient = Net.client,
    private val onUnauthorized: (Session) -> Unit = {},
) {
    suspend fun call(req: Request, session: Session?): String = try {
        Net.call(req, client)
    } catch (e: ApiException) {
        if (e.code == 401 && session != null) onUnauthorized(session)
        throw e
    }
}
