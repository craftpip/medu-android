package pe.boniface.medu.data

import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as the desktop app's src/radios.rs. */
class RadiosTest {
    private fun pill(json: String) = Net.json.decodeFromString<TastePill>(json)

    @Test
    fun pillsBecomeRadios() {
        val v = stationFromPill(pill("""{"label":"electronic","kind":"vibe","query":"electronic music","steering":[{"term":"electronic","direction":"more","weight":3}]}"""))
        assertEquals("vibe:electronic music", v.key)
        assertEquals("Electronic", v.title)
        assertEquals(listOf("electronic"), v.tags)
        assertTrue(v.steering is JsonArray)
        val old = stationFromPill(pill("""{"label":"relaxed jazz","kind":"vibe","query":"relaxed jazz","terms":["jazz","relaxed"]}"""))
        assertEquals(listOf("jazz", "relaxed"), old.tags)
        val a = stationFromPill(pill("""{"label":"Doja Cat","kind":"artist","artist_id":"a4d"}"""))
        assertEquals("artist:a4d", a.key)
        assertEquals("a4d", a.query)
        assertEquals("artist", a.kind)
        assertEquals("Artist radio", a.subtitle)
    }

    @Test
    fun searchRadiosAreYoursAndStayYours() {
        val s = stationFromSearch("  Daft   Punk ")
        assertEquals("vibe:daft punk", s.key)
        assertEquals("Daft Punk", s.title)
        assertEquals("Daft Punk", s.query)
        assertTrue(s.mine)
        var list = rememberStation(emptyList(), s, 1)
        list = rememberStation(list, stationFromPill(pill("""{"label":"x","kind":"artist","artist_id":"x"}""")), 2)
        // Played again, from somewhere that doesn't know it's yours.
        list = rememberStation(list, s.copy(mine = false), 3)
        assertEquals(2, list.size)
        assertEquals("vibe:daft punk", list[0].key)
        assertTrue(list[0].mine)
        assertEquals(3L, list[0].lastPlayed)
        // Saved and read back.
        val back = Net.json.decodeFromString<List<SavedStation>>(Net.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(SavedStation.serializer()), list))
        assertEquals(list, back)
    }

    @Test
    fun keepsAHundred() {
        var list = emptyList<SavedStation>()
        for (i in 0 until 120) list = rememberStation(list, stationFromSearch("q$i"), i.toLong())
        assertEquals(RADIOS_KEPT, list.size)
        assertEquals("vibe:q119", list[0].key)
    }

    @Test
    fun searchesOfferAlternatives() {
        val artists = listOf(
            Media("1", MediaKind.Artist, "Daft Punk feat. Todd Edwards"), Media("2", MediaKind.Artist, "Daft Punk"),
            Media("3", MediaKind.Artist, "Daft Punk, Julian Casablancas"), Media("4", MediaKind.Artist, "Moby"),
        )
        val vocab = listOf("punk rock", "jazz", "Progressive rock")
        val taste = listOf(stationFromPill(pill("""{"label":"punk","kind":"vibe","query":"punk music"}""")))
        val alt = stationAlternatives("daft punk", artists, vocab, taste, 5)
        assertEquals(listOf("artist:2", "vibe:punk music", "vibe:punk rock"), alt.map { it.key })
        assertTrue(alt.none { it.key == "vibe:daft punk" })
        // Short words don't match everything; nothing matching, nothing offered.
        assertTrue(stationAlternatives("xq", artists, vocab, taste, 5).isEmpty())
        assertEquals(1, stationAlternatives("rock", emptyList(), vocab, emptyList(), 1).size)
    }

    @Test
    fun radiosMergeLikeTheServerAndRemovalsTravel() {
        val jazz = SavedStation(key = "vibe:jazz", title = "Jazz", mine = true, imageUrl = "https://x/Items/img/Images/Primary", lastPlayed = 100)
        // Another device played it later with fewer details, and has a radio we don't.
        var here = mergeStations(
            listOf(jazz),
            listOf(jazz.copy(title = "Jazz Radio", mine = false, imageUrl = null, lastPlayed = 200), SavedStation(key = "artist:a", lastPlayed = 150)),
        )
        assertEquals(listOf("vibe:jazz", "artist:a"), here.map { it.key })
        assertEquals("Jazz Radio", here[0].title)
        assertTrue(here[0].mine)
        assertEquals("https://x/Items/img/Images/Primary", here[0].imageUrl)
        assertEquals(200L, here[0].lastPlayed)
        // Removed here: hidden, and the marker wins over an older play from elsewhere.
        here = removeStation(here, here.first { it.key == "vibe:jazz" }, 300)
        here = mergeStations(here, listOf(jazz.copy(lastPlayed = 250)))
        assertTrue(!here.first { it.key == "vibe:jazz" }.visible)
        // Played again: back.
        here = rememberStation(here, jazz, 400)
        assertTrue(here[0].visible)
    }

    @Test
    fun radiosTravelAsTheServerWantsThem() {
        val s = SavedStation(key = "vibe:jazz", title = "Jazz", imageUrl = "https://x/Items/ab_C-1/Images/Primary?fillWidth=500", lastPlayed = 5, removed = 2)
        val w = s.toWire()
        assertEquals("ab_C-1", w.imageId)
        assertTrue(w.steering is JsonArray)
        val json = Net.json.encodeToString(RadiosBody.serializer(), RadiosBody(listOf(w)))
        assertTrue(json.contains("\"image_id\":\"ab_C-1\"") && json.contains("\"last_played\":5"))
        assertEquals(s.copy(imageUrl = "cover/ab_C-1"), w.toStation { "cover/$it" })
        assertEquals("", imageIdOf(null))
    }

    @Test
    fun coloursAreStable() {
        assertEquals(stationColors("vibe:jazz"), stationColors("vibe:jazz"))
        assertNotEquals(stationColors("vibe:jazz"), stationColors("vibe:rock"))
    }
}
