package app.tune.music.ui.spotify

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.downloads.DownloadState
import app.tune.music.data.downloads.OfflineKeys
import app.tune.music.data.downloads.downloadableSongs
import app.tune.music.data.session.TuneAuth
import app.tune.music.data.tune.LocalSong
import app.tune.music.ui.common.OfflineDownloadButton
import app.tune.music.ui.common.OfflineStatus
import app.tune.music.ui.common.offlineStatusLine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.RemoteImage
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.missing.playlistSourceLabel
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class PageKind(val route: String) { PLAYLIST("playlist"), ALBUM("album"), ARTIST("artist"), LIKED("liked") }

/** States in which a song's availability is still changing on the server (worth refreshing for). */
val CHANGING_STATES = setOf("queued", "searching", "downloading", "awaiting_import", "importing", "scanning")

data class SpotifyPage(
    val kind: PageKind,
    val id: String,
    val title: String,
    val subtitle: String?,
    val image: String?,
    val tracks: List<SpotifyTrack>,
    /** Why some songs are missing from the list (Spotify's refusal, skipped local files…), from the server. */
    val note: String? = null,
    val albums: List<SpotifyAlbum> = emptyList(),
    val localArtistId: String? = null,
    val savedPlaylistId: String? = null,
    /** Artists: whether you follow them (Your Library's Artists). */
    val followed: Boolean = false,
) {
    val playable get() = tracks.count { it.canPlay }
    val downloadable get() = tracks.count { canDownload(it) }
    val meta: String get() = "$playable of ${tracks.size} songs playable"
}

/** Text of the line under a page title, e.g. "Album · 2012" or "Playlist · by Alice". */
fun pageSubtitle(kind: PageKind, parts: List<String?>): String =
    (listOf(when (kind) { PageKind.PLAYLIST -> "Playlist"; PageKind.ALBUM -> "Album"; PageKind.ARTIST -> "Artist"; PageKind.LIKED -> "Playlist" }) +
        parts.filterNotNull().filter { it.isNotBlank() }).joinToString(" · ")

