package app.tune.music.data.listening

import app.tune.music.data.api.Album
import app.tune.music.data.library.WhatsNew
import app.tune.music.data.local.PlayEvent
import app.tune.music.data.tune.ListenBatch
import app.tune.music.data.tune.PromptResult
import app.tune.music.data.tune.StatsDto
import app.tune.music.ui.stats.peakHourLine
import app.tune.music.ui.stats.toSong
import app.tune.music.ui.whatsnew.addedLabel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DiscoveryTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val min = 60_000L

    private fun event(id: Long, playedAt: Long) = PlayEvent(id, "s$id", "Song $id", "A", "ar1", "Al", "al1", "c1", "Rock", 40_000, playedAt)

    @Test fun onlySettledListensAreMarkedAsSent() {
        val now = 1_000 * min
        val rows = listOf(event(1, now - 120 * min), event(2, now - 40 * min), event(3, now - 5 * min), event(4, now - 50 * min))
        // 3 may still be playing: it and everything after it go again next time
        assertEquals(2L, ListenUploader.doneUpTo(rows, now))
        assertEquals(0L, ListenUploader.doneUpTo(listOf(event(9, now - min)), now))
        assertEquals(0L, ListenUploader.doneUpTo(emptyList(), now))
    }

    @Test fun listensGoInTheServersShape() {
        val dto = ListenUploader.toDto(event(7, 1_700_000_000_000))
        assertEquals("2023-11-14T22:13:20Z", dto.playedAt)
        val body = Json.encodeToString(ListenBatch.serializer(), ListenBatch(listOf(dto), "phone"))
        assertTrue(body.contains("\"songId\":\"s7\"") && body.contains("\"listenedMs\":40000") && body.contains("\"device\":\"phone\""))
    }

    @Test fun decodesStatsAndPromptPlaylists() {
        val s = json.decodeFromString(StatsDto.serializer(), """
            {"range":"month","minutes":2140,"plays":612,"songs":233,"artists":71,"days":26,"since":"2026-11-13T10:00:00+00:00",
             "topSongs":[{"id":"s1","title":"Stargazing","artist":"Myles Smith","artistId":null,"album":"My Mess","albumId":"al",
                          "coverArt":"al-1","genre":"Pop","plays":9,"minutes":22}],
             "topArtists":[{"name":"Måneskin","artistId":"ar","coverArt":null,"plays":90,"minutes":300}],
             "topGenres":[{"name":"Rock","plays":200,"minutes":820}],"byHour":[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,9,3,1,0]}""")
        assertEquals(2140, s.minutes); assertEquals("Stargazing", s.topSongs.single().toSong().title)
        assertEquals("Måneskin", s.topArtists.single().name); assertEquals(24, s.byHour.size)
        assertEquals("You listen most around 20:00.", peakHourLine(s.byHour))
        assertNull(peakHourLine(List(24) { 0 }))

        val p = json.decodeFromString(PromptResult.serializer(), """
            {"title":"Chill 90s rock","understood":["mood: chill","years: 1990–1999"],
             "songs":[{"id":"x","title":"Glycerine","artist":"Bush","album":"Sixteen Stone","duration":266,"year":1994,"isDir":false}]}""")
        assertEquals("Glycerine", p.songs.single().title); assertEquals(2, p.understood.size)
    }

    @Test fun whatsNewKnowsWhenAlbumsWereAdded() {
        val a = Album(id = "a", name = "New", created = "2026-12-10T18:51:47.29522049Z")
        val at = WhatsNew.addedAt(a)!!
        assertTrue(WhatsNew.isNew(a, at - 1)); assertFalse(WhatsNew.isNew(a, at))
        assertNull(WhatsNew.addedAt(Album(id = "b"))); assertFalse(WhatsNew.isNew(Album(id = "b"), 0))
        assertTrue(WhatsNew.addedAt(Album(id = "c", created = "2026-12-10T18:51:47+01:00")) != null)

        val today = LocalDate.of(2026, 12, 11)
        fun label(day: LocalDate) = addedLabel(day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), today, ZoneOffset.UTC, java.util.Locale.ENGLISH)
        assertEquals("Today", label(today)); assertEquals("Yesterday", label(today.minusDays(1)))
        assertEquals("3 days ago", label(today.minusDays(3))); assertEquals("20 Nov", label(LocalDate.of(2026, 11, 20)))
        assertEquals("4 Jan 2025", label(LocalDate.of(2025, 1, 4)))
        assertNull(addedLabel(null))
    }
}
