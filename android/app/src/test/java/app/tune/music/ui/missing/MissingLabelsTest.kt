package app.tune.music.ui.missing

import app.tune.music.data.tune.FileImportResult
import app.tune.music.data.tune.MissingAlbum
import app.tune.music.data.tune.MissingSummary
import app.tune.music.data.tune.MissingTrackPage
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.SyncStatus
import app.tune.music.ui.imports.importActionLabel
import app.tune.music.ui.imports.looksLikePlaylistLink
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingLabelsTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    @Test fun onlyInLibraryReadsAsPlayable() {
        assertEquals("In your library", missingStateLabel("in_library").first)
        for (s in listOf("needs_review", "queued", "searching", "downloading", "scanning",
                         "imported", "unavailable", "failed", "missing", "not_checked")) {
            assertFalse(s, missingStateLabel(s).first.contains("library", ignoreCase = true))
        }
        assertEquals("Not found", missingStateLabel("unavailable").first)
        assertEquals("Not downloaded", missingStateLabel("missing").first)
    }

    @Test fun confidenceIsShownWithHowItWasMatched() {
        assertEquals("99% · exact title, artist and album", confidenceLabel(0.99, "exact"))
        assertEquals("100% · same ISRC", confidenceLabel(1.0, "isrc"))
        assertEquals("81%", confidenceLabel(0.815, null))
        assertNull(confidenceLabel(0.0, "fuzzy"))
        assertNull(confidenceLabel(null, null))
    }

    private fun album(missing: Int = 3, states: Map<String, Int> = emptyMap(), name: String? = "Grass Hop") =
        MissingAlbum("k", "Broke For Free", name, tracks = 6, missing = missing, states = states)

    @Test fun albumDownloadCountsOnlySongsThatCanBeDownloaded() {
        assertEquals(3, albumDownloadable(album()))
        assertEquals(1, albumDownloadable(album(states = mapOf("needs_review" to 1, "downloading" to 1))))
        assertEquals(0, albumDownloadable(album(missing = 2, states = mapOf("needs_review" to 2))))  // the user decides first
        assertEquals(0, albumDownloadable(album(missing = 0)))
        assertEquals(0, albumDownloadable(album(name = null)))
    }

    @Test fun playlistLineUsesTheServersReason() {
        val refused = SpotifyPlaylist("p", "Road", contentsStatus = "forbidden", contentsReason = "Spotify refused (HTTP 403)")
        assertEquals("Spotify refused (HTTP 403)" to true, playlistStatusLine(refused))
        val partial = SpotifyPlaylist("p", "City Pop", contentsAvailable = true, contentsStatus = "partial", stored = 40, matched = 2, skipped = 9)
        assertEquals("2/40 in your library · 9 item(s) not importable", playlistStatusLine(partial).first)
        val file = SpotifyPlaylist("file:1", "Mine", contentsAvailable = true, contentsStatus = "ok", source = "file", stored = 3, matched = 3)
        assertEquals("3/3 in your library · from a file", playlistStatusLine(file).first)
        // an older server without contentsStatus
        assertTrue(playlistStatusLine(SpotifyPlaylist("p", "Old", contentsAvailable = false)).second)
        assertEquals("Imported from a file", playlistSourceLabel(file))
    }

    @Test fun decodesMissingEndpoints() {
        val summary = json.decodeFromString(MissingSummary.serializer(), """
            {"tracks":8935,"states":{"in_library":10,"needs_review":0,"queued":0,"searching":0,"downloading":0,
             "scanning":0,"imported":0,"unavailable":420,"failed":0,"missing":8505,"not_checked":8505},
             "matched":10,"missing":8925,"duplicates":0,"librarySongs":16,"missingAlbums":5000,
             "lastMatch":{"trigger":"library-change","stats":{"matched":10}},"source":"Soulseek and YouTube"}""")
        assertEquals(10, summary.matched)
        assertEquals(0, inProgressCount(summary))
        assertEquals("10 of 8935 songs are in your library · 8925 missing", summaryLine(summary))

        val page = json.decodeFromString(MissingTrackPage.serializer(), """
            {"total":1,"items":[{"spotifyId":"x","title":"Le Velo Sauvage (Remix)","artists":["Echo Lali"],"album":"Remixes",
             "image":null,"durationMs":null,"isrc":null,"liked":false,"origin":"file","state":"needs_review",
             "detail":"A similar song is in your library.","playable":false,"confidence":0.815,"method":"fuzzy","duplicates":0,
             "candidates":[{"song_id":"s9","title":"Le Velo Sauvage","artist":"Echo Lali","album":"La Valise","score":0.815}],
             "songId":"s9","albumKey":"echo lali|remixes"}]}""")
        val t = page.items.single()
        assertFalse(t.playable)
        assertEquals("s9", t.candidates.single().songId)

        val status = json.decodeFromString(SyncStatus.serializer(), """
            {"connected":true,"account":{"id":"u","name":"Me"},"running":false,"next_run":null,
             "counts":{"playlists":50,"playlists_with_songs":49,"playlists_unreadable":0,"playlists_from_files":2,"tracks":8935,"liked":527},
             "last_run":{"status":"ok","started_at":"2026-12-10T17:50:00Z","finished_at":"2026-12-10T17:52:15Z"}}""")
        assertEquals(49, status.counts.playlists_with_songs)
    }

    @Test fun importResultsAndLinks() {
        val r = json.decodeFromString(FileImportResult.serializer(), """
            {"format":"csv","playlists":[{"name":"Tune CSV test","playlistId":"file:48f6","action":"created","tracks":3,"newTracks":2,
             "duplicatesRemoved":0,"skipped":0},{"name":"Road","playlistId":"37i9","action":"skipped",
             "reason":"This playlist is already synced from Spotify; its songs come from Spotify.","tracks":0,"duplicatesRemoved":0,"skipped":0}]}""")
        assertEquals(2, r.playlists.size)
        assertEquals("Added", importActionLabel(r.playlists[0].action))
        assertTrue(r.playlists[1].reason!!.contains("already synced"))

        assertTrue(looksLikePlaylistLink("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"))
        assertTrue(looksLikePlaylistLink("open.spotify.com/intl-fr/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        assertTrue(looksLikePlaylistLink("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertFalse(looksLikePlaylistLink("https://open.spotify.com/album/37i9dQZF1DXcBWIGoYBM5M"))
        assertFalse(looksLikePlaylistLink("https://evil.example/open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"))
    }
}