@HiltViewModel
class SpotifyPageViewModel @Inject constructor(
    private val server: TuneServerRepository,
    private val downloads: DownloadRepository,
    val player: PlayerController,
    tuneAuth: TuneAuth,
    handle: SavedStateHandle,
) : ViewModel() {
    val kind: PageKind = PageKind.entries.first { it.route == handle.get<String>("kind") }
    val id: String = checkNotNull(handle["spotifyId"])
    val admin: StateFlow<Boolean?> = tuneAuth.admin
    private val _state = MutableStateFlow<Loadable<SpotifyPage>>(Loadable.Loading)
    val state: StateFlow<Loadable<SpotifyPage>> = _state.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    /** Key of this page among the phone's downloads (artists can't be downloaded, like on Spotify). */
    val offlineKey: String? = when (kind) {
        PageKind.PLAYLIST -> OfflineKeys.spotify("playlist", id)
        PageKind.ALBUM -> OfflineKeys.spotify("album", id)
        PageKind.LIKED -> OfflineKeys.spotify("liked", "me")
        PageKind.ARTIST -> null
    }
    val downloadState: StateFlow<DownloadState?> = downloads.state.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun waitingForWifi() = downloads.waitingForWifi()

    /** Keeps the page's songs on the phone; songs not on the server yet follow when they get there. */
    fun download(p: SpotifyPage) = viewModelScope.launch {
        val key = offlineKey ?: return@launch
        val songs = p.tracks.downloadableSongs()
        downloads.downloadCollection(key, p.title, p.subtitle, p.image, songs)
        val later = p.tracks.size - songs.size
        player.messages.tryEmit(when {
            songs.isEmpty() -> "Saved for offline. Songs download as they reach your server."
            later > 0 -> "Downloading ${songs.size} songs. $later more when they reach your server."
            else -> "Downloading ${songs.size} songs"
        })
    }

    fun removeDownload() = viewModelScope.launch {
        offlineKey?.let { downloads.removeCollection(it) }
        player.messages.tryEmit("Removed from downloads")
    }

    init {
        load()
        // While songs here are being acquired, keep their state current (stops when the screen closes).
        viewModelScope.launch {
            while (isActive) {
                delay(10_000)
                val p = (_state.value as? Loadable.Ready)?.data ?: continue
                if (p.tracks.any { it.state in CHANGING_STATES }) load()
            }
        }
    }

    fun load() = viewModelScope.launch {
        if (_state.value !is Loadable.Ready) _state.value = Loadable.Loading
        try {
            val page = fetch()
            _state.value = Loadable.Ready(page)
            // a downloaded page follows its source: new songs download, removed ones are deleted
            offlineKey?.let { downloads.sync(it, page.tracks.downloadableSongs(), page.title, page.subtitle, page.image) }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val offline = if (_state.value is Loadable.Ready) null else offlinePage()
            when {
                offline != null -> _state.value = Loadable.Ready(offline)
                _state.value is Loadable.Ready -> player.messages.tryEmit(e.userMessage())
                else -> _state.value = Loadable.Error(e.userMessage())
            }
        }
    }

    /** The downloaded songs of this page, when the server can't be reached. */
    private suspend fun offlinePage(): SpotifyPage? {
        val (c, songs) = offlineKey?.let { downloads.offlineSongs(it) } ?: return null
        val tracks = songs.map { s ->
            SpotifyTrack(spotifyId = "local:" + s.id, title = s.title, artists = listOfNotNull(s.artist), album = s.album,
                durationMs = s.duration?.let { it * 1000 }, status = "matched", playable = true, state = "in_library",
                local = LocalSong(s.id, s.title, s.artist, s.album, s.albumId, s.artistId, s.coverArt, s.duration, s.track, s.year))
        }
        return SpotifyPage(kind, id, c.name, c.subtitle, c.coverArt, tracks,
            note = "You're offline. Showing the songs downloaded to this phone.")
    }

    private suspend fun fetch(): SpotifyPage = when (kind) {
        PageKind.PLAYLIST -> server.playlist(id).let { p ->
            SpotifyPage(kind, id, p.name, pageSubtitle(kind, listOf(p.owner?.let { "by $it" }, playlistSourceLabel(p).takeIf { p.source != "library" && p.source != "catalog" })),
                p.image, p.tracks, note = p.contentsReason, savedPlaylistId = p.importedPlaylistId)
        }
        PageKind.ALBUM -> server.album(id).let { a ->
            val known = if (a.totalTracks != null && a.knownTracks < a.totalTracks)
                "Tune could only load ${a.knownTracks} of this album's ${a.totalTracks} songs from Spotify." else null
            SpotifyPage(kind, id, a.name, pageSubtitle(kind, listOf(a.artists.joinToString(", "), a.releaseDate ?: a.year)),
                a.image, a.tracks, note = known)
        }
        PageKind.ARTIST -> server.artist(id).let { a ->
            SpotifyPage(kind, id, a.name, pageSubtitle(kind, listOf(a.genres.take(2).joinToString(", ").ifEmpty { null })),
                a.image, a.tracks, albums = a.albums, localArtistId = a.local?.id, followed = a.followed)
        }
        PageKind.LIKED -> server.liked().let { l ->
            SpotifyPage(kind, id, "Liked Songs", pageSubtitle(kind, listOf("${l.total} songs")), null, l.items)
        }
    }

    /** Plays the playable songs of the page, starting at [start] when given. */
    fun play(p: SpotifyPage, start: SpotifyTrack? = null, shuffle: Boolean = false) {
        val playable = p.tracks.filter { it.canPlay }
        if (playable.isEmpty()) { player.messages.tryEmit("None of these songs are on your server yet"); return }
        val index = start?.let { s -> playable.indexOfFirst { it.spotifyId == s.spotifyId } }?.coerceAtLeast(0) ?: 0
        player.play(playable.map { it.local!!.toSong() }, index, shuffle = shuffle, contextName = p.title, contextId = "sp:${kind.route}:$id")
    }

    /** Follow or unfollow this artist (kept on the server, so the PC shows it too). */
    fun setFollowed(p: SpotifyPage, on: Boolean) = viewModelScope.launch {
        _state.value = Loadable.Ready(p.copy(followed = on))
        try {
            server.api.follow(p.id, app.tune.music.data.tune.FollowBody(on))
            player.messages.tryEmit(if (on) "Following ${p.title}" else "Unfollowed ${p.title}")
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            _state.value = Loadable.Ready(p.copy(followed = !on))
            player.messages.tryEmit(e.userMessage())
        }
    }

    /** Saves the playable songs as a playlist on the server (for other Subsonic apps). */
    fun saveToServer() = viewModelScope.launch {
        _saving.value = true
        try { val r = server.importPlaylist(id); player.messages.tryEmit("Saved ${r.matched} of ${r.total} songs as a server playlist"); load() }
        catch (e: CancellationException) { throw e } catch (e: Exception) { player.messages.tryEmit(e.userMessage()) }
        _saving.value = false
    }
}

