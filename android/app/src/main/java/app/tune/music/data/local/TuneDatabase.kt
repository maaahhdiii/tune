package app.tune.music.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** One listening session of a song (logged after 30 s of actual playback). */
@Entity(tableName = "play_events", indices = [Index("playedAt"), Index("songId")])
data class PlayEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val songId: String,
    val title: String,
    val artist: String?,
    val artistId: String?,
    val album: String?,
    val albumId: String?,
    val coverArt: String?,
    val genre: String?,
    val listenedMs: Long,
    val playedAt: Long,
)

enum class DownloadStatus { QUEUED, DOWNLOADING, DONE, FAILED }

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val songId: String,
    val songJson: String,
    val filePath: String?,
    val sizeBytes: Long,
    val status: DownloadStatus,
    val addedAt: Long,
)

/** An album/playlist the user chose to keep offline. */
@Entity(tableName = "downloaded_collections")
data class DownloadedCollection(
    @PrimaryKey val key: String,          // "ALBUM:<id>" or "PLAYLIST:<id>" or "LIKED:liked"
    val name: String,
    val subtitle: String?,
    val coverArt: String?,
    val songIdsJson: String,
    val addedAt: Long,
)

@Entity(tableName = "search_history")
data class SearchEntry(@PrimaryKey val query: String, val at: Long)

data class CountRow(val key: String, val label: String, val sub: String?, val coverArt: String?, val plays: Int, val ms: Long)
data class HourRow(val hour: Int, val ms: Long)

/** One song's listening since some time: how often and how long it was played. */
data class SongStat(
    val songId: String, val title: String, val artist: String?, val artistId: String?, val album: String?,
    val albumId: String?, val coverArt: String?, val genre: String?, val plays: Int, val ms: Long,
)

@Dao
interface HistoryDao {
    @Insert
    suspend fun insert(e: PlayEvent): Long

    @Query("UPDATE play_events SET listenedMs = :ms WHERE id = :id")
    suspend fun updateListened(id: Long, ms: Long)

