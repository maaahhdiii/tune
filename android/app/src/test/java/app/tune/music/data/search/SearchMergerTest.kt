package app.tune.music.data.search

import app.tune.music.data.tune.LibrarySearch
import app.tune.music.data.tune.LocalSong
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyArtist
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMergerTest {
    private fun track(id: String, title: String, artist: String = "Gorillaz", playable: Boolean = false) =
        SpotifyTrack(spotifyId = id, title = title, artists = listOf(artist), playable = playable,
            status = if (playable) "matched" else "missing", local = if (playable) LocalSong("s$id", title) else null)

    @Test fun songsKeepSpotifysOrderAndPlayableOnesAreNotSeparated() {
        val r = SearchMerger.merge("gorillaz feel", LibrarySearch(catalog = true, tracks = listOf(
            track("1", "Feel Good Inc."), track("2", "DARE", playable = true), track("3", "Clint Eastwood"))))
        assertEquals(listOf("1", "2", "3"), r.tracks.map { it.spotifyId })
        assertEquals(listOf("s2"), r.playable.map { it.second.id })
    }

    @Test fun theSameSongOnAnotherReleaseIsShownOnce() {
        val r = SearchMerger.merge("feel good", LibrarySearch(catalog = true, tracks = listOf(
            track("1", "Feel Good Inc."),
            track("2", "Feel Good Inc. - 2011 Remaster"),
            track("3", "Feel Good Inc. (feat. De La Soul)", playable = true),
            track("4", "FEEL GOOD INC"),
            track("5", "Feel Good Inc.", artist = "A Cover Band"),
        )))
        // one Gorillaz song, in the first one's place, and it's the playable copy; the cover is another song
        assertEquals(listOf("3", "5"), r.tracks.map { it.spotifyId })
    }

    @Test fun morePagesNeverRepeatSongs() {
        val first = SearchMerger.merge("ado", LibrarySearch(catalog = true, next = 20,
            tracks = listOf(track("1", "Usseewa", "Ado"), track("2", "Show", "Ado"))))
        val more = SearchMerger.append(first, LibrarySearch(catalog = true, next = null,
            tracks = listOf(track("3", "Show", "Ado"), track("4", "Odo", "Ado"))))
        assertEquals(listOf("1", "2", "4"), more.tracks.map { it.spotifyId })
        assertNull(more.next)
    }

    @Test fun topResultIsTheArtistNamedLikeTheQueryElseSpotifysBestSong() {
        val artists = listOf(SpotifyArtist("a1", "Daft Punk"), SpotifyArtist("a2", "DAFT PUNK"), SpotifyArtist("a3", "Daft Punk Tribute"))
        val r = SearchMerger.merge("daft punk", LibrarySearch(catalog = true, artists = artists,
            tracks = listOf(track("1", "One More Time", "Daft Punk"))))
        assertEquals("a1", r.topArtist?.spotifyId)
        assertNull(r.topTrack)
        assertEquals(listOf("a1", "a3"), r.artists.map { it.spotifyId })

        val s = SearchMerger.merge("one more time", LibrarySearch(catalog = true, artists = artists, topTrackId = "2",
            tracks = listOf(track("1", "Around the World", "Daft Punk"), track("2", "One More Time", "Daft Punk"))))
        assertNull(s.topArtist)
        assertEquals("2", s.topTrack?.spotifyId)
    }

    @Test fun albumsAndEmptyResults() {
        val r = SearchMerger.merge("x", LibrarySearch(catalog = true, albums = listOf(SpotifyAlbum("b1", "Demon Days"), SpotifyAlbum("b1", "Demon Days"))))
        assertEquals(1, r.albums.size)
        assertFalse(r.isEmpty)
        assertTrue(SearchMerger.merge("x", LibrarySearch()).isEmpty)
    }

    @Test fun peoplesPlaylistsComeThroughOnce() {
        val pl = SpotifyPlaylist("p1", "ADO PLAYLIST", owner = "Deadlynx", total = 442, source = "catalog")
        val r = SearchMerger.merge("ado", LibrarySearch(catalog = true, playlists = listOf(pl, pl.copy(name = "again"))))
        assertEquals(listOf("p1"), r.playlists.map { it.spotifyId })
        assertFalse(r.isEmpty)          // a search that finds only playlists still shows them
    }
}
