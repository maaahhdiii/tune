package app.tune.music.ui.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.downloads.DownloadState
import app.tune.music.ui.common.OfflineDownloadButton
import app.tune.music.ui.common.OfflineStatus
import app.tune.music.ui.common.offlineStatusLine
import app.tune.music.data.local.HistoryDao
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.SongRow
import app.tune.music.ui.common.formatTotal
import app.tune.music.ui.common.rememberCoverColor
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.player.AddToPlaylistSheet
import app.tune.music.ui.player.NamePlaylistDialog
import app.tune.music.ui.player.PlayerViewModel
import app.tune.music.ui.player.PlaylistContext
import app.tune.music.ui.player.ShareEffect
import app.tune.music.ui.player.SheetAction
import app.tune.music.ui.player.SongActionsSheet
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class CollectionKind { ALBUM, PLAYLIST, LIKED, MIX, DOWNLOADED }

data class CollectionUi(
    val kind: CollectionKind,
    val id: String,
    val title: String,
    val description: String?,
    val owner: String?,
    val ownerId: String?,
    val meta: String,
    val coverArt: String?,
    val songs: List<Song>,
    /** Gradient tile instead of cover art (Liked Songs, mixes, downloads). */
    val tile: Color? = null,
    /** A mix's covers and artists, for its Spotify-style cover. */
    val preview: MixPreview? = null,
    /** Navidrome's playlist (kind PLAYLIST), for owner, public and collaborative. */
    val playlist: app.tune.music.data.api.Playlist? = null,
) {
    val key get() = "$kind:$id"
    val downloadable get() = kind == CollectionKind.ALBUM || kind == CollectionKind.PLAYLIST || kind == CollectionKind.LIKED
}

/** Built-in mixes, generated from the library and listening history. */
object Mixes {
    fun title(id: String) = when {
        id.startsWith("daily:") -> "Daily Mix ${id.removePrefix("daily:")}"
        id.startsWith("genre:") -> "${id.removePrefix("genre:")} Mix"
        id == "liked" -> "Liked Mix"
        id == "repeat" -> "On Repeat"
        id == "discover" -> "Discover Weekly"
        id == "radar" -> "Release Radar"
        id == "recent" -> "Recently Played"
        else -> "Mix"
    }
    fun description(id: String) = when {
        id.startsWith("genre:") -> "A fresh shuffle of ${id.removePrefix("genre:")} from your library."
        id == "liked" -> "Songs you've liked, reshuffled."
        id == "repeat" -> "The songs you've played most this month."
        id == "discover" -> "Your weekly mixtape of songs you haven't played yet. New every Monday."
        id == "radar" -> "The newest music on your server. New every Friday."
        id == "recent" -> "What you've been listening to."
        else -> null
    }
    fun color(id: String) = TuneColors.Tiles[kotlin.math.abs(id.hashCode()) % TuneColors.Tiles.size]
}

