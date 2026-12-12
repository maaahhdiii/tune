package app.tune.music.data.library

import app.tune.music.data.api.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenSongsTest {
    private val songs = listOf("a", "b", "c", "d").map { Song(id = it, title = it) }

    @Test fun hiddenSongsAreSkippedAndTheTappedOneKeepsItsPlace() {
        val (out, i) = withoutHidden(songs, 2, setOf("b"))
        assertEquals(listOf("a", "c", "d"), out.map { it.id })
        assertEquals("c", out[i].id)
    }

    @Test fun aHiddenSongYouTapStillPlays() {
        val (out, i) = withoutHidden(songs, 1, setOf("b", "c"))
        assertEquals(listOf("a", "b", "d"), out.map { it.id })
        assertEquals(1, i)
    }

    @Test fun shuffleDropsThemAll() {
        val (out, i) = withoutHidden(songs, -1, setOf("a"))
        assertEquals(listOf("b", "c", "d"), out.map { it.id })
        assertEquals(0, i)
    }
}
