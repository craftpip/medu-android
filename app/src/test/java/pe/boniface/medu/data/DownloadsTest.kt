package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Test
import pe.boniface.medu.ui.DownloadMarks

class DownloadsTest {
    @Test
    fun extensionsComeFromTheFileNameThenTheContentType() {
        assertEquals("flac", extensionFor("application/octet-stream", "attachment; filename=\"01 Song.FLAC\""))
        assertEquals("m4a", extensionFor("audio/mp4", null))
        assertEquals("mp3", extensionFor("audio/mpeg; charset=binary", "inline"))
        assertEquals("audio", extensionFor(null, null))
        assertEquals("audio", extensionFor("application/octet-stream", "attachment; filename=\"weird.name.toolong\""))
    }

    @Test
    fun downloadsSortByArtistAlbumDiscAndNumber() {
        val tracks = listOf(
            Track("4", "Z", artist = "beta", album = "A", disc = 1, number = 1),
            Track("3", "Y", artist = "Alpha", album = "B", disc = 2, number = 1),
            Track("2", "X", artist = "Alpha", album = "B", disc = 1, number = 2),
            Track("1", "W", artist = "alpha", album = "B", disc = 1, number = 1),
        )
        assertEquals(listOf("1", "2", "3", "4"), sortDownloads(tracks).map { it.id })
    }

    @Test
    fun albumStateIsDoneOnlyWhenEveryTrackIsDownloaded() {
        val marks = DownloadMarks(done = setOf("a", "b"), queued = setOf("c"))
        assertEquals(DownloadState.Done, marks.all(listOf("a", "b")))
        assertEquals(DownloadState.Queued, marks.all(listOf("a", "c")))
        assertEquals(DownloadState.None, marks.all(listOf("a", "d")))
        assertEquals(DownloadState.None, marks.all(emptyList()))
    }

    @Test
    fun sizesReadNaturally() {
        assertEquals("512 B", humanSize(512))
        assertEquals("2 KB", humanSize(2048))
        assertEquals("15 MB", humanSize(15L shl 20))
        assertEquals("1.5 GB", humanSize(3L shl 29))
    }
}