@HiltViewModel
class CollectionViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val repo: MusicRepository,
    private val downloads: DownloadRepository,
    private val history: HistoryDao,
    val player: PlayerController,
    sessions: app.tune.music.data.session.SessionManager,
    private val dailyMixes: app.tune.music.data.mixes.DailyMixes,
    val extras: app.tune.music.data.playlists.PlaylistExtras,
) : LoadViewModel<CollectionUi>() {
    val username: String = sessions.active?.username.orEmpty()
    private val albumId: String? = saved["albumId"]
    private val playlistId: String? = saved["playlistId"]
    private val mixId: String? = saved["mixId"]
    private val isDownloads: Boolean = saved.get<Boolean>("downloads") == true
    private val kind = when {
        albumId != null -> CollectionKind.ALBUM
        playlistId != null -> CollectionKind.PLAYLIST
        mixId != null -> CollectionKind.MIX
        isDownloads -> CollectionKind.DOWNLOADED
        else -> CollectionKind.LIKED
    }
    private val id: String = albumId ?: playlistId ?: mixId ?: if (isDownloads) "downloads" else "liked"
    val liked = repo.liked
    val downloadState = downloads.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init { load() }

    override suspend fun fetch(): CollectionUi = fetchUi().also { ui ->
        // a downloaded album/playlist follows its source: new songs download, removed ones are deleted
        if (ui.downloadable) downloads.sync(ui.key, ui.songs, ui.title)
    }

    fun waitingForWifi() = downloads.waitingForWifi()

    private suspend fun fetchUi(): CollectionUi = when (kind) {
        CollectionKind.ALBUM -> repo.album(id).let { a ->
            CollectionUi(kind, a.id, a.name, null, a.artist, a.artistId,
                listOfNotNull("Album", a.year?.toString(), songCount(a.song.size),
                    formatTotal(a.duration ?: a.song.sumOf { it.duration ?: 0 })).joinToString(" • "),
                a.coverArt, a.song.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 })))
        }
        CollectionKind.PLAYLIST -> {
            runCatching { extras.refresh() }
            repo.playlist(id).let { p ->
                val collab = extras.isCollaborative(p.id)
                CollectionUi(kind, p.id, p.name, p.comment?.takeIf { it.isNotBlank() && it != "Imported from Spotify by Tune" }, p.owner, null,
                    listOfNotNull(if (collab) "Collaborative" else null, songCount(p.entry.size),
                        formatTotal(p.duration ?: p.entry.sumOf { it.duration ?: 0 })).joinToString(" • "),
                    extras.cover(p), p.entry, playlist = p)
            }
        }
        CollectionKind.LIKED -> repo.starred().song.let { songs ->
            CollectionUi(kind, "liked", "Liked Songs", null, null, null, songCount(songs.size), null, songs.reversed(),
                tile = TuneColors.Tiles[2])
        }
        CollectionKind.MIX -> mixSongs(id).let { songs ->
            val preview = MixPreview.of(id, songs)
            val seconds = songs.sumOf { it.duration ?: 0 }
            val about = if (id == "discover" || id == "radar") Mixes.description(id) else mixArtistLine(preview.artists) ?: Mixes.description(id)
            CollectionUi(kind, id, Mixes.title(id), about, null, null,
                if (seconds > 0) "${songCount(songs.size)} • ${formatTotal(seconds)}" else songCount(songs.size),
                null, songs, tile = Mixes.color(id), preview = preview)
        }
        CollectionKind.DOWNLOADED -> downloads.downloadedSongs().let { songs ->
            CollectionUi(kind, "downloads", "Downloaded", "Plays without a connection.", null, null,
                songCount(songs.size), null, songs, tile = TuneColors.Tiles[3])
        }
    }

    private suspend fun mixSongs(mix: String): List<Song> = when {
        // the made-for-you mixes: the same songs all day (or all week), like Spotify's
        mix.startsWith("daily:") || mix == "discover" || mix == "radar" || mix == "repeat" ->
            dailyMixes.mix(mix)?.songs.orEmpty()
        mix.startsWith("genre:") -> dailyMixes.genreMix(mix.removePrefix("genre:"))
        mix == "liked" -> repo.starred().song.shuffled().take(60)
        mix == "repeat" -> history.onRepeat(System.currentTimeMillis() - 30L * 86_400_000, 50)
            .map { Song(id = it.key, title = it.label, artist = it.sub, coverArt = it.coverArt) }
        mix == "recent" -> mutableListOf<Song>().also { out ->
            history.recent(200).first().distinctBy { it.songId }.take(50)
                .forEach { out += Song(id = it.songId, title = it.title, artist = it.artist, artistId = it.artistId,
                    album = it.album, albumId = it.albumId, coverArt = it.coverArt, genre = it.genre) }
        }
        else -> repo.randomSongs(50)
    }

    fun toggleAlbumLike(albumId: String, liked: Boolean) {
        viewModelScope.launch { runCatching { repo.setAlbumLiked(albumId, liked) } }
    }

    fun toggleDownload(ui: CollectionUi, downloaded: Boolean) {
        viewModelScope.launch {
            if (downloaded) { downloads.removeCollection(ui.key); player.messages.tryEmit("Removed from downloads") }
            else {
                downloads.downloadCollection(ui.key, ui.title, ui.owner ?: ui.meta, ui.coverArt, ui.songs)
                player.messages.tryEmit("Downloading ${ui.songs.size} songs")
            }
        }
    }

    private fun ready() = (state.value as? app.tune.music.ui.common.Loadable.Ready)?.data
    fun removeFromPlaylist(index: Int) = playlistOp("Removed from playlist") {
        val ui = ready() ?: return@playlistOp
        val p = ui.playlist ?: return@playlistOp
        extras.removeSongs(p, listOf(index to ui.songs[index].id))
    }
    fun setPublic(on: Boolean) = playlistOp(if (on) "Other Tune users can see this playlist now" else "Only you can see this playlist now") {
        repo.setPlaylistPublic(id, on)
    }
    fun setCollaborative(on: Boolean) = playlistOp(if (on) "Other Tune users can now add and remove songs" else "Only you can change this playlist now") {
        extras.setCollaborative(id, on)
    }
    fun duplicate(open: (String) -> Unit) = viewModelScope.launch {
        runCatching { extras.duplicate(id) }
            .onSuccess { nid -> if (nid != null) { player.messages.tryEmit("Playlist duplicated"); open(nid) } else player.messages.tryEmit("Couldn't duplicate the playlist") }
            .onFailure { player.messages.tryEmit("Couldn't duplicate: ${it.userMessage()}") }
    }
    fun saveEdits(e: PlaylistEdits) = playlistOp("Playlist saved") {
        val ui = ready() ?: return@playlistOp
        if (e.name != ui.title || e.description != ui.description.orEmpty()) repo.editPlaylist(id, e.name, e.description)
        e.songIds?.let { ids ->
            if (ids.isEmpty()) repo.removeFromPlaylist(id, ui.songs.indices.toList()) else repo.reorderPlaylist(id, ids)
        }
        when (val c = e.cover) {
            is CoverChange.New -> extras.setCover(id, c.jpeg)
            CoverChange.Remove -> extras.removeCover(id)
            null -> Unit
        }
    }
    fun say(message: String) { player.messages.tryEmit(message) }
    fun movePlaylistItem(from: Int, to: Int) = playlistOp("Playlist order saved") {
        val songs = (state.value as? app.tune.music.ui.common.Loadable.Ready)?.data?.songs ?: return@playlistOp
        repo.reorderPlaylist(id, app.tune.music.data.PlaylistOrder.move(songs.map { it.id }, from, to))
    }
    fun rename(name: String) = playlistOp("Playlist renamed") {
        repo.editPlaylist(id, name, (state.value as? app.tune.music.ui.common.Loadable.Ready)?.data?.description.orEmpty())
    }
    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        runCatching { repo.deletePlaylist(id) }
            .onSuccess { downloads.removeCollection("PLAYLIST:$id"); player.messages.tryEmit("Playlist deleted"); onDone() }
            .onFailure { player.messages.tryEmit("Couldn't delete: ${it.userMessage()}") }
    }

    private fun playlistOp(ok: String, op: suspend () -> Unit) = viewModelScope.launch {
        runCatching { op() }
            .onSuccess { player.messages.tryEmit(ok); load() }
            .onFailure { player.messages.tryEmit("Couldn't update playlist: ${it.userMessage()}") }
    }
}

