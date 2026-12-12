package app.tune.music.ui.spotify

import app.tune.music.data.tune.HomeFeed
import app.tune.music.data.tune.LikedPage
import app.tune.music.data.tune.LocalSong
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.ui.library.spotifyPlaylistLine
import app.tune.music.ui.profile.intervalLabel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Spotify-first screens: what is shown as playable, and the lines under albums and playlists. */
class TuneProductTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    private fun track(state: String?, local: LocalSong? = null, playable: Boolean = local != null, progress: Double? = null,
                      songJobId: Int? = null) =
        SpotifyTrack("id", "Song", album = "Album", state = state, local = local, playable = playable, progress = progress,
            songJobId = songJobId)

    @Test fun onlySongsOnTheServerArePlayable() {
        assertTrue(track("in_library", LocalSong("s1")).canPlay)
        // The server says in_library but sent no song: shown as not playable, never as playable.
        val ghost = track("in_library", null, playable = true)
        assertFalse(ghost.canPlay)
        assertEquals("Not on the server", availability(ghost).label)
        for (s in listOf("needs_review", "missing", "queued", "searching", "downloading",
                         "scanning", "imported", "unavailable", "failed", "not_checked")) {
            assertFalse(s, track(s).canPlay)
            assertTrue(s, availability(track(s)).label.isNotEmpty())   // every non-playable state says why
        }
    }

    @Test fun stateLabels() {
        assertEquals("", availability(track("in_library", LocalSong("s1"))).label)
        assertEquals("Queued", availability(track("queued")).label)
        assertEquals("Downloading 42%", availability(track("downloading", progress = 0.42)).label)
        assertEquals("Not found", availability(track("unavailable")).label)
        assertEquals("Failed", availability(track("failed")).label)
        assertEquals("Review", availability(track("needs_review")).label)
        assertTrue(canDownload(track("not_checked")))
        assertTrue(canDownload(track("missing")))
        assertFalse(canDownload(track("queued")))
        assertFalse(canDownload(track("needs_review")))           // the user decides about the possible match first
        assertTrue(canRetry(track("failed", songJobId = 3)))
        assertFalse(canRetry(track("failed")))                    // no job to retry: Download starts one
        assertFalse(canRetry(track("downloading", songJobId = 3)))
    }

    @Test fun albumAndPlaylistLines() {
        assertEquals("Adele · Not on your server", albumCardLine(SpotifyAlbum("a", "21", listOf("Adele"), totalTracks = 11)))
        assertEquals("X · 8/12 playable", albumCardLine(SpotifyAlbum("a", "n", listOf("X"), totalTracks = 12, playableTracks = 8)))
        assertEquals("X · On your server", albumCardLine(SpotifyAlbum("a", "n", listOf("X"), totalTracks = 6, playableTracks = 6)))
        assertEquals("X · 2020", albumCardLine(SpotifyAlbum("a", "n", listOf("X"), year = "2020")))

        assertEquals("Playlist • alice • 8 of 12 on your server",
            spotifyPlaylistLine(SpotifyPlaylist("p", "Road", owner = "alice", total = 12, playable = 8, matched = 9)))
        assertEquals("Playlist • All 6 on your server", spotifyPlaylistLine(SpotifyPlaylist("p", "Road", total = 6, playable = 6)))
        assertEquals("Playlist • Imported from a file", spotifyPlaylistLine(SpotifyPlaylist("p", "x", owner = "o", source = "file", total = 3)))
        assertEquals("Album · 2012 · Broke For Free", pageSubtitle(PageKind.ALBUM, listOf("2012", null, "Broke For Free", "")))
    }

    @Test fun intervals() {
        assertEquals("Hour", intervalLabel(1.0))
        assertEquals("6 hours", intervalLabel(6.0))
        assertEquals("Day", intervalLabel(24.0))
        assertEquals("2 days", intervalLabel(48.0))
    }

    @Test fun decodesHomeAndLiked() {
        val home = json.decodeFromString(HomeFeed.serializer(), """
          {"recentlyPlayed":[{"spotifyId":"t","title":"Bonjour","artists":["Echo Lali"],"state":"in_library","playable":true,
             "local":{"id":"s1"},"albumKey":"echo lali|la valise"}],
           "playlists":[{"spotifyId":"p","name":"Road","total":12,"playable":8,"source":"library"}],
           "albums":[{"spotifyId":"a","name":"Grass Hop","artists":["Broke For Free"],"knownTracks":6,"playableTracks":6}],
           "artists":[],"liked":{"total":527,"playable":0},
           "acquisitions":[{"id":2,"artist":"X","album":"Y","status":"downloading","progress":0.3}],"newField":true}""")
        assertTrue(home.recentlyPlayed.single().canPlay)
        assertEquals(8, home.playlists.single().playable)
        assertEquals(527, home.liked.total); assertEquals(0, home.liked.playable)
        assertEquals("Broke For Free · On your server", albumCardLine(home.albums.single()))
        assertEquals(0.3, home.acquisitions.single().progress!!, 0.0)

        val liked = json.decodeFromString(LikedPage.serializer(), """{"total":2,"playable":1,"items":[
            {"spotifyId":"a","title":"A","state":"in_library","playable":true,"local":{"id":"s"}},
            {"spotifyId":"b","title":"B","state":"unavailable","playable":false,"detail":"No authorized source"}]}""")
        assertEquals(listOf(true, false), liked.items.map { it.canPlay })
        assertEquals("No authorized source", availabilityExplanation(liked.items[1]))
    }

    @Test fun downloadStates() {
        assertEquals("Not downloaded", availability(track("missing")).label)
        assertEquals("Scanning", availability(track("scanning")).label)
        assertEquals("Not downloaded", availability(SpotifyTrack("id", "Song")).label)     // older server, no state
        assertTrue(CHANGING_STATES.contains("scanning") && !CHANGING_STATES.contains("imported"))
    }
}