private fun tileColor(id: String) = TuneColors.Tiles[kotlin.math.abs(id.hashCode()) % TuneColors.Tiles.size]

@Composable
fun SpotifyPageScreen(vm: SpotifyPageViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> Column(Modifier.fillMaxSize()) { BackBar(); LoadingBox() }
        is Loadable.Error -> Column(Modifier.fillMaxSize()) { BackBar(); MessageBox("Couldn't load this page", s.message, action = "Try again" to { vm.load() }) }
        is Loadable.Ready -> PageContent(s.data, vm)
    }
}

@Composable
private fun BackBar() {
    val nav = LocalAppNav.current
    IconButton(onClick = { nav.back() }, modifier = Modifier.statusBarsPadding().padding(4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
}

@Composable
private fun PageContent(p: SpotifyPage, vm: SpotifyPageViewModel) {
    val nav = LocalAppNav.current
    val actions: TrackActionsViewModel = hiltViewModel()
    val admin by vm.admin.collectAsStateWithLifecycle()
    val busy by actions.busy.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    var sheetFor by remember { mutableStateOf<SpotifyTrack?>(null) }
    var songSheet by remember { mutableStateOf<app.tune.music.data.api.Song?>(null) }
    var menu by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(app.tune.music.ui.collection.SongSort.CUSTOM) }
    var sortMenu by remember { mutableStateOf(false) }
    val contextId = "sp:${vm.kind.route}:${vm.id}"
    val playingHere = player.contextId == contextId
    val tracks = remember(p, showAll, query, sort) {
        if (p.kind == PageKind.ARTIST) (if (showAll) p.tracks else p.tracks.take(10)) else filterTracks(p.tracks, query, sort)
    }
    val ordered = query.isBlank() && sort == app.tune.music.ui.collection.SongSort.CUSTOM
    val dl by vm.downloadState.collectAsStateWithLifecycle()
    val kept = vm.offlineKey != null && dl?.isKept(vm.offlineKey) == true
    val pageSongIds = p.tracks.mapNotNull { t -> t.local?.id?.takeIf { t.canPlay } }
    val progress = dl?.progress(pageSongIds)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tileColor(p.id), TuneColors.Background))).statusBarsPadding()) {
                IconButton(onClick = { nav.back() }, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        p.kind == PageKind.LIKED -> Box(Modifier.size(220.dp).shadow(20.dp).clip(RoundedCornerShape(6.dp))
                            .background(Brush.linearGradient(listOf(TuneColors.Accent, Color(0xFF5B2A86)))), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Favorite, null, Modifier.size(84.dp))
                        }
                        p.kind == PageKind.ARTIST -> RemoteImage(p.image, Modifier.size(200.dp).shadow(20.dp, CircleShape), shape = CircleShape,
                            placeholder = Icons.Rounded.Person)
                        else -> RemoteImage(p.image, Modifier.size(220.dp).shadow(20.dp, RoundedCornerShape(6.dp)), shape = RoundedCornerShape(6.dp),
                            placeholder = Icons.Rounded.Album)
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 20.dp)) {
                    Text(p.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    p.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, modifier = Modifier.padding(top = 4.dp)) }
                    Text(p.meta, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        item {
          Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (vm.offlineKey != null) {
                    // Spotify's download button: songs on the server go to the phone; an admin's tap also fetches
                    // the missing ones to the server (Soulseek, then YouTube), and they follow when they get there.
                    OfflineDownloadButton(kept = kept, progress = progress, what = if (p.kind == PageKind.ALBUM) "album" else "playlist",
                        enabled = p.tracks.isNotEmpty(),
                        onDownload = {
                            vm.download(p)
                            if (admin == true && p.downloadable > 0) {
                                val (kind, id) = if (p.kind == PageKind.LIKED) "liked" to null else p.kind.route to p.id
                                actions.download(kind, id) { vm.load() }
                            }
                        },
                        onRemove = { vm.removeDownload() })
                }
                if (p.kind == PageKind.ARTIST) {
                    // Spotify's outlined Follow / Following button
                    OutlinedButton(onClick = { vm.setFollowed(p, !p.followed) }, contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.padding(start = 8.dp)) {
                        Text(if (p.followed) "Following" else "Follow", style = MaterialTheme.typography.labelLarge, color = TuneColors.Text)
                    }
                }
                if (p.kind != PageKind.LIKED) {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = TuneColors.TextMuted) }
                    if (menu) app.tune.music.ui.library.LibraryItemSheet(app.tune.music.data.playlists.LibraryKeys.spotify(vm.kind.route, vm.id), p.title,
                        onDismiss = { menu = false }) {
                        if (p.kind == PageKind.PLAYLIST && p.playable > 0 && !saving) {
                            app.tune.music.ui.player.SheetAction(Icons.Rounded.CloudDownload,
                                if (p.savedPlaylistId != null) "Update server playlist" else "Save as server playlist") { menu = false; vm.saveToServer() }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.play(p, shuffle = true) }, enabled = p.playable > 0) {
                    Icon(Icons.Rounded.Shuffle, "Shuffle play", tint = if (p.playable > 0) TuneColors.TextMuted else TuneColors.TextFaint, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(8.dp))
                CircleIcon(if (playingHere && player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", 56.dp,
                    if (p.playable > 0) TuneColors.Accent else TuneColors.SurfaceHighest, TuneColors.Background,
                    onClick = { if (playingHere) vm.player.togglePlay() else vm.play(p) }, modifier = Modifier.padding(end = 8.dp))
            }
            // the server's extras go on their own row, so Shuffle and Play always fit next to Follow
            val getMissing = vm.offlineKey == null && admin == true && p.downloadable > 0
            val onServer = p.kind == PageKind.ARTIST && p.localArtistId != null
            if (getMissing || onServer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (getMissing) {
                        // an artist: get the missing songs onto the server
                        OutlinedButton(onClick = { actions.download("artist", p.id) { vm.load() } }, enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Icon(Icons.Rounded.CloudDownload, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp))
                            Text("Get ${p.downloadable} missing", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                    if (onServer) {
                        TextButton(onClick = { nav.artist(p.localArtistId!!) }) { Text("On your server", maxLines = 1) }
                    }
                }
            }
          }
        }
        if (kept && progress != null) item {
            OfflineStatus(offlineStatusLine(progress, progress.done < progress.total && vm.waitingForWifi(),
                notOnServer = p.tracks.count { !it.canPlay }))
        }
        p.note?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) } }
        if (p.kind == PageKind.ARTIST && p.tracks.isNotEmpty()) item { SectionHeader("Songs") }
        if (p.kind != PageKind.ARTIST && p.tracks.size > 1) item {
            app.tune.music.ui.collection.FindAndSort(query, { query = it }, finding, { finding = it; if (!it) query = "" }, sort, sortMenu,
                { sortMenu = it }, { sort = it }, customLabel = if (p.kind == PageKind.ALBUM) "Album order" else "Custom order")
        }
        if (p.tracks.isEmpty()) item {
            Text(if (p.kind == PageKind.PLAYLIST) "Tune has no songs for this playlist." else "No songs here yet.",
                color = TuneColors.TextMuted, modifier = Modifier.padding(16.dp))
        }
        itemsIndexed(tracks, key = { i, t -> "$i-${t.spotifyId}" }) { i, t ->
            TrackRow(t, number = if (p.kind == PageKind.ALBUM) t.trackNumber ?: (i + 1) else null,
                isCurrent = t.local?.id != null && player.current?.id == t.local.id, showCover = p.kind != PageKind.ALBUM,
                downloaded = t.local?.id?.let { dl?.isDone(it) } == true,
                onLongClick = t.local?.takeIf { t.canPlay }?.let { l -> { songSheet = l.toSong() } }) {
                if (t.canPlay) vm.play(if (ordered) p else p.copy(tracks = tracks), t) else sheetFor = t
            }
        }
        if (p.kind == PageKind.ARTIST && p.tracks.size > 10) item {
            TextButton(onClick = { showAll = !showAll }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(if (showAll) "Show less" else "Show all ${p.tracks.size} songs")
            }
        }
        if (p.albums.isNotEmpty()) {
            item { SectionHeader("Albums") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(p.albums, key = { it.spotifyId }) { a -> AlbumCard(a) { nav.spotifyAlbum(a.spotifyId) } }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }

    songSheet?.let { s -> app.tune.music.ui.player.SongActionsSheet(s, onDismiss = { songSheet = null }) }
    sheetFor?.let { t ->
        TrackStatusSheet(t, actions, onDismiss = { sheetFor = null }, onChanged = { vm.load() },
            onAlbum = if (p.kind == PageKind.ALBUM) null else nav::spotifyAlbum,
            onArtist = if (p.kind == PageKind.ARTIST) null else nav::spotifyArtist)
    }
}

