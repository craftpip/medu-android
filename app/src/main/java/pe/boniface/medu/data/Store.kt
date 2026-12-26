package pe.boniface.medu.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.UUID

@Serializable
data class Settings(
    /** 0 = follow the system, 1 = light, 2 = dark */
    val theme: Int = 0,
    /** Index into ui.Accents; 10 = gray, the default. */
    val accent: Int = 10,
    /** Set once old saved settings have been moved to the gray default (see [gray]). */
    val grayDefault: Boolean = false,
    /** 0 = original, then 320 / 192 / 128 kbps */
    val quality: Int = 0,
    val libraryId: String? = null,
    /** [libraryId]'s name, so the picker can show it while the library list can't be loaded (offline). */
    val libraryName: String? = null,
    /** Turn loud tracks down using the server's loudness analysis. */
    val normalize: Boolean = true,
    /** Seconds the next track overlaps the end of the one before (0 = off, up to [CROSSFADE_MAX]). Not on FM, whose server decides. */
    val crossfade: Int = 0,
    /** Home sections in the chosen order, with whether each is shown. */
    val home: List<HomeSection> = defaultHome(),
    /** The radio stations tuned in to on this phone, the latest first. */
    val fmRecent: List<String> = emptyList(),
    /** Per playlist: true = newest entries first (reversed), false = the server's order. Unset = descending. */
    val playlistDescending: Map<String, Boolean> = emptyMap(),
    /** The Playlists page's order: "name" (A–Z), "played" (recently played) or "added" (recently added). */
    val playlistsSort: String = "name",
    /** Direction of [playlistsSort]: false = ↑ (A–Z, oldest first), true = ↓. */
    val playlistsDescending: Boolean = false,
    /** The Albums page's order and direction, as [playlistsSort]. */
    val albumsSort: String = "name",
    val albumsDescending: Boolean = false,
    /** The Tracks page's order ("added", "plays", "released" or "name") and direction, as [playlistsSort]. */
    val tracksSort: String = "name",
    val tracksDescending: Boolean = false,
    /** Only show and play downloaded music, as the desktop app's Force Offline. */
    val offline: Boolean = false,
    /** The name other devices see; null = manufacturer and model. */
    val deviceName: String? = null,
    /** MĒDU Party: let other devices see and control playback on this phone. */
    val allowRemote: Boolean = true,
    /** MĒDU Echo: 0 = play automatically, 1 = ask first, 2 = off. */
    val echoMode: Int = 0,
    /** MĒDU Echo jitter buffer: 0 = lowest delay, 1 = balanced, 2 = smooth. */
    val echoDelay: Int = 1,
    /** MĒDU Echo: false = lossless when possible, true = ask for Opus to save data. */
    val echoSaveData: Boolean = false,
    /** MĒDU Echo volume over the music, 0–1. */
    val echoVolume: Float = 1f,
    /** Now Playing's Orbits picture (double-tap the cover); the desktop's options and defaults. */
    val orbits: pe.boniface.medu.orbits.OrbitsPrefs = pe.boniface.medu.orbits.OrbitsPrefs(),
) {
    fun descending(playlistId: String): Boolean = playlistDescending[playlistId] ?: true

    val maxBitrate: Int? get() = when (quality) {
        1 -> 320_000
        2 -> 192_000
        3 -> 128_000
        else -> null
    }
}

/** The last queue, so playback can pick up where it left off, with the radio that was filling it. */
@Serializable
data class SavedQueue(
    val tracks: List<Track> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    val radio: SavedRadio? = null,
    /** The MĒDU FM station [tracks] are from: after a restart the player is still on it, and Play tunes in afresh. */
    val fm: SavedFm? = null,
    val source: PlaybackSource? = null,
)

/** A station, as a saved queue remembers it. */
@Serializable
data class SavedFm(val id: String, val name: String = "", val frequency: String = "")

/** A radio session keeping a saved queue going: top-ups resume when it plays again. */
@Serializable
data class SavedRadio(
    val session: String = "",
    val exhausted: Boolean = false,
    /** Tracks waiting to be queued before asking the server. */
    val backlog: List<Track> = emptyList(),
    /** Where it plays from ("" = All Libraries). */
    val libraryId: String = "",
)

