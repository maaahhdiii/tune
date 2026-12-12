package app.tune.music.ui.collection

import app.tune.music.data.api.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MixPreviewTest {
    @Test fun artistLineReadsLikeSpotify() {
        assertNull(mixArtistLine(emptyList()))
        assertEquals("Tool", mixArtistLine(listOf("Tool")))
        assertEquals("Tool and Deftones", mixArtistLine(listOf("Tool", "Deftones")))
        assertEquals("Tool, Deftones and Korn", mixArtistLine(listOf("Tool", "Deftones", "Korn")))
        assertEquals("Tool, Deftones, Korn and more", mixArtistLine(listOf("Tool", "Deftones", "Korn", "Nine Inch Nails")))
    }

    @Test fun previewPutsTheMostFrequentArtistFirstAndKeepsFourCovers() {
        val songs = listOf(
            Song(id = "1", artist = "Deftones", coverArt = "a"), Song(id = "2", artist = "Nine Inch Nails", coverArt = "b"),
            Song(id = "3", artist = "Nine Inch Nails", coverArt = "b"), Song(id = "4", artist = "Tool", coverArt = "c"),
            Song(id = "5", artist = "", coverArt = "d"), Song(id = "6", artist = "Tool", coverArt = "e"),
            Song(id = "7", artist = "Nine Inch Nails", coverArt = null),
        )
        val p = MixPreview.of("genre:Metal", songs)
        assertEquals(listOf("Nine Inch Nails", "Tool", "Deftones"), p.artists)
        assertEquals(listOf("a", "b", "c", "d"), p.covers)
    }

    @Test fun songCountIsSingularForOne() {
        assertEquals("1 song", songCount(1))
        assertEquals("10 songs", songCount(10))
    }
}
