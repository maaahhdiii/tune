package app.tune.music.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Album
import app.tune.music.data.api.Artist
import app.tune.music.data.api.Playlist
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.local.DownloadedCollection
import app.tune.music.data.local.HistoryDao
import app.tune.music.data.session.SessionManager
import app.tune.music.data.tune.LikedCounts
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyArtist
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.ui.common.RemoteImage
import app.tune.music.data.playlists.LibraryKeys
import app.tune.music.data.playlists.LibraryLayout
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import app.tune.music.ui.spotify.albumCardLine
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.pressable
import app.tune.music.ui.player.NamePlaylistDialog
import app.tune.music.ui.theme.TuneColors
import app.tune.music.ui.common.Pill
import app.tune.music.ui.common.ProfileAvatar
import app.tune.music.ui.common.PageTitle
import app.tune.music.ui.home.LikedGradient
import app.tune.music.data.downloads.OfflineKeys
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibraryData(
    val playlists: List<Playlist>,
    val albums: List<Album>,       // newest first (= recently added)
    val artists: List<Artist>,
    val likedCount: Int,
    /** Album / artist / playlist ids by how recently you played them (most recent first). */
    val recentRank: Map<String, Int>,
    /** The Spotify library mirrored on the server; null when the server couldn't be reached. */
    val spotify: SpotifyLibrary? = null,
)

data class SpotifyLibrary(
    val playlists: List<SpotifyPlaylist>,   // in your Spotify library order
    val albums: List<SpotifyAlbum>,         // most recently saved first
    val artists: List<SpotifyArtist>,
    val liked: LikedCounts,
)

/** "Playlist • owner • 8 of 12 on your server" — never hides how much of it can't play. */
fun spotifyPlaylistLine(p: SpotifyPlaylist): String {
    val total = p.total ?: p.stored
    val avail = when {
        p.source == "file" -> "Imported from a file"
        total == 0 -> "Empty"
        p.playable >= total -> "All $total on your server"
        else -> "${p.playable} of $total on your server"
    }
    return listOfNotNull("Playlist", p.owner?.takeIf { p.source != "file" }, avail).joinToString(" • ")
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repo: MusicRepository,
    private val history: HistoryDao,
    private val player: PlayerController,
    private val server: TuneServerRepository,
    sessions: SessionManager,
    downloads: DownloadRepository,
    val extras: app.tune.music.data.playlists.PlaylistExtras,
) : LoadViewModel<LibraryData>() {
    val username = sessions.active?.username.orEmpty()
    val downloaded: StateFlow<List<DownloadedCollection>> =
        downloads.state.map { it.collections }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init { load() }

    override suspend fun fetch() = coroutineScope {
        launch { runCatching { extras.refresh() } }
        val playlists = async { repo.playlists() }
        val albums = async { repo.albumList("newest", 500) }
        val artists = async { repo.artists() }
        val liked = async { runCatching { repo.starred().song.size }.getOrDefault(0) }
        val spotify = async {
            runCatching {
                coroutineScope {
                    val pl = async { server.playlists() }
                    val al = async { server.savedAlbums() }
                    val ar = async { server.followedArtists() }
                    val home = async { runCatching { server.home().liked }.getOrDefault(LikedCounts()) }
                    SpotifyLibrary(pl.await(), al.await(), ar.await(), home.await())
                }
            }.getOrNull()
        }
        val rank = HashMap<String, Int>()
        history.recent(300).first().forEach { e ->
            e.albumId?.let { rank.putIfAbsent(it, rank.size) }
            e.artistId?.let { rank.putIfAbsent(it, rank.size) }
        }
        LibraryData(playlists.await(), albums.await(), artists.await(), liked.await(), rank, spotify.await())
    }

    fun createPlaylist(name: String) = viewModelScope.launch {
        val p = runCatching { repo.createPlaylist(name) }.getOrNull()
        player.messages.tryEmit(if (p != null) "Created “$name”" else "Couldn't create the playlist")
        load()
    }
}

private enum class Filter(val label: String) { PLAYLISTS("Playlists"), ALBUMS("Albums"), ARTISTS("Artists"), DOWNLOADED("Downloaded") }
private enum class Sort(val label: String) { RECENTS("Recents"), ADDED("Recently added"), ALPHA("Alphabetical"), CREATOR("Creator") }

