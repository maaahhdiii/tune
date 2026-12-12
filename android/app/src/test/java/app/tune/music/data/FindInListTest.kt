package app.tune.music.data

import app.tune.music.data.api.Song
import app.tune.music.ui.collection.SongSort
import app.tune.music.ui.collection.filterSongs
import org.junit.Assert.assertEquals
import org.junit.Test

class FindInListTest {
    private val songs = listOf(
        Song(id = "a", title = "Stargazing", artist = "Myles Smith", album = "A Minute", duration = 230),
        Song(id = "b", title = "Beggin'", artist = "Måneskin", album = "Chosen", duration = 211),
        Song(id = "c", title = "Usseewa", artist = "Ado", album = "Kyougen", duration = 203),
    )

    @Test fun findKeepsEachSongsPlaceInTheList() {
        val hits = filterSongs(songs, "ado", SongSort.CUSTOM)
        assertEquals(listOf(2), hits.map { it.index })      // removing it removes position 2 of the playlist
    }

    @Test fun findLooksAtTitleArtistAndAlbum() {
        assertEquals(listOf("b"), filterSongs(songs, "chosen", SongSort.CUSTOM).map { it.value.id })
        assertEquals(listOf("a"), filterSongs(songs, "MYLES", SongSort.CUSTOM).map { it.value.id })
    }

    @Test fun sortOrders() {
        assertEquals(listOf("b", "a", "c"), filterSongs(songs, "", SongSort.TITLE).map { it.value.id })
        assertEquals(listOf("c", "b", "a"), filterSongs(songs, "", SongSort.DURATION).map { it.value.id })
        assertEquals(listOf("a", "b", "c"), filterSongs(songs, " ", SongSort.CUSTOM).map { it.value.id })
    }
}