@Composable
fun CollectionScreen(vm: CollectionViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LoadableContent(state, onRetry = vm::load) { ui -> CollectionContent(ui, vm) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectionContent(ui: CollectionUi, vm: CollectionViewModel, playerVm: PlayerViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val player by vm.player.state.collectAsStateWithLifecycle()
    val liked by vm.liked.collectAsStateWithLifecycle()
    val dl by vm.downloadState.collectAsStateWithLifecycle()
    var menuFor by remember { mutableStateOf<Pair<Int, Song>?>(null) }
    var showMore by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addAllToPlaylist by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(SongSort.CUSTOM) }
    var sortMenu by remember { mutableStateOf(false) }
    val extrasState by vm.extras.extras.collectAsStateWithLifecycle()
    val p = ui.playlist
    val mine = p != null && vm.extras.isOwner(p)
    val editable = p != null && (mine || p.id in extrasState.collaborative)
    val collab = p != null && p.id in extrasState.collaborative
    // Spotify's "Find in playlist" and sort: rows keep their place in the playlist (for remove / move)
    val shown = remember(ui.songs, query, sort) { filterSongs(ui.songs, query, sort) }
    val ordered = sort == SongSort.CUSTOM && query.isBlank()
    val color by rememberCoverColor(ui.coverArt, fallback = ui.tile ?: TuneColors.SurfaceHighest)
    val playingHere = player.contextId == ui.key
    fun play(start: Int = 0, shuffle: Boolean = false) =
        vm.player.play(ui.songs, start, shuffle, contextName = ui.title, contextId = ui.key)
    fun playShown(at: Int) = if (ordered) play(shown[at].index)
        else vm.player.play(shown.map { it.value }, at, false, contextName = ui.title, contextId = ui.key)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(color, TuneColors.Background)))
                .statusBarsPadding()) {
                IconButton(onClick = { nav.back() }, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (ui.preview != null) {
                        MixArt(ui.id, ui.preview.covers, Modifier.size(240.dp).shadow(20.dp, RoundedCornerShape(4.dp)),
                            titleSize = 30.sp, cornerMark = 26.dp)
                    } else if (ui.tile != null && ui.coverArt == null) {
                        Box(Modifier.size(220.dp).shadow(20.dp).clip(RoundedCornerShape(6.dp))
                            .background(Brush.linearGradient(listOf(TuneColors.Accent, ui.tile))),
                            contentAlignment = Alignment.BottomStart) {
                            when (ui.kind) {
                                CollectionKind.LIKED -> Icon(Icons.Rounded.Favorite, null, Modifier.align(Alignment.Center).size(84.dp))
                                CollectionKind.DOWNLOADED -> Icon(Icons.Rounded.DownloadDone, null, Modifier.align(Alignment.Center).size(84.dp))
                                else -> Text(ui.title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(16.dp))
                            }
                        }
                    } else {
                        CoverImage(ui.coverArt, Modifier.size(220.dp).shadow(20.dp, RoundedCornerShape(6.dp)), sizePx = 700,
                            shape = RoundedCornerShape(6.dp))
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 20.dp)) {
                    // Spotify puts a mix's name on its cover only; the page starts with who's in it
                    if (ui.kind != CollectionKind.MIX) Text(ui.title, style = MaterialTheme.typography.headlineMedium)
                    ui.description?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, maxLines = 3,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                    ui.owner?.let { owner ->
                        Text(owner, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 8.dp).clickable(enabled = ui.ownerId != null) { ui.ownerId?.let(nav::artist) })
                    }
                    if (ui.kind == CollectionKind.MIX) MadeFor(vm.username)
                    Text(ui.meta, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ui.kind == CollectionKind.ALBUM) {
                    val albumLiked = ui.id in liked
                    IconButton(onClick = { vm.toggleAlbumLike(ui.id, !albumLiked) }) {
                        Icon(if (albumLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Like album",
                            tint = if (albumLiked) TuneColors.Accent else TuneColors.TextMuted)
                    }
                }
                if (ui.downloadable && ui.songs.isNotEmpty()) DownloadButton(ui, dl) { downloaded -> vm.toggleDownload(ui, downloaded) }
                if (ui.kind != CollectionKind.DOWNLOADED) {
                    IconButton(onClick = { showMore = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = TuneColors.TextMuted) }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { play(shuffle = true) }) {
                    Icon(Icons.Rounded.Shuffle, "Shuffle play", tint = TuneColors.TextMuted, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(8.dp))
                CircleIcon(if (playingHere && player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    "Play", 56.dp, TuneColors.Accent, TuneColors.Background,
                    onClick = { if (playingHere) vm.player.togglePlay() else play() },
                    modifier = Modifier.padding(end = 8.dp))
            }
        }
        if (ui.songs.size > 1 && ui.kind != CollectionKind.MIX) item {
            FindAndSort(query, { query = it }, finding, { finding = it; if (!it) query = "" }, sort, sortMenu, { sortMenu = it }, { sort = it },
                customLabel = if (ui.kind == CollectionKind.ALBUM) "Album order" else "Custom order")
        }
        if (ui.downloadable && dl?.isKept(ui.key) == true) item {
            val pr = dl!!.progress(ui.songs.map { it.id })
            OfflineStatus(offlineStatusLine(pr, pr.done < pr.total && vm.waitingForWifi()))
        }
        if (ui.songs.isEmpty()) {
            item {
                MessageBox(
                    when (ui.kind) {
                        CollectionKind.LIKED -> "No liked songs yet"
                        CollectionKind.DOWNLOADED -> "Nothing downloaded yet"
                        CollectionKind.MIX -> "This mix needs more listening"
                        else -> "No songs here yet"
                    },
                    when (ui.kind) {
                        CollectionKind.LIKED -> "Tap the heart on any song to save it here."
                        CollectionKind.DOWNLOADED -> "Tap the download button on an album or playlist to keep it on your phone."
                        CollectionKind.MIX -> "Play some music and check back."
                        else -> "Songs appear when they're in your library."
                    },
                    Modifier.height(260.dp), icon = Icons.Rounded.FavoriteBorder,
                )
            }
        }
        itemsIndexed(shown, key = { _, s -> "${s.index}-${s.value.id}" }) { at, row ->
            val (i, song) = row
            SongRow(song, isCurrent = player.current?.id == song.id, onClick = { playShown(at) }, onMore = { menuFor = i to song },
                leadingNumber = if (ui.kind == CollectionKind.ALBUM) song.track ?: (i + 1) else null,
                downloaded = dl?.isDone(song.id) == true)
        }
        if (query.isNotBlank() && shown.isEmpty()) item {
            Text("Nothing in here matches “$query”", color = TuneColors.TextMuted, modifier = Modifier.padding(16.dp))
        }
        if (ui.kind == CollectionKind.ALBUM) item {
            Text(songCount(ui.songs.size), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Start,
                modifier = Modifier.padding(16.dp))
        }
    }

    ShareEffect(playerVm)
    menuFor?.let { (index, song) ->
        SongActionsSheet(song, onDismiss = { menuFor = null },
            inPlaylist = if (ui.kind == CollectionKind.PLAYLIST && editable) PlaylistContext(ui.title, onRemove = { vm.removeFromPlaylist(index) },
                onMoveUp = if (mine && ordered && index > 0) ({ vm.movePlaylistItem(index, index - 1) }) else null,
                onMoveDown = if (mine && ordered && index < ui.songs.size - 1) ({ vm.movePlaylistItem(index, index + 1) }) else null) else null)
    }
    if (addAllToPlaylist) AddToPlaylistSheet(ui.songs, onDismiss = { addAllToPlaylist = false })
    if (renaming) NamePlaylistDialog("Rename playlist", ui.title, onDismiss = { renaming = false }) { vm.rename(it); renaming = false }
    if (editing) EditPlaylistDialog(ui, hasOwnCover = ui.id in extrasState.covers, makeJpeg = { vm.extras.squareJpeg(it) },
        onError = vm::say, onDismiss = { editing = false }) { edits -> editing = false; vm.saveEdits(edits) }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        containerColor = TuneColors.SurfaceHighest,
        title = { Text("Delete \"${ui.title}\"?") },
        text = { Text("This removes the playlist from your server. Songs stay in your library.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete { nav.back() } }) { Text("Delete", color = TuneColors.Error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    @Composable fun ColumnScope.pageActions() {
        SheetAction(Icons.Rounded.Add, "Add to queue") { playerVm.addToQueue(ui.songs); showMore = false }
        SheetAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to other playlist") { addAllToPlaylist = true; showMore = false }
        if (ui.kind == CollectionKind.ALBUM || ui.kind == CollectionKind.PLAYLIST) {
            SheetAction(Icons.Rounded.Share, "Share") { playerVm.share(ui.id, ui.title); showMore = false }
        }
        if (ui.kind == CollectionKind.PLAYLIST) {
            if (mine) {
                SheetAction(Icons.Rounded.Edit, "Edit playlist") { editing = true; showMore = false }
                SheetAction(if (p?.public == true) Icons.Rounded.Lock else Icons.Rounded.Public,
                    if (p?.public == true) "Make private" else "Make public") { vm.setPublic(p?.public != true); showMore = false }
                SheetAction(Icons.Rounded.Group, if (collab) "Make non-collaborative" else "Make collaborative") { vm.setCollaborative(!collab); showMore = false }
            }
            SheetAction(Icons.Rounded.ContentCopy, if (mine) "Duplicate" else "Save a copy") { vm.duplicate { nav.playlist(it) }; showMore = false }
            if (mine) SheetAction(Icons.Rounded.Delete, "Delete playlist", tint = TuneColors.Error) { confirmDelete = true; showMore = false }
        }
    }
    val libraryKey = when (ui.kind) {
        CollectionKind.PLAYLIST -> app.tune.music.data.playlists.LibraryKeys.serverPlaylist(ui.id)
        CollectionKind.ALBUM -> app.tune.music.data.playlists.LibraryKeys.serverAlbum(ui.id)
        else -> null
    }
    if (showMore) {
        if (libraryKey != null) app.tune.music.ui.library.LibraryItemSheet(libraryKey, ui.title, onDismiss = { showMore = false }) {
            pageActions()
        }
        else ModalBottomSheet(onDismissRequest = { showMore = false }, containerColor = TuneColors.SurfaceHigh) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
                Text(ui.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                pageActions()
            }
        }
    }
}