/** Tracks kept per saved queue. */
const val QUEUE_KEPT = 600

/**
 * [q] with at most [max] tracks: a window around the current one (as much before as after,
 * when there is that much), the index moved with it.
 */
internal fun capQueue(q: SavedQueue, max: Int = QUEUE_KEPT): SavedQueue {
    if (q.tracks.size <= max) return q
    val start = (q.index - max / 2).coerceIn(0, q.tracks.size - max)
    return q.copy(tracks = q.tracks.subList(start, start + max).toList(), index = q.index - start)
}

/** Small persistent state kept in SharedPreferences. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("medu", Context.MODE_PRIVATE)

    /**
     * Writes kept state to disk off the main thread: encoding a whole map to JSON there stalled
     * frames. One thread, so writes land in the order they were made. The value in memory (and
     * every flow above) changes at once, before this; only the copy on disk follows.
     */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "medu-store").apply { isDaemon = true } }

    /** Waits until every write made so far is handed to SharedPreferences (the player service shutting down). */
    fun flush() {
        runCatching { writer.submit {}.get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    /** Encodes and stores [key] on the writer thread; [encode] must only read the snapshot it was given. */
    private fun persist(key: String, vararg drop: String, encode: () -> String) {
        writer.execute {
            val edit = prefs.edit().putString(key, encode())
            drop.forEach { edit.remove(it) }
            edit.apply()
        }
    }

    val deviceId: String = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("device_id", it).apply()
    }

    private val _settings = MutableStateFlow(
        (prefs.getString("settings", null)?.let { runCatching { Net.json.decodeFromString<Settings>(it) }.getOrNull() }?.let(::gray) ?: Settings(grayDefault = true))
            .let { it.copy(home = normalizeHome(it.home)) }
    )
    val settings: StateFlow<Settings> = _settings

    fun update(change: (Settings) -> Settings) {
        val s = change(_settings.value)
        _settings.value = s
        persist("settings") { Net.json.encodeToString(Settings.serializer(), s) }
    }

    var account: Account?
        get() = prefs.getString("account", null)?.let { runCatching { Net.json.decodeFromString<Account>(it) }.getOrNull() }
        set(v) {
            prefs.edit().apply {
                if (v == null) remove("account") else putString("account", Net.json.encodeToString(Account.serializer(), v))
            }.apply()
        }

    var lastServer: String
        get() = prefs.getString("last_server", "").orEmpty()
        set(v) = prefs.edit().putString("last_server", v).apply()

    private val queuesSerializer = MapSerializer(String.serializer(), SavedQueue.serializer())

    /**
     * The saved queue of each library ([libraryKey]; "" = All Libraries), so switching library
     * and back brings its queue back where it was. The single queue kept before belongs to the
     * library that was selected then.
     */
    private var queues: Map<String, SavedQueue> = prefs.getString("queues", null)
        ?.let { runCatching { Net.json.decodeFromString(queuesSerializer, it) }.getOrNull() }
        ?: prefs.getString("queue", null)?.let { runCatching { Net.json.decodeFromString<SavedQueue>(it) }.getOrNull() }
            ?.let { mapOf(libraryKey(_settings.value.libraryId) to it) }
        ?: emptyMap()

    /** The queue last saved under [library] (null = All Libraries). */
    @Synchronized
    fun queue(library: String?): SavedQueue = queues[libraryKey(library)] ?: SavedQueue()

    @Synchronized
    fun saveQueue(library: String?, q: SavedQueue) {
        val next = keepQueue(queues, library, q)
        queues = next
        persist("queues", "queue") { Net.json.encodeToString(queuesSerializer, next) }
    }

    /** Forget every library's queue (signing out). */
    @Synchronized
    fun clearQueues() {
        queues = emptyMap()
        // On the writer thread too, so it can't be overtaken by a save made just before.
        writer.execute { prefs.edit().remove("queues").remove("queue").apply() }
    }

    /** The selected library's queue. */
    var queue: SavedQueue
        get() = queue(_settings.value.libraryId)
        set(v) = saveQueue(_settings.value.libraryId, v)

    private val activitySerializer = MapSerializer(String.serializer(), MapSerializer(String.serializer(), PlaylistActivity.serializer()))
    private val _activity = MutableStateFlow(
        prefs.getString("playlist_activity", null)?.let { runCatching { Net.json.decodeFromString(activitySerializer, it) }.getOrNull() } ?: emptyMap()
    )

    /** Server/user scope -> playlist id -> activity on this phone. No sign-in data is kept here. */
    val playlistActivity: StateFlow<Map<String, Map<String, PlaylistActivity>>> = _activity

    @Synchronized
    fun updateActivity(scope: String, change: (Map<String, PlaylistActivity>) -> Map<String, PlaylistActivity>) {
        if (scope.isEmpty()) return
        val all = _activity.value
        val next = change(all[scope].orEmpty())
        if (next == all[scope]) return
        val saved = all + (scope to next)
        _activity.value = saved
        persist("playlist_activity") { Net.json.encodeToString(activitySerializer, saved) }
    }

    private val radiosSerializer = MapSerializer(String.serializer(), ListSerializer(SavedStation.serializer()))
    private val _radios = MutableStateFlow(
        prefs.getString("radios", null)?.let { runCatching { Net.json.decodeFromString(radiosSerializer, it) }.getOrNull() } ?: emptyMap()
    )

    /** Server/user scope -> radios played, newest first (My radios, Home's Recent radios). */
    val radios: StateFlow<Map<String, List<SavedStation>>> = _radios

    @Synchronized
    fun updateRadios(scope: String, change: (List<SavedStation>) -> List<SavedStation>) {
        if (scope.isEmpty()) return
        val all = _radios.value
        val saved = all + (scope to change(all[scope].orEmpty()))
        _radios.value = saved
        persist("radios") { Net.json.encodeToString(radiosSerializer, saved) }
    }

    private val placesSerializer = ListSerializer(Place.serializer())
    private var places: List<Place> = prefs.getString("places", null)
        ?.let { runCatching { Net.json.decodeFromString(placesSerializer, it) }.getOrNull() } ?: emptyList()

    /** Where long tracks were left ([notePlace]), most recent last. */
    @Synchronized
    fun places(): List<Place> = places

    @Synchronized
    fun updatePlaces(change: (List<Place>) -> List<Place>) {
        val next = change(places)
        if (next == places) return
        places = next
        persist("places") { Net.json.encodeToString(placesSerializer, next) }
    }

    private val searchesSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    /**
     * Recent search terms of each library ([libraryKey]; "" = All Libraries), newest first. The
     * list kept before per-library searches belongs to the library selected then.
     */
    private var searches: Map<String, List<String>> = prefs.getString("recent_searches_by_library", null)
        ?.let { runCatching { Net.json.decodeFromString(searchesSerializer, it) }.getOrNull() }
        ?: prefs.getString("recent_searches", null)
            ?.let { runCatching { Net.json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }
            ?.let { mapOf(libraryKey(_settings.value.libraryId) to it) }
        ?: emptyMap()

    @Synchronized
    fun recentSearches(library: String?): List<String> = searches[libraryKey(library)].orEmpty()

    @Synchronized
    fun saveRecentSearches(library: String?, terms: List<String>) {
        val saved = searches + (libraryKey(library) to terms.take(8))
        searches = saved
        persist("recent_searches_by_library", "recent_searches") { Net.json.encodeToString(searchesSerializer, saved) }
    }

    /** The selected library's recent search terms, newest first. */
    var recentSearches: List<String>
        get() = recentSearches(_settings.value.libraryId)
        set(v) = saveRecentSearches(_settings.value.libraryId, v)
}

/** [queues] with [q] as [library]'s saved queue; an empty queue is dropped. */
internal fun keepQueue(queues: Map<String, SavedQueue>, library: String?, q: SavedQueue): Map<String, SavedQueue> {
    val k = libraryKey(library)
    return if (q.tracks.isEmpty()) queues - k else queues + (k to capQueue(q))
}

/**
 * Settings saved before gray became the default hold the old default (0, yellow) whether or
 * not it was ever chosen, as every field is saved. Move those to gray once; [Settings.grayDefault]
 * marks it done so a later pick of yellow stays.
 */
internal fun gray(s: Settings): Settings =
    if (s.grayDefault) s else s.copy(accent = if (s.accent == 0) DEFAULT_ACCENT else s.accent, grayDefault = true)

private const val DEFAULT_ACCENT = 10
