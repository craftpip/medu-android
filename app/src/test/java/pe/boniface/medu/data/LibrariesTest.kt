package pe.boniface.medu.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-library scoping: what shows where, and that switching never loses anything. */
class LibrariesTest {
    private val a = "6D7F5A0B-1C2D-4E3F-8A9B-0C1D2E3F4A5B"
    private val aSaid = "6d7f5a0b1c2d4e3f8a9b0c1d2e3f4a5b" // the same library, as the server may write it
    private val b = "11111111-2222-3333-4444-555555555555"

    @Test
    fun idsCompareLowerCasedWithoutDashes() {
        assertTrue(sameLibrary(a, aSaid))
        assertFalse(sameLibrary(a, b))
        assertTrue(sameLibrary(null, ""))
        assertEquals("", madeIn(null))
        assertEquals(a, madeIn(a))
    }

    @Test
    fun aSelectionTheServerNoLongerListsFallsBackToAll() {
        val libs = listOf(Library(a, "Music"), Library(b, "Kids"))
        assertEquals(aSaid, validSelection(aSaid, libs))
        assertNull(validSelection("gone", libs))
        assertNull(validSelection(null, libs))
        assertNull(validSelection(a, emptyList()))
    }

    // ------------------------------------------------------------------ radios

    @Test
    fun radiosShowOnlyInTheLibraryTheyWereMadeIn() {
        val inA = SavedStation(key = "vibe:jazz", libraryId = a, lastPlayed = 3)
        val inB = SavedStation(key = "vibe:jazz", libraryId = b, lastPlayed = 2)
        val inAll = SavedStation(key = "vibe:rock", libraryId = "", lastPlayed = 1)
        val unsaid = SavedStation(key = "vibe:old", lastPlayed = 0)
        val list = listOf(inA, inB, inAll, unsaid)
        assertEquals(listOf(inA), stationsIn(list, aSaid))
        assertEquals(listOf(inB), stationsIn(list, b))
        // All Libraries: every one, from every library, made there or not placed yet.
        assertEquals(list, stationsIn(list, null))
    }

    @Test
    fun aNewRadioBelongsToTheSelectedLibraryAndTheSameSoundElsewhereIsAnother() {
        val jazz = stationFromSearch("jazz")
        var list = rememberStation(emptyList(), jazz, 1, selection = a)
        assertEquals(a, list.single().libraryId)
        list = rememberStation(list, jazz, 2, selection = b)
        assertEquals(2, list.size)
        list = rememberStation(list, jazz, 3, selection = null)
        assertEquals(listOf("", b, a), list.map { it.libraryId })
        // Played again in A: still one radio there, moved to the front.
        list = rememberStation(list, jazz, 4, selection = aSaid)
        assertEquals(3, list.size)
        assertTrue(sameLibrary(a, list[0].libraryId))
        assertEquals(4L, list[0].lastPlayed)
        // A saved radio keeps its own library whatever is selected.
        list = rememberStation(list, list.first { it.libraryId == b }, 5, selection = a)
        assertEquals(b, list[0].libraryId)
        assertEquals(3, list.size)
    }

    @Test
    fun removingARadioRemovesItInItsLibraryOnly() {
        val inA = SavedStation(key = "vibe:jazz", libraryId = a, lastPlayed = 1)
        val inB = inA.copy(libraryId = b)
        val list = removeStation(listOf(inA, inB), inA, 10)
        assertFalse(list[0].visible)
        assertTrue(list[1].visible)
    }

    @Test
    fun radiosMergePerLibraryAndKey() {
        val local = listOf(SavedStation(key = "vibe:jazz", title = "A jazz", libraryId = a, lastPlayed = 10))
        val remote = listOf(
            SavedStation(key = "vibe:jazz", title = "A jazz, later", libraryId = aSaid, lastPlayed = 20),
            SavedStation(key = "vibe:jazz", title = "B jazz", libraryId = b, lastPlayed = 15),
        )
        val merged = mergeStations(local, remote)
        assertEquals(listOf("A jazz, later", "B jazz"), merged.map { it.title })
        assertEquals(20L, merged[0].lastPlayed)
    }

    @Test
    fun anOldRadioTakesTheLibraryTheServerPlacedItIn() {
        // Saved before radios had a library: stored without one, and sent without one.
        val old = Net.json.decodeFromString(
            ListSerializer(SavedStation.serializer()), """[{"key":"vibe:jazz","title":"Jazz","lastPlayed":10,"mine":true}]""",
        )
        assertNull(old.single().libraryId)
        assertFalse(Net.json.encodeToString(RadiosBody.serializer(), RadiosBody(old.map { it.toWire() })).contains("library_id"))
        // Under a library it doesn't show until placed; under All Libraries it does.
        assertTrue(stationsIn(old, a).isEmpty())
        assertEquals(old, stationsIn(old, null))
        val merged = mergeStations(old, listOf(SavedStation(key = "vibe:jazz", title = "Jazz", libraryId = a, lastPlayed = 10)))
        assertEquals(1, merged.size)
        assertEquals(a, merged.single().libraryId)
        assertTrue(merged.single().mine)
        assertEquals(merged, stationsIn(merged, a))
        // One the server hasn't placed yet keeps the library said here.
        val placed = mergeStations(merged, listOf(SavedStation(key = "vibe:jazz", lastPlayed = 30)))
        assertEquals(a, placed.single().libraryId)
        assertEquals(30L, placed.single().lastPlayed)
    }

    @Test
    fun anOldRadioPlayedUnderAllStaysOneRadio() {
        val old = listOf(SavedStation(key = "vibe:jazz", lastPlayed = 10))
        val played = rememberStation(old, stationFromSearch("jazz"), 20, selection = null)
        assertEquals(1, played.size)
        assertNull(played.single().libraryId)
    }

