package app.tune.music.data.listening

import android.content.Context
import app.tune.music.data.local.HistoryDao
import app.tune.music.data.local.PlayEvent
import app.tune.music.data.tune.ListenBatch
import app.tune.music.data.tune.ListenDto
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends the phone's play history to the server (POST /library/listens) so Your stats and Made for you on the PC
 * know what you play here too. The first run sends everything already on the phone. Private sessions are never
 * written to the history, so they never leave the phone.
 *
 * The server keeps the longest time it was told for a listen, so the last few rows (whose time may still grow) are
 * sent again next time instead of being marked as done.
 */
@Singleton
class ListenUploader @Inject constructor(
    @ApplicationContext context: Context,
    private val history: HistoryDao,
    private val server: TuneServerRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("listens", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var pending: Job? = null

    /** Uploads soon (several songs ending close together make one request). */
    fun schedule(afterMs: Long = 15_000) {
        pending?.cancel()
        pending = scope.launch { delay(afterMs); upload() }
    }

    suspend fun upload() = lock.withLock {
        var after = prefs.getLong(KEY, 0)
        try {
            while (true) {
                val rows = history.after(after, BATCH)
                if (rows.isEmpty()) return@withLock
                server.api.listens(ListenBatch(rows.map(::toDto), "phone"))
                val done = doneUpTo(rows, System.currentTimeMillis())
                if (done <= after) return@withLock      // only songs that may still be playing: send them again later
                after = done
                prefs.edit().putLong(KEY, after).apply()
                if (rows.size < BATCH) return@withLock
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // offline, or a server without /library/listens: try again with the next song
        }
    }

    companion object {
        private const val KEY = "uploadedId"
        const val BATCH = 500
        /** A listen this old can't still be growing (a song plays for at most this long). */
        const val SETTLED_MS = 30 * 60_000L

        fun toDto(e: PlayEvent) = ListenDto(e.songId, e.title, e.artist, e.artistId, e.album, e.albumId, e.genre, e.coverArt,
            e.listenedMs, Instant.ofEpochMilli(e.playedAt).toString())

        /** The id up to which [rows] (oldest first) are final: everything before the first one that may still grow. */
        fun doneUpTo(rows: List<PlayEvent>, now: Long): Long {
            var done = 0L
            for (r in rows) {
                if (now - r.playedAt < SETTLED_MS) break
                done = r.id
            }
            return done
        }
    }
}