private data class Entry(
    val key: String, val title: String, val subtitle: String, val creator: String, val cover: String?,
    val shape: Shape, val recent: Int, val added: Int, val remote: Boolean = false,
    /** the offline key of this collection, to show the green download mark when it's kept on the phone */
    val offlineKey: String? = null,
    /** its key in Your Library's layout (pins and folders), shared with the PC app */
    val libKey: String? = null,
    val folder: String? = null,
    val onClick: () -> Unit,
)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(vm: LibraryViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val downloaded by vm.downloaded.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    var filter by rememberSaveable { mutableStateOf<Filter?>(null) }
    var sort by rememberSaveable { mutableStateOf(Sort.RECENTS) }
    var grid by rememberSaveable { mutableStateOf(true) }   // Spotify opens Your Library as a grid
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var openFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetFor by remember { mutableStateOf<Entry?>(null) }
    var renamingFolder by remember { mutableStateOf<Entry?>(null) }
    var namingFolder by remember { mutableStateOf(false) }
    val layout by vm.extras.layout.collectAsStateWithLifecycle()
    val extrasState by vm.extras.extras.collectAsStateWithLifecycle()
    val actions: LibraryActionsViewModel = hiltViewModel()
    if (state !is Loadable.Loading) refreshing = false
    LaunchedEffect(layout, openFolder) { if (openFolder != null && layout.folders.none { it.id == openFolder }) openFolder = null }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(vm.username, onClick = { nav.profile() })
            Spacer(Modifier.width(12.dp))
            PageTitle("Your Library", Modifier.weight(1f))
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "Search your library")
            }
            IconButton(onClick = { creating = true }) { Icon(Icons.Rounded.Add, "Create") }
        }

        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TextField(query, { query = it }, singleLine = true, placeholder = { Text("Search in Your Library") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = RoundedCornerShape(6.dp),
                colors = TextFieldDefaults.colors(focusedContainerColor = TuneColors.SurfaceHighest, unfocusedContainerColor = TuneColors.SurfaceHighest,
                    focusedIndicatorColor = TuneColors.SurfaceHighest, unfocusedIndicatorColor = TuneColors.SurfaceHighest, cursorColor = TuneColors.Accent),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus))
        }

        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (filter != null) item {
                Box(Modifier.size(32.dp).clip(CircleShape).background(TuneColors.SurfaceHighest).clickable { filter = null },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, "Clear filter", Modifier.size(16.dp))
                }
            }
            items(Filter.entries.filter { filter == null || it == filter }) { f ->
                Pill(f.label, filter == f) { filter = if (filter == f) null else f }
            }
        }

        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { refreshing = true; vm.load() }, modifier = Modifier.weight(1f)) {
            LoadableContent(state, onRetry = vm::load) { data ->
                val entries = remember(data, downloaded, filter, sort, query, layout, extrasState, openFolder) {
                    buildEntries(data, downloaded, filter, sort, query.trim(), nav, layout, openFolder,
                        coverOf = { vm.extras.cover(it) }) { openFolder = it }
                }
                val folder = layout.folders.firstOrNull { it.id == openFolder }
                val keptKeys = remember(downloaded) { downloaded.map { it.key }.toSet() }
                val showPinned = query.isBlank() && folder == null && (filter == null || filter == Filter.PLAYLISTS || filter == Filter.DOWNLOADED)

                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (grid) 3 else 1),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = if (grid) 16.dp else 0.dp, end = if (grid) 16.dp else 0.dp, bottom = 24.dp + app.tune.music.ui.LocalBottomBarPadding.current),
                    horizontalArrangement = Arrangement.spacedBy(if (grid) 12.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(if (grid) 18.dp else 0.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(start = if (grid) 0.dp else 16.dp, end = if (grid) 0.dp else 8.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                Row(Modifier.clip(RoundedCornerShape(4.dp)).clickable { sortMenu = true }.padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    // Spotify: up/down arrows, then the order's name
                                    Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp), tint = TuneColors.Text)
                                    Spacer(Modifier.width(6.dp))
                                    Text(sort.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                                DropdownMenu(sortMenu, { sortMenu = false }, containerColor = TuneColors.SurfaceHighest) {
                                    Sort.entries.forEach { s ->
                                        DropdownMenuItem(text = { Text(s.label, color = if (s == sort) TuneColors.Accent else TuneColors.Text) },
                                            onClick = { sort = s; sortMenu = false })
                                    }
                                }
                            }
                            IconButton(onClick = { grid = !grid }) {
                                Icon(if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                    if (grid) "List view" else "Grid view", tint = TuneColors.Text, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    if (folder != null && query.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(start = if (grid) 0.dp else 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { openFolder = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Your Library") }
                            Text(folder.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        }
                    }
                    if (showPinned) {
                        val sp = data.spotify?.liked?.takeIf { it.total > 0 }
                        if (filter != Filter.DOWNLOADED) item(key = "liked") {
                            val kept = OfflineKeys.spotify("liked", "me") in keptKeys || "LIKED:liked" in keptKeys
                            if (sp != null) LibraryItem(grid, "Liked Songs",
                                "Playlist • ${app.tune.music.ui.collection.songCount(sp.total)}", null, RoundedCornerShape(4.dp),
                                pinned = Icons.Rounded.Favorite, art = LikedGradient, downloaded = kept) { nav.spotifyLiked() }
                            else LibraryItem(grid, "Liked Songs", "Playlist • ${app.tune.music.ui.collection.songCount(data.likedCount)}", null, RoundedCornerShape(4.dp),
                                pinned = Icons.Rounded.Favorite, art = LikedGradient, downloaded = kept) { nav.liked() }
                        }
                        if (downloaded.isNotEmpty() || filter == Filter.DOWNLOADED) item(key = "downloads") {
                            LibraryItem(grid, "Downloads", "Playlist • ${downloaded.size} saved", null, RoundedCornerShape(4.dp),
                                pinned = Icons.Rounded.DownloadForOffline,
                                art = Brush.linearGradient(listOf(TuneColors.AccentDim, TuneColors.Accent))) { nav.downloads() }
                        }
                    }

                    items(entries, key = { it.key }) { e ->
                        LibraryItem(grid, e.title, e.subtitle, e.cover, e.shape, remote = e.remote && e.folder == null,
                            downloaded = e.offlineKey != null && e.offlineKey in keptKeys,
                            pinMark = e.libKey != null && e.libKey in layout.pins,
                            icon = if (e.folder != null) Icons.Rounded.Folder else null,
                            onLongClick = if (e.libKey != null) ({ sheetFor = e }) else null, onClick = e.onClick)
                    }
                    if (folder != null && entries.isEmpty() && query.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                        MessageBox("This folder is empty", "Long-press a playlist and choose Move to folder.", Modifier.height(220.dp), icon = Icons.Rounded.Folder)
                    }

                    if (entries.isEmpty() && !showPinned) item(span = { GridItemSpan(maxLineSpan) }) {
                        MessageBox(if (query.isNotBlank()) "Nothing matches \"$query\"" else "Nothing here yet",
                            if (filter == Filter.DOWNLOADED) "Tap the download button on an album or playlist to keep it on this phone." else null,
                            Modifier.height(280.dp), icon = Icons.Rounded.SearchOff)
                    }
                }
            }
        }
    }

    var namingPlaylist by remember { mutableStateOf(false) }
    if (creating) androidx.compose.material3.ModalBottomSheet(onDismissRequest = { creating = false }, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            app.tune.music.ui.player.SheetAction(Icons.Rounded.MusicNote, "Playlist") { creating = false; namingPlaylist = true }
            app.tune.music.ui.player.SheetAction(Icons.Rounded.Folder, "Folder") { creating = false; namingFolder = true }
        }
    }
    if (namingPlaylist) {
        NamePlaylistDialog("Give your playlist a name", "My playlist", onDismiss = { namingPlaylist = false }) { name ->
            namingPlaylist = false; vm.createPlaylist(name)
        }
    }
    if (namingFolder) NamePlaylistDialog("Give your folder a name", "New Folder", onDismiss = { namingFolder = false }) { name ->
        namingFolder = false; actions.newFolder(name)
    }
    renamingFolder?.let { e ->
        NamePlaylistDialog("Rename folder", e.title, onDismiss = { renamingFolder = null }) { name ->
            renamingFolder = null; actions.renameFolder(e.folder!!, name)
        }
    }
    sheetFor?.let { e ->
        LibraryItemSheet(e.libKey!!, e.title, onDismiss = { sheetFor = null }, vm = actions) {
            if (e.folder != null) {
                app.tune.music.ui.player.SheetAction(Icons.Rounded.Edit, "Rename") { renamingFolder = e; sheetFor = null }
                app.tune.music.ui.player.SheetAction(Icons.Rounded.Delete, "Delete folder", tint = TuneColors.Error) {
                    actions.deleteFolder(e.folder); sheetFor = null
                }
            }
        }
    }
}

