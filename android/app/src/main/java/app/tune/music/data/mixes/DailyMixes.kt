package app.tune.music.data.mixes

import android.content.Context
import android.util.Log
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.local.HistoryDao
import app.tune.music.data.session.SessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** A built mix and the first day (epoch day) it should be rebuilt. */
@Serializable
data class MixSnapshot(val id: String, val songs: List<Song>, val until: Long)

@Serializable
private data class MixBook(val owner: String, val day: Long, val mixes: List<MixSnapshot>)

/**
 * "Made for you", the Spotify way: Daily Mixes new every day, Discover Weekly every Monday,
 * Release Radar every Friday, On Repeat daily. Built from this phone's listening and your library,
 * then kept in a file so a mix stays the same all day (and across restarts).
 */
@Singleton
class DailyMixes @Inject constructor(
    @ApplicationContext context: Context,
    private val repo: MusicRepository,
    private val history: HistoryDao,
    private val sessions: SessionManager,
    private val json: Json,
) {
    private val file = File(context.filesDir, "mixes.json")
    private val lock = Mutex()

    /** Today's mixes, in Spotify's order. Builds them on the first call of the day. */
    suspend fun today(): List<MixSnapshot> = lock.withLock {
        val owner = sessions.active?.let { "${it.serverUrl}|${it.username}" } ?: return emptyList()
        val day = LocalDate.now().toEpochDay()
        val old = read()?.takeIf { it.owner == owner }
        if (old != null && old.day == day) return old.mixes
        val built = runCatching { build(day, owner, old?.mixes.orEmpty().filter { it.until > day }) }
            .onFailure { Log.w("DailyMixes", "couldn't build today's mixes", it) }.getOrNull()
        // offline or the server failed: yesterday's mixes are better than none (and we try again next time)
        if (built == null || built.isEmpty()) return old?.mixes.orEmpty()
        write(MixBook(owner, day, built))
        built
    }

    suspend fun mix(id: String): MixSnapshot? = today().firstOrNull { it.id == id }

    private val genreMixes = HashMap<String, Pair<Long, List<Song>>>()

    /** A genre's mix (from its page): built like a Daily Mix, the same songs all day. */
    suspend fun genreMix(genre: String): List<Song> {
        val day = LocalDate.now().toEpochDay()
        synchronized(genreMixes) { genreMixes[genre]?.takeIf { it.first == day }?.let { return it.second } }
        val stats = history.songStats(System.currentTimeMillis() - 90L * DAY_MS).filter { it.genre == genre }
        val songs = MixBuilder.daily(stats, repo.randomSongs(200, genre), Random(day * 7919 + genre.hashCode()))
        synchronized(genreMixes) { genreMixes[genre] = day to songs }
        return songs
    }

    private suspend fun build(day: Long, owner: String, keep: List<MixSnapshot>): List<MixSnapshot> = coroutineScope {
        val rnd = Random(day * 7919 + owner.hashCode())
        val now = System.currentTimeMillis()
        val stats90 = history.songStats(now - 90L * DAY_MS)
        val stats30 = history.songStats(now - 30L * DAY_MS)
        val tomorrow = day + 1
        val kept = keep.associateBy { it.id }

        // Daily Mix 1–6: the genres you play most; with little history, the biggest genres in the library
        val fromListening = MixBuilder.favouriteGenres(stats90)
        val library = runCatching { repo.genres() }.getOrDefault(emptyList())
            .filter { it.songCount >= 15 && it.value.isNotBlank() }.map { it.value }
        val genres = (fromListening + library.filter { it !in fromListening }.take((3 - fromListening.size).coerceAtLeast(0)))
            .distinct().take(MixBuilder.MAX_DAILY)
        val pools = genres.map { g -> async { g to runCatching { repo.randomSongs(200, g) }.getOrDefault(emptyList()) } }.awaitAll()
        val dailies = pools.mapNotNull { (g, pool) ->
            MixBuilder.daily(stats90.filter { it.genre == g }, pool, rnd).takeIf { it.size >= MixBuilder.MIN_SONGS }
        }.mapIndexed { i, songs -> MixSnapshot("daily:${i + 1}", songs, tomorrow) }

        val discover = kept["discover"] ?: run {
            val played = history.playedSongIds().toSet()
            val candidates = pools.flatMap { it.second } + runCatching { repo.randomSongs(300) }.getOrDefault(emptyList())
            MixBuilder.discover(candidates, played, fromListening, rnd)
                .takeIf { it.size >= MixBuilder.MIN_SONGS }?.let { MixSnapshot("discover", it, next(day, DayOfWeek.MONDAY)) }
        }

        val radar = kept["radar"] ?: run {
            val newest = runCatching { repo.albumList("newest", 10) }.getOrDefault(emptyList())
            val albums = newest.map { a -> async { runCatching { repo.album(a.id).song }.getOrDefault(emptyList()) } }.awaitAll()
            MixBuilder.radar(albums, stats90.mapNotNull { it.artist }.toSet(), rnd)
                .takeIf { it.size >= MixBuilder.MIN_SONGS }?.let { MixSnapshot("radar", it, next(day, DayOfWeek.FRIDAY)) }
        }

        val repeat = MixBuilder.onRepeat(stats30).takeIf { it.isNotEmpty() }?.let { MixSnapshot("repeat", it, tomorrow) }

        dailies + listOfNotNull(discover, radar, repeat)
    }

    /** The epoch day of the next [dow] after [day] (a Monday's Discover Weekly lasts until next Monday). */
    private fun next(day: Long, dow: DayOfWeek) = LocalDate.ofEpochDay(day).with(TemporalAdjusters.next(dow)).toEpochDay()

    private suspend fun read(): MixBook? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(MixBook.serializer(), file.readText()) }.getOrNull()
    }

    private suspend fun write(book: MixBook) = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(file.parentFile, "mixes.json.tmp")
            tmp.writeText(json.encodeToString(MixBook.serializer(), book))
            tmp.renameTo(file)
        }
    }

    private companion object { const val DAY_MS = 86_400_000L }
}
