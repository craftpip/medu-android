package pe.boniface.medu.ui

import pe.boniface.medu.app.Session
import pe.boniface.medu.data.ArtistPage
import pe.boniface.medu.data.Collection
import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.DevicePlayback
import pe.boniface.medu.data.Favorites
import pe.boniface.medu.data.HomeSections
import pe.boniface.medu.data.Library
import pe.boniface.medu.data.Media
import pe.boniface.medu.data.MediaKind
import pe.boniface.medu.data.MusicBackend
import pe.boniface.medu.data.Picks
import pe.boniface.medu.data.SearchResults
import pe.boniface.medu.data.Track

/**
 * A server for the screen goldens: every call answers at once from fixed data (no network).
 * Built as a proxy over [MusicBackend], so only the calls the screens make need an answer; any
 * other call fails the test loudly.
 */
class FakeServer(val medu: Boolean = true) {
    var session = Session(
        server = if (medu) "https://music.example.com" else "https://jellyfin.example.com", serverName = "Home server",
        userId = "u", userName = "boni", token = "t", deviceId = "phone", deviceName = "Emulator Phone", isMedu = medu,
    )
    var home = ScreenData.home
    var playlists = ScreenData.playlists
    var libraries = listOf(Library("m", "Music"), Library("a", "Audiobooks"))
    var forYou = ScreenData.tracks.take(6).map { it.copy(id = "fy" + it.id) }
    var devices: List<Device> = emptyList()
    /** What the MĒDU Server has synced from the user's other devices. */
    var playlistActivity: Map<String, pe.boniface.medu.data.PlaylistActivity> = emptyMap()
    var search: (String) -> SearchResults = { ScreenData.search }
    var vibe: (String) -> List<Track> = { ScreenData.vibe }
    var taste: List<pe.boniface.medu.data.TastePill> = emptyList()
    var vibeTerms: List<String> = emptyList()
    val albums = mutableMapOf<String, Collection>()
    val artists = mutableMapOf<String, ArtistPage>()

    val backend: MusicBackend = java.lang.reflect.Proxy.newProxyInstance(
        MusicBackend::class.java.classLoader, arrayOf(MusicBackend::class.java),
    ) { _, m, args ->
        // Suspend functions get a Continuation as their last argument; answering directly is fine.
        fun arg(i: Int) = args?.getOrNull(i)
        when (m.name) {
            "getSession" -> session
            "getAccount" -> session.account
            "home" -> home
            "playlists" -> playlists
            "albums" -> home.recentlyAdded
            "albumLastPlayed" -> emptyMap<String, Long>()
            "artists" -> home.newArtists
            "libraries" -> libraries
            "devices" -> devices
            "deviceList" -> DeviceList(devices)
            "forYou" -> Picks(forYou)
            "vibe", "vibeSteered" -> Picks(vibe(arg(0) as String), reason = "text_audio_similarity")
            "taste" -> taste
            "vibeTerms" -> vibeTerms
            // The server's merge, as far as screens care: everything sent comes back.
            "recordRadios" -> arg(0)
            "search" -> search(arg(0) as String)
            "album", "playlist" -> albums[arg(0)] ?: error("no album ${arg(0)}")
            "artist" -> artists[arg(0)] ?: error("no artist ${arg(0)}")
            "favorites" -> Favorites(emptyList(), emptyList(), emptyList(), emptyList())
            "history" -> emptyList<Track>()
            "playlistCoverUrls" -> emptyList<String>()
            "meduProbe" -> medu
            "liveAudio" -> false
            "playlistActivity", "recordPlaylistActivity" -> playlistActivity
            "toString" -> "FakeServer"
            "hashCode" -> System.identityHashCode(this)
            "equals" -> args?.get(0) === this
            else -> throw UnsupportedOperationException("FakeServer: ${m.name}")
        }
    } as MusicBackend
}

/** Library content for the screen goldens. */
object ScreenData {
    private val colors = listOf("E91E63", "3F51B5", "009688", "FF9800", "9C27B0", "4CAF50", "795548", "607D8B")
    private fun art(i: Int) = "art:" + colors[i % colors.size]

