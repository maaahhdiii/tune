package app.tune.music.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.ServerStatus
import app.tune.music.data.api.Playlist
import app.tune.music.data.api.Song
import app.tune.music.data.api.StructuredLyrics
import app.tune.music.player.EqualizerManager
import app.tune.music.player.PlayerController
import app.tune.music.player.PlayerState
import app.tune.music.ui.common.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface LyricsState {
    data object None : LyricsState
    data object Loading : LyricsState
    data class Ready(val lyrics: StructuredLyrics) : LyricsState
}

/** Playback + song-level actions shared by every screen. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    val player: PlayerController,
    private val repo: MusicRepository,
    val equalizer: EqualizerManager,
    serverStatus: ServerStatus,
    val extras: app.tune.music.data.playlists.PlaylistExtras,
    private val hiddenSongs: app.tune.music.data.library.HiddenSongs,
) : ViewModel() {
    val hidden: StateFlow<Set<String>> = hiddenSongs.ids
    fun setHidden(song: Song, hide: Boolean) = viewModelScope.launch {
        val ok = hiddenSongs.set(song, hide)
        say(when { !ok -> "Couldn't change that, try again"; hide -> "Hidden: it won't play in your lists"; else -> "Song unhidden" })
    }
    val state: StateFlow<PlayerState> = player.state
    val liked: StateFlow<Set<String>> = repo.liked
    val offline: StateFlow<Boolean> = serverStatus.offline
    val reach: StateFlow<app.tune.music.data.Reach> = serverStatus.reach
    val slow: StateFlow<Boolean> = serverStatus.slow

    init {
        hiddenSongs.refresh()
        // music stuck loading on this phone counts as a slow connection
        viewModelScope.launch {
            player.localState.map { it.isBuffering && it.current != null }.distinctUntilChanged()
                .collect { serverStatus.buffering(it) }
        }
    }
    val messages = player.messages.asSharedFlow()

    private val _playlists = MutableStateFlow<List<Playlist>?>(null)
    val playlists = _playlists.asStateFlow()

    /** Set when a share link is ready, so the UI can open the share sheet. */
    private val _shareLink = MutableStateFlow<String?>(null)
    val shareLink = _shareLink.asStateFlow()

    val lyrics: StateFlow<LyricsState> = player.state
        .map { it.current?.id }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            flow {
                if (id == null) { emit(LyricsState.None); return@flow }
                emit(LyricsState.Loading)
                val l = repo.lyrics(id)
                emit(if (l == null || l.line.isEmpty()) LyricsState.None else LyricsState.Ready(l))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LyricsState.None)

    private fun say(msg: String) { player.messages.tryEmit(msg) }

    fun toggleLike(song: Song) {
        val nowLiked = song.id !in liked.value
        viewModelScope.launch {
            runCatching { repo.setLiked(song.id, nowLiked) }
                .onSuccess { r ->
                    say(when (r) {
                        app.tune.music.data.LikeResult.LIKED -> "Added to Liked Songs"
                        app.tune.music.data.LikeResult.UNLIKED -> "Removed from Liked Songs"
                        // Tune can read Spotify but not change it
                        app.tune.music.data.LikeResult.STILL_ON_SPOTIFY -> "It's in your Spotify Liked Songs: remove it in Spotify"
                    })
                }
                .onFailure { say("Couldn't update Liked Songs") }
        }
    }

    fun playNext(song: Song) { player.playNext(song); say("Plays next") }
    fun addToQueue(song: Song) { player.addToQueue(listOf(song)); say("Added to queue") }
    fun addToQueue(songs: List<Song>) { player.addToQueue(songs); say("Added ${songs.size} songs to queue") }
    fun startRadio(song: Song) = player.startRadio(song)

    fun loadPlaylists() {
        viewModelScope.launch {
            runCatching { extras.refresh() }
            // yours, and the collaborative ones others shared (Navidrome also lists others' public playlists)
            _playlists.value = runCatching { repo.playlists() }.getOrDefault(emptyList()).filter { extras.canEdit(it) }
        }
    }

    fun addToPlaylist(playlist: Playlist, songs: List<Song>) {
        viewModelScope.launch {
            runCatching { extras.addSongs(playlist, songs.map { it.id }) }
                .onSuccess { say("Added to ${playlist.name}") }
                .onFailure { say("Couldn't add: ${it.userMessage()}") }
        }
    }

    fun createPlaylistWith(name: String, songs: List<Song>) {
        viewModelScope.launch {
            runCatching { repo.createPlaylist(name, songs.map { it.id }) }
                .onSuccess { say("Created \"$name\"") }
                .onFailure { say("Couldn't create playlist: ${it.userMessage()}") }
        }
    }

    fun share(id: String, description: String) {
        viewModelScope.launch {
            runCatching { repo.share(id, description) }
                .onSuccess { url -> if (url != null) _shareLink.value = url else say("Sharing is turned off on your server") }
                .onFailure { say("Sharing is turned off on your server") }
        }
    }

    fun shareHandled() { _shareLink.value = null }
}
