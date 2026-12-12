package app.tune.music.data.tune

import app.tune.music.ui.acquisition.songJobLabel
import app.tune.music.ui.missing.canGetSong
import app.tune.music.ui.missing.isYoutubeLink
import app.tune.music.ui.missing.sourcesLabel
import app.tune.music.ui.profile.orderLabel
import app.tune.music.ui.search.trackStatusLabel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decodes JSON in the shape sync-api returns (same Json settings as the app) and checks the labels shown for it. */
class ServerContractTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    @Test fun decodesLibrarySearch() {
        val body = """
        {"query":"stargazing","tracks":[
          {"spotifyId":"3v","title":"Stargazing","artists":["Kygo","Justin Jarvis"],"album":"Stargazing","durationMs":216000,
           "isrc":"SEBGA1700001","image":null,"liked":true,"status":"missing","playable":false,"confidence":null,"method":null,
           "duplicates":0,"local":null,"extraFieldFromNewerServer":1},
          {"spotifyId":"4x","title":"Bonjour","artists":["Echo Lali"],"status":"matched","playable":true,"confidence":0.99,
           "method":"exact","duplicates":1,"local":{"id":"s1","title":"Bonjour","artist":"Echo Lali","duration":180}}],
         "albums":[],"artists":[],"playlists":[{"spotifyId":"p","name":"Road","total":12,"contentsAvailable":false,"importedPlaylistId":null}],
         "lidarr":[],"catalog":true,"catalogError":null,"topTrackId":"4x"}
        """
        val r = json.decodeFromString(LibrarySearch.serializer(), body)
        assertEquals(2, r.tracks.size)
        val missing = r.tracks[0]
        assertFalse(missing.playable); assertNull(missing.local); assertEquals("Kygo, Justin Jarvis", missing.artistLine)
        val matched = r.tracks[1]
        assertTrue(matched.playable); assertEquals("s1", matched.local?.toSong()?.id); assertEquals(180, matched.local?.toSong()?.duration)
        assertFalse(r.playlists.single().contentsAvailable)
        assertTrue(r.catalog); assertEquals("4x", r.topTrackId)
    }

    @Test fun statusLabels() {
        val onServer = LocalSong("s1")
        assertEquals("In your library", trackStatusLabel(SpotifyTrack("a", "t", status = "matched", playable = true, local = onServer)).first)
        // "playable" without a song on the server is never shown as playable
        assertFalse(trackStatusLabel(SpotifyTrack("a", "t", status = "matched", playable = true)).first == "In your library")
        assertFalse(trackStatusLabel(SpotifyTrack("a", "t", status = "matched", playable = false)).first == "In your library")
        assertEquals("Not downloaded", trackStatusLabel(SpotifyTrack("a", "t", status = "missing")).first)
        assertEquals("Review", trackStatusLabel(SpotifyTrack("a", "t", status = "ambiguous")).first)

        assertEquals("Not found", trackStatusLabel(SpotifyTrack("a", "t", state = "unavailable")).first)
        assertEquals("Downloading 40%", trackStatusLabel(SpotifyTrack("a", "t", state = "downloading", progress = 0.4)).first)
    }

    @Test fun decodesSongSources() {
        val jobs = """[{"id":8,"spotifyId":"sp8","title":"Open Arms","artists":["SZA","Travis Scott"],"album":"SOS",
            "status":"downloading","source":"soulseek","sources":["soulseek","youtube"],"message":"Downloading from Soulseek",
            "progress":0.42,"pick":{"user":"x","filename":"a\\b.mp3"},"tried":[],"file":null,"size":null,"format":null,
            "origin":"auto","requestedBy":"tune","createdAt":"2026-12-11T00:50:00Z","updatedAt":"2026-12-11T00:51:00Z",
            "finishedAt":null,"nextTryAt":null},
           {"id":9,"spotifyId":null,"title":"x","artists":[],"status":"not_found","source":"youtube","sources":["youtube"],
            "tried":[{"source":"soulseek","result":"not_found","message":"no file","at":"t"}],"newField":true}]"""
        val j = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(SongJob.serializer()), jobs)
        assertEquals("SZA, Travis Scott", j[0].artistLine)
        assertEquals(0.42, j[0].progress!!, 0.0)
        assertEquals("Downloading from Soulseek", songJobLabel(j[0]).first)
        assertEquals("Not found", songJobLabel(j[1]).first)
        assertEquals("soulseek", j[1].tried.single().source)

        val summary = """{"counts":{"queued":19,"done":3},"auto":true,"perHour":40,"startedLastHour":5,
            "order":["soulseek","youtube"],"enabled":["soulseek","youtube"],"soulseekPrefer":"mp3",
            "soulseek":{"configured":true,"connected":true,"loggedIn":true,"username":null},"freeGb":45.9,"folder":"/music/Tune"}"""
        val s = json.decodeFromString(SongsSummary.serializer(), summary)
        assertTrue(s.soulseek.loggedIn); assertEquals(19, s.counts["queued"])

        val settings = """{"syncIntervalHours":6,"source":"Soulseek and YouTube",
            "songsAuto":true,"songsPerHour":40,"songSources":["soulseek","youtube"],"songSourcesEnabled":["youtube"],"soulseekPrefer":"flac"}"""
        val st = json.decodeFromString(ServerSettings.serializer(), settings)
        assertTrue(st.songsAuto); assertEquals(listOf("soulseek", "youtube"), st.songSources); assertEquals("flac", st.soulseekPrefer)
        // An older server without the song fields still decodes.
        assertTrue(json.decodeFromString(ServerSettings.serializer(), """{"syncIntervalHours":6}""").songSources.isEmpty())
    }

    @Test fun songSourceLabels() {
        assertEquals("Soulseek, then YouTube", sourcesLabel(null))
        assertEquals("YouTube", sourcesLabel(listOf("youtube")))
        assertEquals("YouTube only", orderLabel(listOf("youtube")))
        assertEquals("Soulseek, then YouTube", orderLabel(listOf("soulseek", "youtube")))
        assertTrue(canGetSong("unavailable")); assertTrue(canGetSong("failed")); assertTrue(canGetSong("imported"))
        assertFalse(canGetSong("in_library")); assertFalse(canGetSong("downloading")); assertFalse(canGetSong("needs_review"))
        assertTrue(isYoutubeLink("https://youtu.be/5NV6Rdv1a3I?si=abc"))
        assertTrue(isYoutubeLink("https://www.youtube.com/watch?v=5NV6Rdv1a3I&list=RD"))
        assertTrue(isYoutubeLink("https://music.youtube.com/watch?v=5NV6Rdv1a3I"))
        assertFalse(isYoutubeLink("https://example.com/watch?v=5NV6Rdv1a3I"))
        assertFalse(isYoutubeLink("youtube"))
    }
}
