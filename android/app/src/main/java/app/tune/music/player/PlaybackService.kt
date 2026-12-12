package app.tune.music.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.tune.music.MainActivity
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.session.SessionManager
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Owns the ExoPlayer. Media3 turns this into the media notification, lock screen and
 * Bluetooth controls. As a MediaLibraryService it also serves the Android Auto browse tree.
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {
    @Inject lateinit var repo: MusicRepository
    @Inject lateinit var sessions: SessionManager
    @Inject lateinit var items: MediaItemFactory
    @Inject lateinit var equalizer: EqualizerManager
    @Inject lateinit var effects: PlaybackEffects

    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Songs shown in Android Auto, with the list they came from (so a tap plays the whole list). */
    private val songCache = ConcurrentHashMap<String, Pair<Song, List<Song>>>()

    override fun onCreate() {
        super.onCreate()
        val audioSession = Util.generateAudioSessionIdV21(this)
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)   // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.setAudioSessionId(audioSession)
        equalizer.attach(audioSession)
        effects.attach(player, audioSession)

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        equalizer.release()
        effects.release()
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            scope.future { LibraryResult.ofItem(items.folder(ROOT, "Tune"), params) }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                   page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future {
                if (sessions.active == null) sessions.restore()
                val children = runCatching { children(parentId) }.getOrDefault(emptyList())
                LibraryResult.ofItemList(ImmutableList.copyOf(children), params)
            }

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                               mediaId: String): ListenableFuture<LibraryResult<MediaItem>> =
            scope.future {
                songCache[mediaId]?.let { LibraryResult.ofItem(items.song(it.first), null) }
                    ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            scope.future { mediaItems.map { resolve(it) }.toMutableList() }

        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // A single tap in Android Auto: play the whole list it came from, starting at that song.
            val single = mediaItems.singleOrNull()
            val cached = single?.let { songCache[it.mediaId] }
            if (single != null && single.localConfiguration == null && single.requestMetadata.mediaUri == null && cached != null) {
                val list = cached.second
                val idx = list.indexOfFirst { it.id == single.mediaId }.coerceAtLeast(0)
                MediaSession.MediaItemsWithStartPosition(list.map { items.song(it) }, idx, startPositionMs)
            } else {
                MediaSession.MediaItemsWithStartPosition(mediaItems.map { resolve(it) }, startIndex, startPositionMs)
            }
        }
    }

    private suspend fun resolve(item: MediaItem): MediaItem {
        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
        if (uri != null) return item.buildUpon().setUri(uri).build()
        return songCache[item.mediaId]?.let { items.song(it.first) } ?: item
    }

    private suspend fun children(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> listOf(
            items.folder(RECENT, "Recently added", type = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
            items.folder(PLAYLISTS, "Playlists", type = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
            items.folder(LIKED, "Liked Songs", type = MediaMetadata.MEDIA_TYPE_PLAYLIST),
            items.folder(MOST_PLAYED, "Most played", type = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
        )
        parentId == RECENT -> repo.albumList("newest", 40).map {
            items.folder("album:${it.id}", it.name, it.artist, it.coverArt, MediaMetadata.MEDIA_TYPE_ALBUM)
        }
        parentId == MOST_PLAYED -> repo.albumList("frequent", 40).map {
            items.folder("album:${it.id}", it.name, it.artist, it.coverArt, MediaMetadata.MEDIA_TYPE_ALBUM)
        }
        parentId == PLAYLISTS -> repo.playlists().map {
            items.folder("playlist:${it.id}", it.name, "${it.songCount ?: 0} songs", it.coverArt, MediaMetadata.MEDIA_TYPE_PLAYLIST)
        }
        parentId == LIKED -> songs(repo.starred().song)
        parentId.startsWith("album:") -> songs(repo.album(parentId.removePrefix("album:")).song)
        parentId.startsWith("playlist:") -> songs(repo.playlist(parentId.removePrefix("playlist:")).entry)
        else -> emptyList()
    }

    private suspend fun songs(list: List<Song>): List<MediaItem> {
        list.forEach { songCache[it.id] = it to list }
        return list.map { items.song(it) }
    }

    companion object {
        private const val ROOT = "root"
        private const val RECENT = "recent"
        private const val PLAYLISTS = "playlists"
        private const val LIKED = "liked"
        private const val MOST_PLAYED = "most_played"
    }
}

