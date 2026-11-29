package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.boniface.medu.player.Tile
import pe.boniface.medu.player.centerSquareRect
import pe.boniface.medu.player.mosaicTiles

class PlaylistMosaicTest {
    @Test
    fun fourOrMoreCoversMakeA2x2Grid() {
        val expected = listOf(Tile(0, 0, 250), Tile(250, 0, 250), Tile(0, 250, 250), Tile(250, 250, 250))
        assertEquals(expected, mosaicTiles(500, 4))
        assertEquals(expected, mosaicTiles(500, 9))
    }

    @Test
    fun oneToThreeCoversUseTheFirstWhole() {
        for (n in 1..3) assertEquals(listOf(Tile(0, 0, 500)), mosaicTiles(500, n))
        assertTrue(mosaicTiles(500, 0).isEmpty())
    }

    @Test
    fun wideCoverTilesShowTheirMiddle() {
        // Red | green | blue bands: only the green middle third ends up in the tile.
        assertEquals(Triple(100, 0, 100), centerSquareRect(300, 100))
    }

    @Test
    fun coverSelectionDeduplicatesKeepsOrderAndStopsAtFour() {
        val json = """{"Items":[
            {"Id":"t1","Type":"Audio","AlbumId":"a1","AlbumPrimaryImageTag":"x"},
            {"Id":"t2","Type":"Audio","AlbumId":"a1","AlbumPrimaryImageTag":"x"},
            {"Id":"t3","Type":"Audio","ImageTags":{"Primary":"own"},"AlbumId":"a2","AlbumPrimaryImageTag":"y"},
            {"Id":"t4","Type":"Audio"},
            {"Id":"t5","Type":"Audio","AlbumId":"a3","AlbumPrimaryImageTag":"z"},
            {"Id":"t6","Type":"Audio","AlbumId":"a4","AlbumPrimaryImageTag":"w"},
            {"Id":"t7","Type":"Audio","AlbumId":"a5","AlbumPrimaryImageTag":"v"}]}"""
        val items = Net.json.decodeFromString<JfItems>(json).items
        val urls = coverUrls(items) { id, tag -> tag?.let { "img/$id" } }
        assertEquals(listOf("img/a1", "img/t3", "img/a3", "img/a4"), urls)
    }

    @Test
    fun mosaicUriCarriesEtagAndFallback() {
        val u = mosaicUri("p1", "e 1", "https://h/Items/p1/Images/Primary?tag=t&x=1")
        assertTrue(u.startsWith("medu-mosaic://playlist/p1?etag=e+1&fallback="))
        assertTrue("fallback is encoded", !u.substringAfter("fallback=").contains("&"))
    }
}
