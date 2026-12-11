package pe.boniface.medu.ui

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pe.boniface.medu.data.Net
import pe.boniface.medu.data.PlaybackSource
import pe.boniface.medu.data.SavedQueue
import pe.boniface.medu.data.TunedStation
import pe.boniface.medu.player.FmUi

class PlayerSourceTest {
    @Test fun playlistSourceSurvivesTrackAndAlbumChanges() {
        val source = PlaybackSource("Playlist", "Evening", "p1")
        val state = Fixtures.local().copy(source = source)
        assertEquals(source, playerSource(state))
        assertEquals(source, playerSource(state.copy(track = Fixtures.long, index = 1, shuffle = true)))
    }

    @Test fun radioKeepsItsNameInsteadOfTheCurrentSongsAlbum() {
        val source = PlaybackSource("Mix", "Late night")
        assertEquals(source, playerSource(Fixtures.local().copy(source = source, radio = true)))
    }

    @Test fun fmOverridesAnyPreviousQueueSource() {
        val state = Fixtures.local().copy(source = PlaybackSource("Playlist", "Evening"))
        assertEquals(PlaybackSource("Radio", "92.3 Bravo"), playerSource(state, FmUi(liveId = "fm1", name = "92.3 Bravo")))
        assertEquals(PlaybackSource("Radio", "Bravo"), playerSource(state, FmUi(meter = true, station = "Bravo")))
    }

    @Test fun unknownRemoteAndLastStateNeverBorrowTheLocalSourceOrAlbum() {
        val localSource = PlaybackSource("Playlist", "Only on this phone")
        assertNull(playerSource(Fixtures.following().copy(source = localSource)))
        assertNull(playerSource(Fixtures.lastState().copy(source = localSource)))
        assertNull(playerSource(Fixtures.local()))
        val state = Fixtures.following()
        assertEquals(PlaybackSource("Radio", "Bravo", "fm1"), playerSource(state.copy(
            remote = state.remote!!.copy(fm = TunedStation("fm1", "Bravo")),
        )))
    }

    @Test fun queueSourceIsSavedAndOldQueuesRemainReadable() {
        val source = PlaybackSource("Playlist", "Evening", "p1")
        val queue = SavedQueue(tracks = listOf(Fixtures.song), source = source)
        assertEquals(queue, Net.json.decodeFromString<SavedQueue>(Net.json.encodeToString(queue)))
        assertNull(Net.json.decodeFromString<SavedQueue>("{}").source)
    }

    @Test fun queueRowsKeepTheirKeysWhenTheQueueMovesOn() {
        val a = Fixtures.song; val b = Fixtures.long; val c = Fixtures.song.copy(id = "c")
        val before = upcomingKeys(listOf(a, b, c, a))
        val after = upcomingKeys(listOf(b, c, a))
        assertEquals(before.drop(1).take(2), after.take(2))
        assertEquals(4, before.toSet().size)
    }
}
