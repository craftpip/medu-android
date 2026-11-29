package pe.boniface.medu.data

import pe.boniface.medu.api.ConnectApi
import pe.boniface.medu.api.JellyfinApi
import pe.boniface.medu.api.JellyfinClient
import pe.boniface.medu.api.JellyfinConnect
import pe.boniface.medu.api.Mappers
import pe.boniface.medu.api.MeduApi
import pe.boniface.medu.api.MeduClient
import pe.boniface.medu.api.MeduConnect
import pe.boniface.medu.api.Requests
import pe.boniface.medu.app.Session

/**
 * Everything the app needs from a music server, for one immutable [Session]. The screens and
 * the player still talk to this one facade; it only delegates to the three APIs
 * ([JellyfinApi], [MeduApi], [ConnectApi]), so they can be replaced one by one.
 */
interface MusicBackend : JellyfinApi, MeduApi, ConnectApi {
    val session: Session
    val account: Account get() = session.account

    /**
     * Which library each of [ids] is in (item id -> library id): from a MĒDU Server when there
     * is one, else (or when it can't say) from Jellyfin. Ids it can't place are left out.
     */
    suspend fun placeTracks(ids: List<String>): Map<String, String>
}

/**
 * [jellyfin], [medu] and [connect] for one [session]. With a library selected on a MĒDU
 * Server, playlists (the list, search and favorites) are only that library's, by the server's
 * playlist -> library map; plain Jellyfin, or a server that can't say, shows them all as before.
 */
class SessionBackend(
    override val session: Session,
    private val jellyfin: JellyfinApi,
    private val medu: MeduApi,
    connect: ConnectApi,
) : MusicBackend, JellyfinApi by jellyfin, MeduApi by medu, ConnectApi by connect {
    override fun toString(): String = "SessionBackend($session)"

    private suspend fun scoped(playlists: List<Media>): List<Media> {
        val lib = session.libraryId
        if (lib == null || !session.isMedu || playlists.isEmpty()) return playlists
        val places = runCatching { medu.playlistLibraries() }
            .onFailure { android.util.Log.w("MEDU", "MĒDU Server: playlist libraries failed", it) }
            .getOrNull() ?: return playlists
        return playlistsIn(playlists, places, lib)
    }

    override suspend fun playlists(): List<Media> = scoped(jellyfin.playlists())

    override suspend fun search(query: String): SearchResults =
        jellyfin.search(query).let { it.copy(playlists = scoped(it.playlists)) }

    override suspend fun favorites(): Favorites =
        jellyfin.favorites().let { it.copy(playlists = scoped(it.playlists)) }

    /** A playlist made here belongs to the selected library (or All Libraries): claimed on a MĒDU Server. */
    override suspend fun createPlaylist(name: String, trackIds: List<String>): String {
        val id = jellyfin.createPlaylist(name, trackIds)
        if (id.isNotEmpty() && session.isMedu) {
            runCatching { medu.claimPlaylist(id, madeIn(session.libraryId)) }
                .onFailure { android.util.Log.w("MEDU", "MĒDU Server: playlist library claim failed", it) }
        }
        return id
    }

    /** Jellyfin's Instant Mix, with a library selected only that library's songs (unplaced ones go). */
    override suspend fun instantMix(id: String): List<Track> {
        val mix = jellyfin.instantMix(id)
        val lib = session.libraryId ?: return mix
        if (mix.isEmpty()) return mix
        val places = placeTracks(mix.map { it.id })
        return mix.filter { t -> places[t.id]?.let { sameLibrary(it, lib) } == true }
    }

    override suspend fun placeTracks(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val fromMedu = if (session.isMedu) runCatching { medu.trackLibraries(ids) }
            .onFailure { android.util.Log.w("MEDU", "MĒDU Server: track libraries failed", it) }
            .getOrDefault(emptyMap()) else emptyMap()
        val left = ids.filter { it !in fromMedu }
        return if (left.isEmpty()) fromMedu else fromMedu + jellyfin.libraryOf(left)
    }

    companion object {
        /** The real APIs for [session]: cheap, stateless objects over the shared [http]. */
        fun of(session: Session, http: Http): SessionBackend {
            val req = Requests(http, session)
            val map = Mappers(req.base)
            val connect = if (session.isMedu) MeduConnect(req, map) else JellyfinConnect(req, map)
            return SessionBackend(session, JellyfinClient(req, map), MeduClient(req, map), connect)
        }
    }
}
