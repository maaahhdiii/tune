package app.tune.music.player

import android.net.Uri
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.tune.music.data.api.Song
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.session.SessionManager
import javax.inject.Inject
import javax.inject.Singleton

/** Converts songs to playable Media3 items (downloaded file if available, otherwise a stream URL). */
@Singleton
class MediaItemFactory @Inject constructor(
    private val sessions: SessionManager,
    private val downloads: DownloadRepository,
) {
    suspend fun song(song: Song): MediaItem {
        val uri: Uri = downloads.localFile(song.id)?.let { Uri.fromFile(it) } ?: sessions.streamUrl(song.id).toUri()
        return MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .setGenre(song.genre)
                    .setArtworkUri(sessions.coverUrl(song.coverArt, 600)?.toUri())
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(bundleOf(
                        "albumId" to song.albumId,
                        "artistId" to song.artistId,
                        "coverArt" to song.coverArt,
                        "duration" to (song.duration ?: 0),
                    ))
                    .build()
            )
            .build()
    }

    /** A folder in Android Auto's browse tree. */
    fun folder(id: String, title: String, subtitle: String? = null, coverArt: String? = null,
               type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(sessions.coverUrl(coverArt, 400)?.toUri())
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .build()
            )
            .build()
}

fun MediaItem.toSong(): Song {
    val m = mediaMetadata
    val x = m.extras
    return Song(
        id = mediaId,
        title = m.title?.toString().orEmpty(),
        artist = m.artist?.toString(),
        album = m.albumTitle?.toString(),
        albumId = x?.getString("albumId"),
        artistId = x?.getString("artistId"),
        coverArt = x?.getString("coverArt"),
        duration = x?.getInt("duration"),
        genre = m.genre?.toString(),
    )
}