private fun buildEntries(
    data: LibraryData, downloaded: List<DownloadedCollection>, filter: Filter?, sort: Sort, query: String,
    nav: app.tune.music.ui.AppNav, layout: LibraryLayout, openFolder: String?,
    coverOf: (Playlist) -> String?, onOpenFolder: (String) -> Unit,
): List<Entry> {
    val noRank = Int.MAX_VALUE
    val local = 100_000   // server-only items sort after your Spotify library
    val sp = data.spotify
    val shownPlaylists = sp?.playlists.orEmpty().mapNotNull { it.importedPlaylistId }.toSet()
    val shownAlbums = sp?.albums.orEmpty().mapNotNull { it.local?.id }.toSet()
    val shownArtists = sp?.artists.orEmpty().mapNotNull { it.local?.id }.toSet()
    val list = buildList {
        if (sp != null && (filter == null || filter == Filter.PLAYLISTS)) sp.playlists.forEachIndexed { i, p ->
            add(Entry("sp" + p.spotifyId, p.name, spotifyPlaylistLine(p), p.owner.orEmpty(), p.image, RoundedCornerShape(4.dp),
                p.importedPlaylistId?.let { data.recentRank[it] } ?: noRank, i, remote = true,
                offlineKey = OfflineKeys.spotify("playlist", p.spotifyId), libKey = LibraryKeys.spotify("playlist", p.spotifyId)) { nav.spotifyPlaylist(p.spotifyId) })
        }
        if (sp != null && (filter == null || filter == Filter.ALBUMS)) sp.albums.forEachIndexed { i, a ->
            add(Entry("sa" + a.spotifyId, a.name, "Album • " + albumCardLine(a), a.artists.firstOrNull().orEmpty(), a.image,
                RoundedCornerShape(4.dp), a.local?.id?.let { data.recentRank[it] } ?: noRank, i, remote = true,
                offlineKey = OfflineKeys.spotify("album", a.spotifyId), libKey = LibraryKeys.spotify("album", a.spotifyId)) { nav.spotifyAlbum(a.spotifyId) })
        }
        if (sp != null && (filter == null || filter == Filter.ARTISTS)) sp.artists.forEachIndexed { i, a ->
            add(Entry("sr" + a.spotifyId, a.name, if (a.local != null) "Artist • On your server" else "Artist", a.name, a.image,
                CircleShape, a.local?.id?.let { data.recentRank[it] } ?: noRank, noRank, remote = true,
                libKey = LibraryKeys.spotify("artist", a.spotifyId)) { nav.spotifyArtist(a.spotifyId) })
        }
        if (filter == null || filter == Filter.PLAYLISTS) data.playlists.forEachIndexed { i, p ->
            if (p.id in shownPlaylists) return@forEachIndexed
            add(Entry("p" + p.id, p.name, "Playlist • ${p.owner ?: "you"}", p.owner.orEmpty(), coverOf(p), RoundedCornerShape(4.dp),
                data.recentRank[p.id] ?: noRank, local + i, offlineKey = "PLAYLIST:${p.id}", libKey = LibraryKeys.serverPlaylist(p.id)) { nav.playlist(p.id) })
        }
        if (filter == null || filter == Filter.ALBUMS) data.albums.forEachIndexed { i, a ->
            if (a.id in shownAlbums) return@forEachIndexed
            add(Entry("a" + a.id, a.name, "Album • ${a.artist.orEmpty()}", a.artist.orEmpty(), a.coverArt, RoundedCornerShape(4.dp),
                data.recentRank[a.id] ?: noRank, local + i, offlineKey = "ALBUM:${a.id}", libKey = LibraryKeys.serverAlbum(a.id)) { nav.album(a.id) })
        }
        if (filter == null || filter == Filter.ARTISTS) data.artists.forEachIndexed { i, a ->
            if (a.id in shownArtists) return@forEachIndexed
            add(Entry("r" + a.id, a.name, "Artist", a.name, a.coverArt, CircleShape, data.recentRank[a.id] ?: noRank, noRank,
                libKey = LibraryKeys.serverArtist(a.id)) { nav.artist(a.id) })
        }
        if (filter == Filter.DOWNLOADED) downloaded.sortedByDescending { it.addedAt }.forEachIndexed { i, c ->
            val sp = app.tune.music.data.downloads.OfflineKeys.spotifyParts(c.key)
            if (sp != null) {
                // a Spotify page kept on the phone (its cover is a web image)
                val (kind, id) = sp
                val label = when (kind) { "album" -> "Album"; "liked" -> "Playlist"; else -> "Playlist" }
                add(Entry("d" + c.key, c.name, "$label • ${c.subtitle.orEmpty().substringAfter(" · ", c.subtitle.orEmpty())}", c.subtitle.orEmpty(),
                    c.coverArt, RoundedCornerShape(4.dp), noRank, i, remote = true, offlineKey = c.key) {
                    when (kind) { "album" -> nav.spotifyAlbum(id); "liked" -> nav.spotifyLiked(); else -> nav.spotifyPlaylist(id) }
                })
                return@forEachIndexed
            }
            val (type, id) = c.key.split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (type == "LIKED") return@forEachIndexed   // shown via the pinned Liked Songs / Downloads rows
            add(Entry("d" + c.key, c.name, (if (type == "ALBUM") "Album" else "Playlist") + " • ${c.subtitle.orEmpty()}", c.subtitle.orEmpty(),
                c.coverArt, RoundedCornerShape(4.dp), data.recentRank[id] ?: noRank, i, offlineKey = c.key) {
                if (type == "ALBUM") nav.album(id) else nav.playlist(id)
            })
        }
    }
    var filtered = if (query.isEmpty()) list else list.filter {
        it.title.contains(query, ignoreCase = true) || it.subtitle.contains(query, ignoreCase = true)
    }
    // folders (made here or on the PC): their items live inside them, unless you're searching
    if (query.isEmpty() && filter != Filter.DOWNLOADED) {
        val inFolder = layout.folders.flatMap { f -> f.items.map { it to f.id } }.toMap()
        filtered = if (openFolder != null) filtered.filter { inFolder[it.libKey] == openFolder }
        else {
            val known = list.mapNotNull { it.libKey }.toSet()
            filtered.filter { it.libKey == null || it.libKey !in inFolder } +
                if (filter == null || filter == Filter.PLAYLISTS) layout.folders.map { f ->
                    Entry("f" + f.id, f.name, "Folder • ${f.items.count { it in known }} playlists", "", null, RoundedCornerShape(4.dp),
                        -1, -1, libKey = LibraryKeys.folder(f.id), folder = f.id) { onOpenFolder(f.id) }
                } else emptyList()
        }
    }
    val sorted = when (sort) {
        Sort.RECENTS -> filtered.sortedWith(compareBy<Entry> { it.recent }.thenBy { it.added })
        Sort.ADDED -> filtered.sortedBy { it.added }
        Sort.ALPHA -> filtered.sortedBy { it.title.lowercase() }
        Sort.CREATOR -> filtered.sortedWith(compareBy<Entry> { it.creator.lowercase() }.thenBy { it.title.lowercase() })
    }
    // pinned first, in the order they were pinned (like Spotify)
    return sorted.sortedBy { e -> layout.pins.indexOf(e.libKey).takeIf { it >= 0 } ?: Int.MAX_VALUE }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LibraryItem(grid: Boolean, title: String, subtitle: String, cover: String?, shape: Shape,
                        pinned: ImageVector? = null, art: Brush? = null, remote: Boolean = false, downloaded: Boolean = false,
                        pinMark: Boolean = false, icon: ImageVector? = null, onLongClick: (() -> Unit)? = null,
                        onClick: () -> Unit) {
    @Composable fun Art(modifier: Modifier) {
        if (pinned != null) {
            Box(modifier.clip(shape).background(art ?: Brush.linearGradient(listOf(TuneColors.Accent, TuneColors.Tiles[2]))),
                contentAlignment = Alignment.Center) {
                Icon(pinned, null, tint = Color.White, modifier = Modifier.fillMaxSize(0.38f))
            }
        } else if (remote) {
            RemoteImage(cover, modifier, shape = shape,
                placeholder = if (shape == CircleShape) Icons.Rounded.Person else Icons.Rounded.MusicNote)
        } else {
            CoverImage(cover, modifier, sizePx = if (grid) 300 else 160, shape = shape,
                placeholder = icon ?: if (shape == CircleShape) Icons.Rounded.Person else Icons.Rounded.MusicNote)
        }
    }
    // Spotify's second line: a green pin on pinned items, a green arrow on downloaded ones, then the kind and owner
    @Composable fun Subtitle() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pinned != null || pinMark) {
                Icon(Icons.Rounded.PushPin, "Pinned", tint = TuneColors.Accent, modifier = Modifier.size(13.dp).rotate(45f))
                Spacer(Modifier.width(4.dp))
            }
            if (downloaded) {
                Icon(Icons.Rounded.ArrowCircleDown, "Downloaded", tint = TuneColors.Accent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(subtitle, fontSize = 12.sp, color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (grid) {
        Column(if (onLongClick != null) Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick) else Modifier.pressable(haptic = false, onClick = onClick)) {
            Art(Modifier.fillMaxWidth().aspectRatio(1f))
            Spacer(Modifier.height(6.dp))
            Text(title, fontSize = 13.sp, lineHeight = 16.sp, color = TuneColors.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (shape == CircleShape) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth())
            Subtitle()
        }
    } else {
        Row(Modifier.fillMaxWidth().combinedClickable(onLongClick = onLongClick, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Art(Modifier.size(64.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, color = TuneColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Subtitle()
            }
        }
    }
}