    @Test
    fun radiosCarryTheirLibraryOnTheWire() {
        val s = SavedStation(key = "vibe:jazz", libraryId = a, lastPlayed = 1)
        val json = Net.json.encodeToString(RadiosBody.serializer(), RadiosBody(listOf(s.toWire(), s.copy(libraryId = "").toWire())))
        assertTrue(json, json.contains("\"library_id\":\"$a\"") && json.contains("\"library_id\":\"\""))
        val back = Net.json.decodeFromString<RadiosBody>("""{"radios":[{"key":"vibe:jazz","library_id":"$b"},{"key":"vibe:x","library_id":null}]}""")
        assertEquals(listOf(b, null), back.radios.map { it.toStation { it }.libraryId })
    }

    // ------------------------------------------------------------------ playlists

    @Test
    fun playlistsShowInTheirLibraryOrWhenNotPlacedYet() {
        fun p(id: String) = Media(id, MediaKind.Playlist, id)
        val lists = listOf(p("pa"), p("pb"), p("pall"), p("new"), p("PNULL"))
        val places = mapOf("pa" to aSaid, "pb" to b, "pall" to "", "pnull" to null)
        assertEquals(listOf("pa", "new", "PNULL"), playlistsIn(lists, places, a).map { it.id })
        assertEquals(listOf("pb", "new", "PNULL"), playlistsIn(lists, places, b).map { it.id })
        assertEquals(lists, playlistsIn(lists, places, null))
    }

    // ------------------------------------------------------------------ queues and downloads

    @Test
    fun eachLibraryKeepsItsOwnQueue() {
        val qa = SavedQueue(listOf(Track("t1", "One")), index = 0, positionMs = 42_000)
        val qb = SavedQueue(listOf(Track("t2", "Two"), Track("t3", "Three")), index = 1, positionMs = 7_000)
        var queues = keepQueue(emptyMap(), a, qa)
        queues = keepQueue(queues, b, qb)
        queues = keepQueue(queues, null, SavedQueue(listOf(Track("t4", "Four"))))
        assertEquals(qa, queues[libraryKey(aSaid)])
        assertEquals(qb, queues[libraryKey(b)])
        assertEquals("t4", queues[""]!!.tracks.single().id)
        // An emptied queue goes; the others stay.
        queues = keepQueue(queues, b, SavedQueue())
        assertEquals(setOf(libraryKey(a), ""), queues.keys)
        // Survives being saved.
        val ser = kotlinx.serialization.builtins.MapSerializer(String.serializer(), SavedQueue.serializer())
        assertEquals(queues, Net.json.decodeFromString(ser, Net.json.encodeToString(ser, queues)))
    }

    @Test
    fun aHundredRadiosAreKeptPerLibrary() {
        var list = emptyList<SavedStation>()
        for (i in 0 until 120) list = rememberStation(list, stationFromSearch("a$i"), i.toLong(), selection = a)
        for (i in 0 until 30) list = rememberStation(list, stationFromSearch("b$i"), 200L + i, selection = b)
        assertEquals(RADIOS_KEPT, stationsIn(list, a).size)
        assertEquals("vibe:a119", stationsIn(list, a).first().key)
        assertEquals(30, stationsIn(list, b).size)
        // Merging keeps the same cap per library.
        val merged = mergeStations(list, (0 until 120).map { SavedStation(key = "vibe:c$it", libraryId = "", lastPlayed = 1000L + it) })
        assertEquals(listOf(RADIOS_KEPT, 30, RADIOS_KEPT), listOf(a, b, "").map { l -> merged.count { sameLibrary(it.libraryId, l) } })
    }

    @Test
    fun aSavedQueueKeepsItsRadioAndAtMost600Tracks() {
        val tracks = (0 until 1000).map { Track("t$it", "T$it") }
        val radio = SavedRadio("sess", exhausted = true, backlog = listOf(Track("x", "X")), libraryId = b)
        val kept = keepQueue(emptyMap(), a, SavedQueue(tracks, index = 900, positionMs = 5, radio = radio))[libraryKey(a)]!!
        assertEquals(QUEUE_KEPT, kept.tracks.size)
        assertEquals("t900", kept.tracks[kept.index].id)
        assertEquals("t999", kept.tracks.last().id)
        assertEquals(radio, kept.radio)
        val early = capQueue(SavedQueue(tracks, index = 10))
        assertEquals("t0", early.tracks.first().id)
        assertEquals(10, early.index)
        // Queues saved before radios were kept with them still load.
        assertNull(Net.json.decodeFromString<SavedQueue>("""{"tracks":[{"id":"t","title":"T"}],"index":0,"positionMs":3}""").radio)
    }

    @Test
    fun downloadsSavedWithALibraryStillLoad() {
        // Downloads aren't scoped by library; an index written while they were still loads.
        val e = Net.json.decodeFromString<DownloadEntry>("""{"track":{"id":"9","title":"Nine"},"file":"9.mp3","bytes":3,"libraryId":"$a"}""")
        assertEquals("9", e.track.id)
    }

    @Test
    fun theSavedLibraryShowsByNameWhileTheListCantLoad() {
        assertEquals(listOf(null to "All Libraries", a to "Music"), libraryChoices(null, a, "Music"))
        val libs = listOf(Library(a, "Music"), Library(b, "Kids"))
        assertEquals(listOf(null to "All Libraries", a to "Music", b to "Kids"), libraryChoices(libs, aSaid, "Old name"))
        assertEquals(listOf(null to "All Libraries"), libraryChoices(null, null, null))
    }
}
