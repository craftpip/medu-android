package pe.boniface.medu.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pe.boniface.medu.BuildConfig
import pe.boniface.medu.data.Account
import pe.boniface.medu.data.ApiException
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.ServerKind

/** Sign-in and the `Authorization: MediaBrowser …` header Jellyfin expects. */
object JellyfinAuth {
    // HTTP headers must be ASCII, so the macron is dropped here (OkHttp rejects Ē).
    const val CLIENT = "MEDU Android"

    private fun q(v: String) = v.replace("\"", "'")

    fun header(deviceName: String, deviceId: String, token: String? = null): String = buildString {
        append("MediaBrowser Client=\"").append(CLIENT).append('"')
        append(", Device=\"").append(q(deviceName)).append('"')
        append(", DeviceId=\"").append(q(deviceId)).append('"')
        append(", Version=\"").append(BuildConfig.VERSION_NAME).append('"')
        if (!token.isNullOrEmpty()) append(", Token=\"").append(q(token)).append('"')
    }

    fun defaultDeviceName(): String =
        listOfNotNull(android.os.Build.MANUFACTURER, android.os.Build.MODEL).joinToString(" ").ifBlank { "Android" }

    /** Not a [pe.boniface.medu.data.Http] call: a 401 here means a wrong password, not an expired sign-in. */
    suspend fun signIn(
        serverInput: String, username: String, password: String, deviceId: String, deviceName: String,
        client: OkHttpClient = Net.client,
    ): Account {
        val base = Net.normalizeBase(serverInput) ?: throw ApiException("Enter your server's address")
        if (username.isBlank()) throw ApiException("Enter your username")
        val info = try {
            Net.json.parseToJsonElement(Net.call(Request.Builder().url(Net.url(base, "System/Info/Public")).build(), client)).jsonObject
        } catch (e: ApiException) {
            throw if (e.code == 0) e else ApiException("No Jellyfin server at that address")
        } catch (e: Exception) {
            throw ApiException("No Jellyfin server at that address")
        }
        val version = info["Version"]?.jsonPrimitive?.content.orEmpty()
        if (version.isBlank()) throw ApiException("No Jellyfin server at that address")
        val body = JsonObject(mapOf("Username" to JsonPrimitive(username.trim()), "Pw" to JsonPrimitive(password))).toString()
        val req = Request.Builder()
            .url(Net.url(base, "Users/AuthenticateByName"))
            .header("Authorization", header(deviceName, deviceId))
            .post(body.toRequestBody(Requests.JSON))
            .build()
        val res = try {
            Net.json.parseToJsonElement(Net.call(req, client)).jsonObject
        } catch (e: ApiException) {
            throw if (e.code == 401) ApiException("Wrong username or password", 401) else e
        }
        val user = res["User"]?.jsonObject ?: throw ApiException("The server sent an unexpected answer")
        return Account(
            kind = ServerKind.Jellyfin,
            server = base.toString().trimEnd('/'),
            serverName = info["ServerName"]?.jsonPrimitive?.content.orEmpty(),
            userId = user["Id"]?.jsonPrimitive?.content.orEmpty(),
            userName = user["Name"]?.jsonPrimitive?.content ?: username.trim(),
            token = res["AccessToken"]?.jsonPrimitive?.content ?: throw ApiException("The server did not return a sign-in token"),
            deviceId = deviceId,
        )
    }
}