@Composable
private fun DownloadButton(ui: CollectionUi, dl: DownloadState?, onToggle: (Boolean) -> Unit) {
    val downloaded = dl?.isKept(ui.key) == true
    OfflineDownloadButton(kept = downloaded, progress = dl?.progress(ui.songs.map { it.id }),
        what = if (ui.kind == CollectionKind.ALBUM) "album" else "playlist",
        onDownload = { onToggle(false) }, onRemove = { onToggle(true) })
}

fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"

/** Spotify's "(logo) Made for you" line under a mix. */
@Composable
private fun MadeFor(username: String) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(androidx.compose.foundation.shape.CircleShape).background(TuneColors.Accent),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.GraphicEq, null, tint = Color.Black, modifier = Modifier.size(14.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(androidx.compose.ui.text.buildAnnotatedString {
            append("Made for ")
            pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold, color = TuneColors.Text))
            append(username.ifBlank { "you" })
            pop()
        }, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted)
    }
}

enum class SongSort(val label: String) { CUSTOM("Custom order"), TITLE("Title"), ARTIST("Artist"), ALBUM("Album"), DURATION("Duration") }

/** The songs matching [query], in [sort] order; each keeps its position in the full list. */
fun filterSongs(songs: List<Song>, query: String, sort: SongSort): List<IndexedValue<Song>> {
    val q = query.trim()
    val hits = songs.withIndex().filter { (_, s) ->
        q.isEmpty() || s.title.contains(q, true) || s.artist.orEmpty().contains(q, true) || s.album.orEmpty().contains(q, true)
    }
    return when (sort) {
        SongSort.CUSTOM -> hits
        SongSort.TITLE -> hits.sortedBy { it.value.title.lowercase() }
        SongSort.ARTIST -> hits.sortedWith(compareBy({ it.value.artist.orEmpty().lowercase() }, { it.value.title.lowercase() }))
        SongSort.ALBUM -> hits.sortedBy { it.value.album.orEmpty().lowercase() }
        SongSort.DURATION -> hits.sortedBy { it.value.duration ?: 0 }
    }
}

