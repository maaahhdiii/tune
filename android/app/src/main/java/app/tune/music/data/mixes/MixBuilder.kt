package app.tune.music.data.mixes

import app.tune.music.data.api.Song
import app.tune.music.data.local.SongStat
import kotlin.random.Random

/**
 * Spotify-style "Made for you" mixes, as pure functions of your listening and the library,
 * so a given day (the [Random] seed) always gives the same mixes.
 */
object MixBuilder {
    const val DAILY_SIZE = 50
    const val WEEKLY_SIZE = 30
    const val MAX_DAILY = 6
    const val MIN_SONGS = 8

    /** Short plays (skips) barely count; a song played through counts fully. */
    private fun weight(s: SongStat) = s.ms.coerceAtLeast(0) + s.plays * 30_000L

    /** The genres you listen to most, heaviest first. */
    fun favouriteGenres(stats: List<SongStat>): List<String> =
        stats.filter { !it.genre.isNullOrBlank() }.groupBy { it.genre!! }
            .mapValues { (_, l) -> l.sumOf(::weight) }.entries.sortedByDescending { it.value }.map { it.key }

    fun SongStat.toSong() = Song(id = songId, title = title, artist = artist, artistId = artistId, album = album,
        albumId = albumId, coverArt = coverArt, genre = genre)

    /**
     * One Daily Mix: about 40% songs you already play in this genre (your favourites more likely),
     * the rest from the genre's [pool], by the artists you play first. Same artist never twice in a row.
     */
    fun daily(stats: List<SongStat>, pool: List<Song>, rnd: Random, size: Int = DAILY_SIZE): List<Song> {
        val byId = pool.associateBy { it.id }
        val familiar = stats.sortedByDescending(::weight).take(size).shuffled(rnd)
            .take((size * 0.4).toInt()).map { byId[it.songId] ?: it.toSong() }
        val taken = familiar.map { it.id }.toMutableSet()
        val artists = stats.mapNotNull { it.artist }.toSet()
        val rest = pool.filter { it.id !in taken }.shuffled(rnd)
        val (theirs, others) = rest.partition { it.artist in artists }
        val fresh = (theirs.take((size * 0.35).toInt()) + others + theirs.drop((size * 0.35).toInt()))
            .take(size - familiar.size)
        return spread((familiar + fresh).shuffled(rnd))
    }

    /** Library songs you've never played, from the genres you like first. */
    fun discover(candidates: List<Song>, played: Set<String>, liked: List<String>, rnd: Random, size: Int = WEEKLY_SIZE): List<Song> {
        val fresh = candidates.distinctBy { it.id }.filter { it.id !in played }.shuffled(rnd)
        val rank = liked.withIndex().associate { (i, g) -> g to i }
        val (inTaste, outside) = fresh.partition { it.genre in rank }
        val pick = inTaste.take((size * 0.7).toInt()) + outside
        return spread((pick + inTaste.drop((size * 0.7).toInt())).take(size).shuffled(rnd))
    }

    /** One to three songs from each new album, the artists you play first. */
    fun radar(albums: List<List<Song>>, artists: Set<String>, rnd: Random, size: Int = WEEKLY_SIZE): List<Song> {
        val ordered = albums.filter { it.isNotEmpty() }.sortedByDescending { a -> a.any { it.artist in artists } }
        val per = if (ordered.isEmpty()) 0 else (size / ordered.size).coerceIn(1, 3)
        return ordered.flatMap { it.shuffled(rnd).take(per) }.take(size)
    }

    /** Songs played at least twice, most played first. */
    fun onRepeat(stats: List<SongStat>, size: Int = WEEKLY_SIZE): List<Song> =
        stats.filter { it.plays >= 2 }.sortedWith(compareByDescending<SongStat> { it.plays }.thenByDescending { it.ms })
            .take(size).map { it.toSong() }

    /** Reorders so the same artist doesn't play twice in a row where that's possible. */
    fun spread(songs: List<Song>): List<Song> {
        val left = songs.toMutableList()
        val out = ArrayList<Song>(songs.size)
        while (left.isNotEmpty()) {
            val i = left.indexOfFirst { it.artist == null || it.artist != out.lastOrNull()?.artist }.takeIf { it >= 0 } ?: 0
            out += left.removeAt(i)
        }
        return out
    }
}
