package app.tune.music.data.mixes

import app.tune.music.data.api.Song
import app.tune.music.data.local.SongStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MixBuilderTest {
    private fun stat(id: String, artist: String, genre: String?, plays: Int, ms: Long) =
        SongStat(id, "t$id", artist, null, null, null, null, genre, plays, ms)
    private fun song(id: String, artist: String, genre: String? = "Rock") = Song(id = id, title = "t$id", artist = artist, genre = genre)

    private val pool = (1..120).map { song("p$it", "Artist ${it % 12}") }
    private val stats = (1..20).map { stat("p$it", "Artist ${it % 3}", "Rock", plays = 21 - it, ms = (21 - it) * 200_000L) }

    @Test fun favouriteGenresAreOrderedByListening() {
        val s = listOf(stat("1", "a", "Metal", 1, 60_000), stat("2", "b", "Jazz", 10, 2_000_000),
            stat("3", "c", "Metal", 1, 30_000), stat("4", "d", null, 50, 9_000_000))
        assertEquals(listOf("Jazz", "Metal"), MixBuilder.favouriteGenres(s))
    }

    @Test fun sameDayGivesTheSameMixAndTheNextDayADifferentOne() {
        val today = MixBuilder.daily(stats, pool, Random(100))
        assertEquals(today.map { it.id }, MixBuilder.daily(stats, pool, Random(100)).map { it.id })
        assertNotEquals(today.map { it.id }, MixBuilder.daily(stats, pool, Random(101)).map { it.id })
    }

    @Test fun dailyMixesFamiliarAndNewWithoutRepeats() {
        val mix = MixBuilder.daily(stats, pool, Random(7))
        assertEquals(MixBuilder.DAILY_SIZE, mix.size)
        assertEquals(mix.size, mix.map { it.id }.toSet().size)
        val known = stats.map { it.songId }.toSet()
        assertTrue(mix.count { it.id in known } in 15..20)          // ~40% songs you already play
        assertTrue(mix.zipWithNext().none { (a, b) -> a.artist == b.artist })
    }

    @Test fun discoverOnlyHasSongsYouHaventPlayed() {
        val played = pool.take(100).map { it.id }.toSet()
        val mix = MixBuilder.discover(pool + pool.take(5), played, listOf("Rock"), Random(1))
        assertEquals(20, mix.size)
        assertTrue(mix.none { it.id in played })
    }

    @Test fun radarPutsArtistsYouPlayFirst() {
        val albums = listOf((1..10).map { song("a$it", "New") }, (1..10).map { song("b$it", "Fav") })
        val mix = MixBuilder.radar(albums, setOf("Fav"), Random(3))
        assertEquals("Fav", mix.first().artist)
        assertEquals(6, mix.size)                                   // up to 3 per album
    }

    @Test fun onRepeatNeedsTwoPlays() {
        val s = listOf(stat("1", "a", null, 1, 999_999), stat("2", "b", null, 5, 10), stat("3", "c", null, 2, 10))
        assertEquals(listOf("2", "3"), MixBuilder.onRepeat(s).map { it.id })
    }
}