/** Spotify's "Find in playlist" field and the Sort button above the songs. */
@Composable
fun FindAndSort(query: String, onQuery: (String) -> Unit, finding: Boolean, onFinding: (Boolean) -> Unit,
                        sort: SongSort, sortMenu: Boolean, onSortMenu: (Boolean) -> Unit, onSort: (SongSort) -> Unit, customLabel: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (finding) {
            TextField(query, onQuery, singleLine = true, placeholder = { Text("Find in list") },
                leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
                trailingIcon = { IconButton(onClick = { onFinding(false) }) { Icon(Icons.Rounded.Close, "Close", Modifier.size(18.dp)) } },
                shape = RoundedCornerShape(6.dp), textStyle = MaterialTheme.typography.bodyMedium,
                colors = TextFieldDefaults.colors(focusedContainerColor = TuneColors.SurfaceHighest, unfocusedContainerColor = TuneColors.SurfaceHighest,
                    focusedIndicatorColor = TuneColors.SurfaceHighest, unfocusedIndicatorColor = TuneColors.SurfaceHighest, cursorColor = TuneColors.Accent),
                modifier = Modifier.weight(1f).height(52.dp))
        } else {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(TuneColors.SurfaceHighest).clickable { onFinding(true) }
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = TuneColors.TextMuted)
                Spacer(Modifier.width(8.dp))
                Text("Find in list", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted)
            }
        }
        Spacer(Modifier.width(8.dp))
        Box {
            Row(Modifier.clip(RoundedCornerShape(6.dp)).background(TuneColors.SurfaceHighest).clickable { onSortMenu(true) }
                .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (sort == SongSort.CUSTOM) "Sort" else sort.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
            DropdownMenu(sortMenu, { onSortMenu(false) }, containerColor = TuneColors.SurfaceHighest) {
                SongSort.entries.forEach { s ->
                    DropdownMenuItem(text = { Text(if (s == SongSort.CUSTOM) customLabel else s.label, color = if (s == sort) TuneColors.Accent else TuneColors.Text) },
                        onClick = { onSort(s); onSortMenu(false) })
                }
            }
        }
    }
}