    val tracks = listOf(
        Track("t1", "Time To Reboot", "Lazer Boomerang", "ar1", "Time To Reboot", "al1", 214_000, art(0), number = 1),
        Track("t2", "Kesariya", "Arijit Singh", "ar2", "Brahmastra", "al2", 268_000, art(1), favorite = true, number = 2),
        Track("t3", "Tum Hi Ho (From \"Aashiqui 2\") — Extended Unplugged Version", "Arijit Singh, Mithoon", "ar2", "Aashiqui 2", "al3", 262_000, art(2), number = 3),
        Track("t4", "Night Drive", "Lazer Boomerang", "ar1", "Time To Reboot", "al1", 198_000, null, number = 4),
        Track("t5", "Slow Dancing in the Dark", "Joji", "ar3", "Ballads 1", "al4", 209_000, art(3), number = 5),
        Track("t6", "Glimpse of Us", "Joji", "ar3", "Smithereens", "al5", 233_000, art(4), number = 6),
        Track("t7", "Afterglow", "Lazer Boomerang feat. Joji", "ar1", "Time To Reboot", "al1", 241_000, art(5), number = 7),
    )

    fun album(i: Int, title: String, artist: String = "Lazer Boomerang", year: Int? = 2019, sub: String? = null) =
        Media("al$i", MediaKind.Album, title, sub ?: artist, art(i), year = year, artistId = "ar1")

    val albums = listOf(
        album(1, "Time To Reboot"), album(2, "Brahmastra", "Pritam"), album(3, "Aashiqui 2 (Original Motion Picture Soundtrack)", "Mithoon"),
        album(4, "Ballads 1", "Joji"), album(5, "Untitled", sub = ""), album(6, "Smithereens", "Joji"),
    )
    val artistCards = listOf("Lazer Boomerang", "Arijit Singh", "Joji", "Mithoon", "Pritam").mapIndexed { i, n ->
        Media("ar${i + 1}", MediaKind.Artist, n, imageUrl = if (i == 3) null else art(i + 2))
    }
    val playlists = listOf("Road Trip", "Focus", "Late Night", "Gym").mapIndexed { i, n ->
        Media("pl${i + 1}", MediaKind.Playlist, n, "${10 + i} tracks", art(i + 4), lastPlayedAt = 1_700_000_000_000L - i, createdAt = 1_700_000_000_000L - i)
    }

    val home = HomeSections(
        suggestions = tracks.take(6),
        newReleases = albums.reversed(),
        recentlyAdded = albums,
        tryThis = albums.shuffled(java.util.Random(3)),
        newArtists = artistCards,
    )

    val search = SearchResults(
        tracks = tracks.take(5), albums = albums.take(4), artists = artistCards.take(3), playlists = playlists.take(2),
    )
    val vibe = tracks.drop(3).map { it.copy(id = "v" + it.id) }

    val desktop = Device(
        id = "pc", sessionId = "s1", name = "Desktop", client = "MEDU", online = true, controllable = true, current = false,
        lastSeen = 0.0, playing = DevicePlayback(tracks[1], paused = false, positionMs = 71_000, queueLength = 12), resume = null, volume = 40, muted = false,
        active = true,
    )
    val phone = Device(
        id = "phone", sessionId = "s2", name = "Emulator Phone", client = "MEDU Android", online = true, controllable = true, current = true,
        lastSeen = 0.0, playing = null, resume = null, volume = null, muted = false,
    )
    val samsung = Device(
        id = "sm", sessionId = null, name = "samsung SM-S911B", client = "MEDU Android", online = false, controllable = true, current = false,
        lastSeen = 0.0, playing = null, resume = DevicePlayback(tracks[4], paused = true, positionMs = 83_000, queueLength = 30), volume = null, muted = false,
    )
    val webOld = Device(
        id = "web", sessionId = "s3", name = "Jellyfin Web on Firefox", client = "Jellyfin Web", online = true, controllable = false, current = false,
        lastSeen = 0.0, playing = null, resume = null, volume = null, muted = false,
    )
}
