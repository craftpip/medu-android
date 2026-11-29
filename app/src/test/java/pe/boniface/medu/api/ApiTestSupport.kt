package pe.boniface.medu.api

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import pe.boniface.medu.app.Session
import pe.boniface.medu.data.Account
import pe.boniface.medu.data.Http

/** A session on [server] and the requests it makes, for API tests. */
internal fun sessionOn(server: MockWebServer, libraryId: String? = null, medu: Boolean = false) = Session.of(
    Account(server = server.url("/").toString().trimEnd('/'), userId = "u1", userName = "me", token = "tok", deviceId = "dev"),
    deviceName = "Test Phone", libraryId = libraryId, isMedu = medu,
)

internal fun requests(server: MockWebServer, libraryId: String? = null, medu: Boolean = false, http: Http = Http()) =
    Requests(http, sessionOn(server, libraryId, medu))

/** Answer by path (without the query); anything else is a 404. */
internal fun MockWebServer.answer(routes: Map<String, () -> MockResponse>) {
    dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            routes["${request.method} ${request.requestUrl!!.encodedPath}"]?.invoke() ?: MockResponse().setResponseCode(404)
    }
}

internal fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

/** All requests the server got so far. */
internal fun MockWebServer.drain(): List<RecordedRequest> = generateSequence { takeRequest(0, java.util.concurrent.TimeUnit.SECONDS) }.toList()

/**
 * A Jellyfin with two music libraries as the real one behaves: songs ta1/ta2 in "la", tb1 in
 * "lb". `Items?Ids=…` ignores ParentId (it answers every id asked for); an item's library is the
 * CollectionFolder among its Ancestors.
 */
internal fun jellyfinWithTwoLibraries(mix: List<String> = listOf("ta1", "tb1", "ta2")): Map<String, () -> MockResponse> {
    val libraryOf = mapOf("ta1" to "la", "ta2" to "la", "tb1" to "lb")
    fun song(id: String) = """{"Id":"$id","Name":"$id","Type":"Audio"}"""
    val routes = HashMap<String, () -> MockResponse>()
    for ((id, lib) in libraryOf) routes["GET /Items/$id/Ancestors"] = {
        json("""[{"Id":"al-$id","Type":"MusicAlbum"},{"Id":"ar","Type":"MusicArtist"},{"Id":"$lib","Type":"CollectionFolder"},{"Id":"root","Type":"UserRootFolder"}]""")
    }
    routes["GET /Items/s1/InstantMix"] = { json("""{"Items":[${mix.joinToString(",", transform = ::song)}]}""") }
    // ParentId is ignored when Ids are given: every song asked for comes back.
    routes["GET /Items"] = { json("""{"Items":[${libraryOf.keys.joinToString(",", transform = ::song)}],"TotalRecordCount":3}""") }
    return routes
}