    @Query("SELECT * FROM play_events ORDER BY playedAt DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<PlayEvent>>

    @Query("SELECT COALESCE(SUM(listenedMs),0) FROM play_events WHERE playedAt BETWEEN :from AND :to")
    suspend fun totalMs(from: Long, to: Long): Long

    @Query("SELECT COUNT(*) FROM play_events WHERE playedAt BETWEEN :from AND :to")
    suspend fun count(from: Long, to: Long): Int

    @Query("SELECT COUNT(DISTINCT date(playedAt/1000,'unixepoch','localtime')) FROM play_events WHERE playedAt BETWEEN :from AND :to")
    suspend fun activeDays(from: Long, to: Long): Int

    @Query("""SELECT songId AS `key`, title AS label, artist AS sub, coverArt, COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt BETWEEN :from AND :to
              GROUP BY songId ORDER BY plays DESC, ms DESC LIMIT :limit""")
    suspend fun topSongs(from: Long, to: Long, limit: Int): List<CountRow>

    @Query("""SELECT COALESCE(artistId, artist) AS `key`, artist AS label, NULL AS sub, MAX(coverArt) AS coverArt,
                     COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt BETWEEN :from AND :to AND artist IS NOT NULL
              GROUP BY COALESCE(artistId, artist) ORDER BY ms DESC LIMIT :limit""")
    suspend fun topArtists(from: Long, to: Long, limit: Int): List<CountRow>

    @Query("""SELECT COALESCE(albumId, album) AS `key`, album AS label, MAX(artist) AS sub, MAX(coverArt) AS coverArt,
                     COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt BETWEEN :from AND :to AND album IS NOT NULL
              GROUP BY COALESCE(albumId, album) ORDER BY ms DESC LIMIT :limit""")
    suspend fun topAlbums(from: Long, to: Long, limit: Int): List<CountRow>

    @Query("""SELECT genre AS `key`, genre AS label, NULL AS sub, MAX(coverArt) AS coverArt, COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt BETWEEN :from AND :to AND genre IS NOT NULL AND genre != ''
              GROUP BY genre ORDER BY ms DESC LIMIT :limit""")
    suspend fun topGenres(from: Long, to: Long, limit: Int): List<CountRow>

    @Query("""SELECT CAST(strftime('%H', playedAt/1000, 'unixepoch', 'localtime') AS INTEGER) AS hour, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt BETWEEN :from AND :to GROUP BY hour""")
    suspend fun byHour(from: Long, to: Long): List<HourRow>

    @Query("SELECT * FROM play_events WHERE playedAt BETWEEN :from AND :to ORDER BY playedAt ASC LIMIT 1")
    suspend fun first(from: Long, to: Long): PlayEvent?

    @Query("""SELECT songId AS `key`, title AS label, artist AS sub, coverArt, COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt > :since GROUP BY songId HAVING plays >= 2 ORDER BY plays DESC LIMIT :limit""")
    suspend fun onRepeat(since: Long, limit: Int): List<CountRow>

    @Query("""SELECT songId, MAX(title) AS title, MAX(artist) AS artist, MAX(artistId) AS artistId, MAX(album) AS album,
                     MAX(albumId) AS albumId, MAX(coverArt) AS coverArt, MAX(genre) AS genre, COUNT(*) AS plays, SUM(listenedMs) AS ms
              FROM play_events WHERE playedAt > :since GROUP BY songId""")
    suspend fun songStats(since: Long): List<SongStat>

    /** History rows after [after] (by id, oldest first): what still has to go to the server. */
    @Query("SELECT * FROM play_events WHERE id > :after ORDER BY id LIMIT :limit")
    suspend fun after(after: Long, limit: Int): List<PlayEvent>

    @Query("SELECT DISTINCT songId FROM play_events")
    suspend fun playedSongIds(): List<String>
}

@Dao
interface DownloadDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<DownloadEntity>)

    @Upsert
    suspend fun upsert(item: DownloadEntity)

    @Query("SELECT * FROM downloads")
    fun all(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads")
    suspend fun allNow(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status = 'DONE'")
    suspend fun done(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE songId = :id")
    suspend fun get(id: String): DownloadEntity?

    /** The next song to download: queued ones first, then failed ones again; never one of [exclude]. */
    @Query("""SELECT * FROM downloads WHERE status IN ('QUEUED','FAILED') AND songId NOT IN (:exclude)
              ORDER BY status = 'FAILED', addedAt LIMIT 1""")
    suspend fun pending(exclude: List<String>): DownloadEntity?

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('QUEUED','FAILED','DOWNLOADING')")
    suspend fun pendingCount(): Int

    @Query("UPDATE downloads SET status = 'QUEUED' WHERE status = 'FAILED'")
    suspend fun requeueFailed()

    @Query("UPDATE downloads SET status = 'QUEUED' WHERE status = 'DOWNLOADING'")
    suspend fun resetStuck()

    @Query("DELETE FROM downloads WHERE songId IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM downloads")
    suspend fun deleteAll()

    @Upsert
    suspend fun upsertCollection(c: DownloadedCollection)

    @Query("SELECT * FROM downloaded_collections ORDER BY addedAt DESC")
    fun collections(): Flow<List<DownloadedCollection>>

    @Query("SELECT * FROM downloaded_collections")
    suspend fun collectionsNow(): List<DownloadedCollection>

    @Query("DELETE FROM downloaded_collections WHERE `key` = :key")
    suspend fun deleteCollection(key: String)

    @Query("DELETE FROM downloaded_collections")
    suspend fun deleteAllCollections()
}

@Dao
interface SearchDao {
    @Upsert
    suspend fun add(e: SearchEntry)

    @Query("SELECT * FROM search_history ORDER BY at DESC LIMIT 12")
    fun recent(): Flow<List<SearchEntry>>

    @Query("DELETE FROM search_history WHERE `query` = :q")
    suspend fun remove(q: String)

    @Query("DELETE FROM search_history")
    suspend fun clear()
}

@Database(entities = [PlayEvent::class, DownloadEntity::class, DownloadedCollection::class, SearchEntry::class],
    version = 1, exportSchema = false)
abstract class TuneDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
    abstract fun downloads(): DownloadDao
    abstract fun search(): SearchDao
}
