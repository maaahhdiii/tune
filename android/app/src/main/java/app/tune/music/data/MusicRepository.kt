package app.tune.music.data

import app.tune.music.data.api.Album
import app.tune.music.data.api.Artist
import app.tune.music.data.api.Genre
import app.tune.music.data.api.LyricLine
import app.tune.music.data.api.Playlist
import app.tune.music.data.api.SearchResult
import app.tune.music.data.api.Song
import app.tune.music.data.api.Starred
import app.tune.music.data.api.StructuredLyrics
import app.tune.music.data.api.SubsonicApi
import app.tune.music.data.api.SubsonicException
import app.tune.music.data.api.unwrap
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** What tapping the like button did. */
enum class LikeResult { LIKED, UNLIKED, STILL_ON_SPOTIFY }

@Singleton
class MusicRepository @Inject constructor(
    private val api: SubsonicApi,
    private val tuneApi: app.tune.music.data.tune.TuneServerApi,
) {

    // Liked = starred on your server, or in your Spotify Liked Songs (Tune reads Spotify, it can't change it).
    private val stars = MutableStateFlow<Set<String>>(emptySet())
    private val spotifyLiked = MutableStateFlow<Set<String>>(emptySet())
    private val _liked = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of liked songs (starred, or in Spotify Liked Songs) and starred albums, kept in sync optimistically. */
    val liked: StateFlow<Set<String>> = _liked.asStateFlow()

    private fun publish() { _liked.value = stars.value + spotifyLiked.value }

    private fun remember(songs: List<Song>) {
        val ids = songs.filter { it.starred != null }.map { it.id }
        if (ids.isNotEmpty()) { stars.update { it + ids }; publish() }
    }

    /** Reloads which songs are in your Spotify Liked Songs (best effort: without Spotify, only stars count). */
    suspend fun refreshSpotifyLiked() {
        runCatching { tuneApi.likedIds().ids }.onSuccess { spotifyLiked.value = it.toSet(); publish() }
    }

    suspend fun ping() { api.ping().unwrap() }

    suspend fun albumList(type: String, size: Int = 20, genre: String? = null): List<Album> =
        api.albumList(type, size, genre = genre).unwrap().albumList2?.album.orEmpty()

    suspend fun album(id: String): Album =
        (api.album(id).unwrap().album ?: throw SubsonicException("Album not found", 70)).also { remember(it.song) }

    suspend fun artist(id: String): Artist =
        api.artist(id).unwrap().artist ?: throw SubsonicException("Artist not found", 70)

    suspend fun artists(): List<Artist> =
        api.artists().unwrap().artists?.index.orEmpty().flatMap { it.artist }

    suspend fun playlists(): List<Playlist> = api.playlists().unwrap().playlists?.playlist.orEmpty()

    suspend fun playlist(id: String): Playlist =
        (api.playlist(id).unwrap().playlist ?: throw SubsonicException("Playlist not found", 70))
            .also { remember(it.entry) }

    suspend fun search(query: String): SearchResult =
        (api.search(query).unwrap().searchResult3 ?: SearchResult()).also { remember(it.song) }

    /** Next page of songs for [query] (artists/albums only come with the first page). */
    suspend fun searchSongs(query: String, offset: Int, count: Int = 25): List<Song> =
        (api.search(query, artistCount = 0, albumCount = 0, songCount = count, songOffset = offset).unwrap()
            .searchResult3?.song.orEmpty()).also { remember(it) }

    suspend fun starred(): Starred {
        val s = api.starred().unwrap().starred2 ?: Starred()
        stars.value = (s.song.map { it.id } + s.album.map { it.id }).toSet()
        publish()
        return s
    }

    suspend fun genres(): List<Genre> =
        api.genres().unwrap().genres?.genre.orEmpty().sortedByDescending { it.songCount }

    suspend fun randomSongs(size: Int = 50, genre: String? = null): List<Song> =
        api.randomSongs(size, genre).unwrap().randomSongs?.song.orEmpty().also { remember(it) }

    /**
     * Songs similar to [song]. Uses the server's similar-songs data (Last.fm, if Navidrome has it),
     * otherwise mixes songs by the same artist with songs from the same genre.
     */
    /** Songs like [id] (Navidrome / Last.fm); empty when there are none. */
    suspend fun similarSongs(id: String, count: Int): List<Song> =
        runCatching { api.similarSongs(id, count).unwrap().similarSongs?.song.orEmpty() }.getOrDefault(emptyList())

    suspend fun radioFor(song: Song): List<Song> {
        val similar = runCatching { api.similarSongs(song.id, 60).unwrap().similarSongs?.song.orEmpty() }.getOrDefault(emptyList())
        val result = if (similar.size >= 10) similar else coroutineScope {
            val byArtist = async {
                song.artistId?.let { id -> runCatching {
                    artist(id).album.shuffled().take(4).flatMap { album(it.id).song }
                }.getOrNull() }.orEmpty()
            }
            val byGenre = async { song.genre?.let { runCatching { randomSongs(40, it) }.getOrNull() }.orEmpty() }
            (similar + byArtist.await().shuffled().take(20) + byGenre.await()).distinctBy { it.id }.shuffled()
        }
        return (listOf(song) + result.filter { it.id != song.id }).take(60).also { remember(it) }
    }

    suspend fun createPlaylist(name: String, songIds: List<String> = emptyList()): Playlist? =
        api.createPlaylist(name = name, songIds = songIds).unwrap().playlist

    suspend fun addToPlaylist(playlistId: String, songIds: List<String>) {
        api.updatePlaylist(playlistId, add = songIds).unwrap()
    }

    suspend fun removeFromPlaylist(playlistId: String, index: Int) {
        api.updatePlaylist(playlistId, removeIndexes = listOf(index)).unwrap()
    }

    /** Replaces the playlist's songs in the given order. */
    suspend fun reorderPlaylist(playlistId: String, songIds: List<String>) {
        api.createPlaylist(playlistId = playlistId, songIds = songIds).unwrap()
    }

    suspend fun editPlaylist(playlistId: String, name: String, comment: String) {
        api.updatePlaylist(playlistId, name = name, comment = comment).unwrap()
    }

    suspend fun deletePlaylist(id: String) { api.deletePlaylist(id).unwrap() }

    suspend fun setPlaylistPublic(playlistId: String, public: Boolean) {
        api.updatePlaylist(playlistId, public = public).unwrap()
    }

    /** Removes several songs at once (positions in the playlist). */
    suspend fun removeFromPlaylist(playlistId: String, indexes: Collection<Int>) {
        if (indexes.isNotEmpty()) api.updatePlaylist(playlistId, removeIndexes = indexes.distinct().sortedDescending()).unwrap()
    }

    suspend fun share(id: String, description: String?): String? =
        api.createShare(id, description).unwrap().shares?.share?.firstOrNull()?.url

    suspend fun user(username: String) = api.user(username).unwrap().user

    suspend fun song(id: String): Song? = runCatching { api.song(id).unwrap().song }.getOrNull()

    suspend fun setLiked(songId: String, liked: Boolean): LikeResult {
        setStar(liked, id = songId)
        return when {
            liked -> LikeResult.LIKED
            songId in spotifyLiked.value -> LikeResult.STILL_ON_SPOTIFY
            else -> LikeResult.UNLIKED
        }
    }

    suspend fun setAlbumLiked(albumId: String, liked: Boolean) = setStar(liked, albumId = albumId)

    private suspend fun setStar(liked: Boolean, id: String? = null, albumId: String? = null) {
        val key = id ?: albumId ?: return
        stars.update { if (liked) it + key else it - key }
        publish()
        try {
            if (liked) api.star(id, albumId).unwrap() else api.unstar(id, albumId).unwrap()
        } catch (e: Exception) {
            stars.update { if (liked) it - key else it + key }
            publish()
            throw e
        }
    }

    suspend fun scrobble(id: String, submission: Boolean) {
        api.scrobble(id, submission).unwrap()
    }

    /**
     * The song's lyrics: sync-api gives the file's own, else LRCLIB's (it looks them up and keeps them).
     * An older server without that endpoint: Navidrome's OpenSubsonic lyrics. Null when there are none.
     */
    suspend fun lyrics(songId: String): StructuredLyrics? {
        val fromServer = try { tuneApi.lyrics(songId) } catch (e: Exception) { null }
        if (fromServer != null) return when {
            fromServer.line.isNotEmpty() -> fromServer
            fromServer.instrumental -> fromServer.copy(line = listOf(LyricLine(value = "♪ This song is instrumental ♪")))
            else -> null
        }
        return navidromeLyrics(songId)
    }

    private suspend fun navidromeLyrics(songId: String): StructuredLyrics? = try {
        val list = api.lyrics(songId).unwrap().lyricsList?.structuredLyrics.orEmpty()
        list.firstOrNull { it.synced } ?: list.firstOrNull()
    } catch (e: Exception) {
        null
    }
}
