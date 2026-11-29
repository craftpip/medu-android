package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeduServerTest {
    private val track = { i: JfItem -> Track(id = i.id, title = i.name, artist = i.artists.joinToString(", ")) }

    @Test
    fun parsesSimilarResponse() {
        val json = """{"request_id":"r","source":"local_acoustic","reason":"similar_audio","count":2,"items":[
            {"Name":"Sweet Nothing","Id":"a1","Type":"Audio","Artists":["Calvin Harris"],"RunTimeTicks":2120000000},
            {"Name":"An album","Id":"x","Type":"MusicAlbum"}]}"""
        val p = parsePicks(json, track)
        assertEquals("local_acoustic", p.source)
        assertTrue(p.bySound)
        assertFalse(p.exhausted)
        assertEquals("non-audio items are dropped", 1, p.tracks.size)
        assertEquals(Triple("a1", "Sweet Nothing", "Calvin Harris"), p.tracks[0].let { Triple(it.id, it.title, it.artist) })
    }

    @Test
    fun parsesRadioBatchAndExhaustion() {
        val p = parsePicks("""{"session_id":"s","source":"jellyfin","reason":"genre_fallback","items":[],"count":0,"exhausted":true}""", track)
        assertTrue(p.exhausted)
        assertTrue(p.tracks.isEmpty())
        assertFalse(p.bySound)
    }
}
