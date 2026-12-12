package app.tune.music.data.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.local.DownloadDao
import app.tune.music.data.local.DownloadEntity
import app.tune.music.data.local.DownloadStatus
import app.tune.music.data.local.DownloadedCollection
import app.tune.music.data.session.SessionManager
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.data.tune.TuneServerRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadState(val songs: Map<String, DownloadEntity>, val collections: List<DownloadedCollection>) {
    fun isDone(songId: String) = songs[songId]?.status == DownloadStatus.DONE
    val totalBytes get() = songs.values.sumOf { it.sizeBytes }
    val doneCount get() = songs.values.count { it.status == DownloadStatus.DONE }
    val pendingCount get() = songs.values.count { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
    val failedCount get() = songs.values.count { it.status == DownloadStatus.FAILED }
    fun isKept(key: String) = collections.any { it.key == key }

    /** How far a set of songs is on this phone. */
    fun progress(songIds: Collection<String>): DownloadProgress {
        var done = 0; var failed = 0
        songIds.forEach { when (songs[it]?.status) { DownloadStatus.DONE -> done++; DownloadStatus.FAILED -> failed++; else -> {} } }
        return DownloadProgress(done, failed, songIds.size)
    }
}

data class DownloadProgress(val done: Int, val failed: Int, val total: Int) {
    val complete get() = total > 0 && done == total
    val fraction get() = if (total == 0) 0f else done.toFloat() / total
}

/** Downloaded-collection keys. Navidrome: "ALBUM:<id>", "PLAYLIST:<id>", "LIKED:liked". Spotify pages: "SP:<kind>:<id>". */
object OfflineKeys {
    fun spotify(kind: String, id: String) = "SP:$kind:$id"
    fun isSpotify(key: String) = key.startsWith("SP:")
    /** ("playlist" | "album" | "liked", id) for a Spotify key. */
    fun spotifyParts(key: String): Pair<String, String>? = key.split(":", limit = 3).takeIf { it.size == 3 && it[0] == "SP" }?.let { it[1] to it[2] }
}

/** The songs of a Spotify page that can be downloaded (on the server and matched). */
fun List<SpotifyTrack>.downloadableSongs(): List<Song> = mapNotNull { t -> t.local?.takeIf { t.playable }?.toSong() }

/**
 * Keeps albums and playlists on the phone so they play without a connection, like Spotify's downloads:
 * a kept collection stays in step with its source (songs added later download too, removed ones are deleted).
 */
@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val json: Json,
    private val sessions: SessionManager,
) {
    val state: Flow<DownloadState> = combine(dao.all(), dao.collections()) { songs, cols ->
        DownloadState(songs.associateBy { it.songId }, cols)
    }

    val collectionKeys: Flow<Set<String>> = dao.collections().map { list -> list.map { it.key }.toSet() }

    /** Local file for a downloaded song, or null. Cheap enough to call when building the queue. */
    suspend fun localFile(songId: String): File? =
        dao.get(songId)?.takeIf { it.status == DownloadStatus.DONE }?.filePath?.let(::File)?.takeIf { it.exists() }

    suspend fun downloadedSongs(): List<Song> =
        dao.done().mapNotNull { runCatching { json.decodeFromString<Song>(it.songJson) }.getOrNull() }

    /** The downloaded songs of one kept collection, in its order (to show it offline). */
    suspend fun offlineSongs(key: String): Pair<DownloadedCollection, List<Song>>? {
        val c = dao.collectionsNow().firstOrNull { it.key == key } ?: return null
        val ids = runCatching { json.decodeFromString<List<String>>(c.songIdsJson) }.getOrDefault(emptyList())
        val byId = dao.done().associateBy { it.songId }
        val songs = ids.mapNotNull { id -> byId[id]?.let { runCatching { json.decodeFromString<Song>(it.songJson) }.getOrNull() } }
        return c to songs
    }

    /** Starts keeping a collection on the phone (or updates its name and songs). */
    suspend fun downloadCollection(key: String, name: String, subtitle: String?, coverArt: String?, songs: List<Song>) {
        val existing = dao.collectionsNow().firstOrNull { it.key == key }
        dao.upsertCollection(DownloadedCollection(key, name, subtitle, coverArt,
            json.encodeToString(songs.map { it.id }.distinct()), existing?.addedAt ?: System.currentTimeMillis()))
        enqueue(songs)
        cleanupOrphans()
        startWorker(context, sessions.downloadOverCellular.value)
    }

    /** Brings a kept collection in step with its current songs. Does nothing if it isn't kept. */
    suspend fun sync(key: String, songs: List<Song>, name: String? = null, subtitle: String? = null, coverArt: String? = null) {
        val c = dao.collectionsNow().firstOrNull { it.key == key } ?: return
        val ids = songs.map { it.id }.distinct()
        val old = runCatching { json.decodeFromString<List<String>>(c.songIdsJson) }.getOrDefault(emptyList())
        val known = dao.allNow().associateBy { it.songId }
        val missingFiles = withContext(Dispatchers.IO) {
            ids.filter { id -> known[id]?.let { it.status == DownloadStatus.DONE && it.filePath?.let(::File)?.exists() != true } == true }
        }
        if (ids == old && missingFiles.isEmpty() && ids.all { it in known } && (name == null || name == c.name)) return
        dao.upsertCollection(c.copy(name = name ?: c.name, subtitle = subtitle ?: c.subtitle, coverArt = coverArt ?: c.coverArt,
            songIdsJson = json.encodeToString(ids)))
        if (missingFiles.isNotEmpty()) dao.delete(missingFiles)   // the file was deleted: download it again
        enqueue(songs)
        cleanupOrphans()
        startWorker(context, sessions.downloadOverCellular.value)
    }

    private suspend fun enqueue(songs: List<Song>) {
        val now = System.currentTimeMillis()
        dao.insertAll(songs.distinctBy { it.id }.mapIndexed { i, s ->
            DownloadEntity(s.id, json.encodeToString(s), null, 0, DownloadStatus.QUEUED, now + i)
        })
    }

    suspend fun removeCollection(key: String) {
        dao.deleteCollection(key)
        cleanupOrphans()
    }

    suspend fun removeAll() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        dao.deleteAllCollections()
        dao.deleteAll()
        withContext(Dispatchers.IO) { downloadDir(context).deleteRecursively() }
    }

    /** Failed songs get another go. */
    suspend fun retryFailed() {
        dao.requeueFailed()
        startWorker(context, sessions.downloadOverCellular.value)
    }

    suspend fun setOverCellular(on: Boolean) {
        sessions.setDownloadOverCellular(on)
        startWorker(context, on, replace = true)
    }

    /** Deletes songs that no remaining downloaded collection needs. */
    private suspend fun cleanupOrphans() {
        val keep = dao.collectionsNow().flatMap { runCatching { json.decodeFromString<List<String>>(it.songIdsJson) }.getOrDefault(emptyList()) }.toSet()
        val remove = dao.allNow().filter { it.songId !in keep }
        if (remove.isEmpty()) return
        withContext(Dispatchers.IO) { remove.forEach { e -> e.filePath?.let { File(it).delete() } } }
        dao.delete(remove.map { it.songId })
    }

    /** True when downloads would wait: no Wi-Fi (or other unmetered network) and cellular downloads are off. */
    fun waitingForWifi(): Boolean {
        if (sessions.downloadOverCellular.value) return false
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    companion object {
        private const val WORK = "tune-downloads"
        private const val SYNC = "tune-downloads-sync"

        fun downloadDir(context: Context) = File(context.filesDir, "downloads").apply { mkdirs() }

        fun startWorker(context: Context, overCellular: Boolean, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(Constraints.Builder()
                    .setRequiredNetworkType(if (overCellular) NetworkType.CONNECTED else NetworkType.UNMETERED)
                    .setRequiresStorageNotLow(true)
                    .build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK,
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** Every hour (when online), kept collections are compared with their source. */
        fun scheduleSync(context: Context) {
            val request = PeriodicWorkRequestBuilder<DownloadSyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(SYNC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

/** Current songs of a kept collection, from Navidrome or from the Tune server's Spotify pages. */
@Singleton
class OfflineSources @Inject constructor(
    private val repo: MusicRepository,
    private val server: TuneServerRepository,
) {
    suspend fun songs(key: String): List<Song>? {
        OfflineKeys.spotifyParts(key)?.let { (kind, id) ->
            return when (kind) {
                "playlist" -> server.playlist(id).tracks.downloadableSongs()
                "album" -> server.album(id).tracks.downloadableSongs()
                "liked" -> server.liked().items.downloadableSongs()
                else -> null
            }
        }
        val (type, id) = key.split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return when (type) {
            "ALBUM" -> repo.album(id).song.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))
            "PLAYLIST" -> repo.playlist(id).entry
            "LIKED" -> repo.starred().song.reversed()
            else -> null
        }
    }
}

/** Brings every kept collection in step with its source (new songs in a playlist, newly liked songs…). */
@HiltWorker
class DownloadSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: DownloadDao,
    private val downloads: DownloadRepository,
    private val sources: OfflineSources,
    private val sessions: SessionManager,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (sessions.active == null) sessions.restore()
        if (sessions.active == null) return Result.success()
        for (c in dao.collectionsNow()) {
            try {
                val songs = sources.songs(c.key) ?: continue
                downloads.sync(c.key, songs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // the server can't be reached or the collection is gone: keep what's on the phone
            }
        }
        return Result.success()
    }
}

@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: DownloadDao,
    private val sessions: SessionManager,
) : CoroutineWorker(context, params) {

    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val claim = Mutex()
    private val tried = HashSet<String>()
    private val finished = AtomicInteger(0)
    private val failures = AtomicInteger(0)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (sessions.active == null) sessions.restore()
        if (sessions.active == null) return@withContext Result.success()
        dao.resetStuck()
        val total = dao.pendingCount()
        if (total == 0) return@withContext Result.success()
        notifyProgress(0, total)
        coroutineScope {
            repeat(PARALLEL) {
                launch {
                    while (true) {
                        val next = claimNext() ?: break
                        val url = sessions.downloadUrl(next.songId)
                        val ok = url != null && try { fetch(next, url) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
                        if (!ok) {
                            failures.incrementAndGet()
                            dao.upsert(next.copy(status = DownloadStatus.FAILED, addedAt = System.currentTimeMillis()))
                        }
                        notifyProgress(finished.incrementAndGet(), maxOf(total, finished.get()))
                    }
                }
            }
        }
        cancelNotification()
        // songs that failed get one more go later (e.g. the server was restarting)
        if (failures.get() > 0 && runAttemptCount < 3) Result.retry() else Result.success()
    }

    /** The next song to download, never the same one twice in one run. */
    private suspend fun claimNext(): DownloadEntity? = claim.withLock {
        val next = dao.pending(tried.toList()) ?: return@withLock null
        tried += next.songId
        dao.upsert(next.copy(status = DownloadStatus.DOWNLOADING))
        next
    }

    private suspend fun fetch(entry: DownloadEntity, url: String): Boolean {
        val dir = DownloadRepository.downloadDir(applicationContext)
        http.newCall(Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) return false
            val type = res.header("Content-Type").orEmpty()
            if (type.contains("json") || type.contains("xml")) return false   // Subsonic error body
            val ext = when {
                type.contains("flac") -> "flac"
                type.contains("ogg") || type.contains("opus") -> "ogg"
                type.contains("mp4") || type.contains("m4a") || type.contains("aac") -> "m4a"
                else -> "mp3"
            }
            val tmp = File(dir, "${entry.songId}.part")
            val body = res.body ?: return false
            body.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            val expected = body.contentLength()
            if (tmp.length() == 0L || (expected > 0 && tmp.length() != expected)) { tmp.delete(); return false }
            val file = File(dir, "${entry.songId}.$ext")
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
            // the collection may have been removed while this song downloaded
            if (dao.get(entry.songId) == null) { file.delete(); return true }
            dao.upsert(entry.copy(status = DownloadStatus.DONE, filePath = file.absolutePath, sizeBytes = file.length()))
            return true
        }
    }

    // ---- progress notification (a foreground notification keeps long downloads going with the screen off)

    private suspend fun notifyProgress(done: Int, total: Int) {
        val n = NotificationCompat.Builder(applicationContext, channel())
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading music")
            .setContentText("$done of $total songs")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
        // Not allowed when the app is in the background on newer Android: then it downloads without it.
        try { setForeground(info) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    private fun cancelNotification() {
        applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    private fun channel(): String {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of songs downloading for offline listening"
            })
        }
        return CHANNEL
    }

    companion object {
        private const val PARALLEL = 3
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4107
    }
}