/** Square album card for carousels, with how much of it is playable. */
@Composable
fun AlbumCard(a: SpotifyAlbum, size: androidx.compose.ui.unit.Dp = 148.dp, onClick: () -> Unit) {
    Column(Modifier.width(size).clickable(onClick = onClick)) {
        RemoteImage(a.image, Modifier.size(size), placeholder = Icons.Rounded.Album)
        Text(a.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(albumCardLine(a), style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** "Artist · 3/12 playable", or "Artist · 2020" for an album that isn't on the server. */
fun albumCardLine(a: SpotifyAlbum): String {
    val avail = when {
        a.playableTracks > 0 && a.playableTracks >= (a.totalTracks ?: a.knownTracks) -> "On your server"
        a.playableTracks > 0 -> "${a.playableTracks}/${a.totalTracks ?: a.knownTracks} playable"
        else -> a.year ?: "Not on your server"
    }
    return listOf(a.artists.firstOrNull() ?: "", avail).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
fun ArtistCard(name: String, image: String?, line: String?, size: androidx.compose.ui.unit.Dp = 132.dp, onClick: () -> Unit) {
    Column(Modifier.width(size).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        RemoteImage(image, Modifier.size(size), shape = CircleShape, placeholder = Icons.Rounded.Person)
        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 1) }
    }
}

@Composable
fun PlaylistCard(name: String, image: String?, line: String?, icon: ImageVector = Icons.Rounded.Album, size: androidx.compose.ui.unit.Dp = 148.dp,
                 onClick: () -> Unit) {
    Column(Modifier.width(size).clickable(onClick = onClick)) {
        RemoteImage(image, Modifier.size(size), placeholder = icon)
        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

/** The tracks matching [query], in [sort] order (Spotify's "Find in playlist" and Sort). */
fun filterTracks(tracks: List<SpotifyTrack>, query: String, sort: app.tune.music.ui.collection.SongSort): List<SpotifyTrack> {
    val q = query.trim()
    val hits = if (q.isEmpty()) tracks else tracks.filter {
        it.title.contains(q, true) || it.artistLine.contains(q, true) || it.album.orEmpty().contains(q, true)
    }
    return when (sort) {
        app.tune.music.ui.collection.SongSort.CUSTOM -> hits
        app.tune.music.ui.collection.SongSort.TITLE -> hits.sortedBy { it.title.lowercase() }
        app.tune.music.ui.collection.SongSort.ARTIST -> hits.sortedWith(compareBy({ it.artistLine.lowercase() }, { it.title.lowercase() }))
        app.tune.music.ui.collection.SongSort.ALBUM -> hits.sortedBy { it.album.orEmpty().lowercase() }
        app.tune.music.ui.collection.SongSort.DURATION -> hits.sortedBy { it.durationMs ?: 0 }
    }
}
