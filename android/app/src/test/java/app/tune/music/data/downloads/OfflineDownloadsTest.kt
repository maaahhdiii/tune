package app.tune.music.data.downloads

import app.tune.music.data.local.DownloadEntity
import app.tune.music.data.local.DownloadStatus
import app.tune.music.data.local.DownloadedCollection
import app.tune.music.data.tune.LocalSong
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.ui.common.offlineStatusLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineDownloadsTest {
    private fun e(id: String, status: DownloadStatus) = DownloadEntity(id, "{}", null, 1000, status, 0)

    @Test fun progressCountsOnlyThisCollectionsSongs() {
        val st = DownloadState(
            mapOf("a" to e("a", DownloadStatus.DONE), "b" to e("b", DownloadStatus.QUEUED),
                "c" to e("c", DownloadStatus.FAILED), "x" to e("x", DownloadStatus.DONE)),
            listOf(DownloadedCollection("SP:playlist:1", "Mix", null, null, "[]", 0)))
        val p = st.progress(listOf("a", "b", "c"))
        assertEquals(1, p.done); assertEquals(1, p.failed); assertEquals(3, p.total)
        assertFalse(p.complete)
        assertTrue(st.progress(listOf("a", "x")).complete)
        assertTrue(st.isKept("SP:playlist:1"))
        assertFalse(st.isKept("SP:album:1"))
    }

    @Test fun statusLinesReadLikeSpotify() {
        assertEquals("Downloaded · 3 songs on this phone", offlineStatusLine(DownloadProgress(3, 0, 3), waitingForWifi = false))
        assertEquals("Downloading · 1 of 3", offlineStatusLine(DownloadProgress(1, 0, 3), waitingForWifi = false))
        assertEquals("Waiting for Wi-Fi · 1 of 3 downloaded", offlineStatusLine(DownloadProgress(1, 0, 3), waitingForWifi = true))
        assertEquals("2 of 3 downloaded · 1 failed, trying again later", offlineStatusLine(DownloadProgress(2, 1, 3), waitingForWifi = false))
        assertEquals("Downloaded · 3 songs on this phone · 4 more when they reach your server",
            offlineStatusLine(DownloadProgress(3, 0, 3), waitingForWifi = false, notOnServer = 4))
    }

    @Test fun spotifyPageKeys() {
        val k = OfflineKeys.spotify("playlist", "37i9dQ")
        assertEquals("SP:playlist:37i9dQ", k)
        assertEquals("playlist" to "37i9dQ", OfflineKeys.spotifyParts(k))
        assertNull(OfflineKeys.spotifyParts("ALBUM:12"))
        assertTrue(OfflineKeys.isSpotify(k))
    }

    @Test fun onlySongsOnTheServerCanBeDownloaded() {
        val tracks = listOf(
            SpotifyTrack("1", "Here", playable = true, local = LocalSong("s1", "Here")),
            SpotifyTrack("2", "Missing", playable = false),
            SpotifyTrack("3", "Matched but file gone", playable = false, local = LocalSong("s3", "Gone")),
        )
        assertEquals(listOf("s1"), tracks.downloadableSongs().map { it.id })
    }
}
