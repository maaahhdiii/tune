package app.tune.music.ui.spotify

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.api.Song
import app.tune.music.data.session.SessionManager
import app.tune.music.data.tune.LibrarySummary
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyArtist
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.data.tune.SyncStatus
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.RemoteImage
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.formatDuration
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.search.trackStatusLabel
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.ExperimentalMaterial3Api
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import app.tune.music.data.session.TuneAuth
import app.tune.music.ui.missing.playlistSourceLabel
import app.tune.music.ui.missing.playlistStatusLine
import javax.inject.Inject

/** Shared helpers: messages, playing matched tracks. */
abstract class SpotifyBaseViewModel(
    protected val server: TuneServerRepository,
    val player: PlayerController,
) : ViewModel() {
    fun say(msg: String) { player.messages.tryEmit(msg) }

    /** Plays the playable tracks of [tracks], starting at [start] (a track of the list). */
    fun playMatched(tracks: List<SpotifyTrack>, start: SpotifyTrack? = null, shuffle: Boolean = false, context: String) {
        val playable = tracks.filter { it.playable && it.local != null }
        if (playable.isEmpty()) { say("None of these songs are in your library yet"); return }
        val songs = playable.map { it.local!!.toSong() }
        val index = start?.let { s -> playable.indexOfFirst { it.spotifyId == s.spotifyId } }?.coerceAtLeast(0) ?: 0
        player.play(songs, index, shuffle = shuffle, contextName = context)
    }
}

data class SpotifyHub(
    val status: SyncStatus,
    val summary: LibrarySummary?,
    val playlists: List<SpotifyPlaylist>,
    val albums: List<SpotifyAlbum>,
    val artists: List<SpotifyArtist>,
)

@HiltViewModel
class SpotifyViewModel @Inject constructor(
    server: TuneServerRepository,
    player: PlayerController,
    private val sessions: SessionManager,
) : SpotifyBaseViewModel(server, player) {
    private val _state = MutableStateFlow<Loadable<SpotifyHub>>(Loadable.Loading)
    val state: StateFlow<Loadable<SpotifyHub>> = _state.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()
    private var poll: Job? = null

    val connectUrl get() = sessions.active?.serverUrl?.trimEnd('/') + "/sync/"

    init { load() }

    fun load(): Job =
        viewModelScope.launch {
            val had = _state.value is Loadable.Ready
            if (!had) _state.value = Loadable.Loading
            val next = try {
                val status = server.syncStatus()
                val summary = runCatching { server.summary() }.getOrNull()
                val playlists = runCatching { server.playlists() }.getOrDefault(emptyList())
                val albums = runCatching { server.savedAlbums() }.getOrDefault(emptyList())
                val artists = runCatching { server.followedArtists() }.getOrDefault(emptyList())
                Loadable.Ready(SpotifyHub(status, summary, playlists, albums, artists))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Loadable.Error(e.userMessage()) }
            // A failed refresh keeps what's on screen and just reports the problem.
            if (next is Loadable.Error && had) say(next.message) else _state.value = next
            val hub = (_state.value as? Loadable.Ready)?.data
            if (hub != null && (hub.status.running || hub.summary?.running == true)) pollUntilIdle()
        }

    private fun pollUntilIdle() {
        if (poll?.isActive == true) return
        poll = viewModelScope.launch {
            repeat(60) {
                delay(3000)
                val s = runCatching { server.syncStatus() }.getOrNull()
                val m = runCatching { server.summary() }.getOrNull()
                if (s != null && !s.running && m?.running != true) { load(); return@launch }
            }
        }
    }

    private fun action(label: String, block: suspend () -> String?) {
        if (_busy.value != null) return
        _busy.value = label
        viewModelScope.launch {
            try { block()?.let(::say) } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.userMessage()) }
            _busy.value = null
            load()
        }
    }

    fun syncNow() = action("sync") {
        if (server.syncNow().started) { pollUntilIdle(); "Spotify sync started" } else "A sync is already running"
    }
    fun matchNow() = action("match") {
        if (server.matchNow().started) { pollUntilIdle(); "Checking your library…" } else "A check is already running"
    }
    fun disconnect() = action("disconnect") { server.disconnect(); "Spotify disconnected" }
    fun importLiked() = action("liked") {
        val r = server.importLiked(); "Added ${r.starred} songs to your Liked Songs"
    }
    fun resyncImports() = action("resync") { server.resyncImports(); "Imported playlists updated" }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyScreen(vm: SpotifyViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        TopBar("Spotify library")
        when (val s = state) {
            Loadable.Loading -> LoadingBox()
            is Loadable.Error -> MessageBox("Couldn't load your Spotify library", s.message, action = "Try again" to { vm.load() })
            is Loadable.Ready -> PullToRefreshBox(isRefreshing = refreshing, onRefresh = { scope.launch { refreshing = true; vm.load().join(); refreshing = false } }) {
                val hub = s.data
                LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
                    item { ConnectionCard(hub.status, busy, onSync = vm::syncNow, onConnect = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(vm.connectUrl)))
                    }, onDisconnect = { confirmDisconnect = true }) }
                    if (hub.status.connected) {
                        item { MatchCard(hub.summary, busy, onMatch = vm::matchNow, onImportLiked = vm::importLiked,
                            onOpen = { nav.spotifyTracks(it) }) }
                        item {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Playlists (${hub.playlists.size})", "Albums (${hub.albums.size})", "Artists (${hub.artists.size})")
                                    .forEachIndexed { i, label ->
                                        FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(label) },
                                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = TuneColors.Accent,
                                                selectedLabelColor = TuneColors.Background))
                                    }
                            }
                        }
                        when (tab) {
                            0 -> {
                                item {
                                    TextButton(onClick = { nav.playlistImport() }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                        Icon(Icons.Rounded.UploadFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                        Text("Import a playlist file or link")
                                    }
                                }
                                if (hub.playlists.any { it.importedPlaylistId != null }) item {
                                    TextButton(onClick = vm::resyncImports, enabled = busy == null, modifier = Modifier.padding(horizontal = 8.dp)) {
                                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                        Text("Update all imported playlists")
                                    }
                                }
                                items(hub.playlists, key = { "p" + it.spotifyId }) { p -> PlaylistRow(p) { nav.spotifyPlaylist(p.spotifyId) } }
                            }
                            1 -> items(hub.albums, key = { "a" + it.spotifyId }) { a -> AlbumRow(a) { nav.spotifyAlbum(a.spotifyId) } }
                            else -> items(hub.artists, key = { "r" + it.spotifyId }) { a -> ArtistRow(a) { nav.spotifyArtist(a.spotifyId) } }
                        }
                        if ((tab == 0 && hub.playlists.isEmpty()) || (tab == 1 && hub.albums.isEmpty()) || (tab == 2 && hub.artists.isEmpty())) item {
                            Text("Nothing here yet. Run a sync to import it from Spotify.", color = TuneColors.TextMuted,
                                modifier = Modifier.padding(16.dp))
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }

    if (confirmDisconnect) AlertDialog(
        onDismissRequest = { confirmDisconnect = false },
        title = { Text("Disconnect Spotify?") },
        text = { Text("Tune stops syncing with Spotify. Your imported data and your music library stay as they are. You can connect again from the sync dashboard.") },
        confirmButton = { TextButton(onClick = { confirmDisconnect = false; vm.disconnect() }) { Text("Disconnect", color = Color(0xFFFF6B6B)) } },
        dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel") } },
    )
}

@Composable
private fun TopBar(title: String, subtitle: String? = null) {
    val nav = LocalAppNav.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted) }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(TuneColors.SurfaceHigh).padding(16.dp)) { content() }
}

@Composable
private fun ConnectionCard(s: SyncStatus, busy: String?, onSync: () -> Unit, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Sync, null, tint = if (s.connected) TuneColors.Accent else TuneColors.TextFaint)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (s.connected) "Connected as ${s.account?.name ?: "Spotify user"}" else "Spotify isn't connected",
                    style = MaterialTheme.typography.titleMedium)
                Text(when {
                    s.running || busy == "sync" -> "Syncing now…"
                    s.last_run != null -> "Last sync: ${s.last_run.status ?: "?"} · ${s.last_run.finished_at?.take(16)?.replace('T', ' ') ?: ""}"
                    else -> "Never synced"
                }, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                s.last_run?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFF6B6B), maxLines = 3) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.connected) {
                Button(onClick = onSync, enabled = busy == null && !s.running,
                    colors = ButtonDefaults.buttonColors(containerColor = TuneColors.Accent, contentColor = TuneColors.Background)) { Text("Sync now") }
                OutlinedButton(onClick = onDisconnect, enabled = busy == null) { Text("Disconnect") }
            } else {
                Button(onClick = onConnect, colors = ButtonDefaults.buttonColors(containerColor = TuneColors.Accent,
                    contentColor = TuneColors.Background)) { Text("Connect in browser") }
            }
        }
        if (!s.connected) Text("Spotify sign-in happens on your server's sync page (OAuth with PKCE). Tune never sees your Spotify password.",
            style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun MatchCard(summary: LibrarySummary?, busy: String?, onMatch: () -> Unit, onImportLiked: () -> Unit, onOpen: (String) -> Unit) {
    Card {
        Text("Your library vs. Spotify", style = MaterialTheme.typography.titleMedium)
        if (summary == null) {
            Text("Matching status unavailable.", color = TuneColors.TextMuted, style = MaterialTheme.typography.bodySmall)
            return@Card
        }
        val c = summary.counts
        Text("${c.matched} of ${c.spotify_tracks} Spotify songs are in your library (${c.library_songs} songs on your server)",
            style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Stat("${c.matched}", "In library", TuneColors.Accent) { onOpen("matched") } }
            item { Stat("${c.missing}", "Missing", TuneColors.Text) { onOpen("missing") } }
            item { Stat("${c.ambiguous}", "Possible", Color(0xFFFFC862)) { onOpen("ambiguous") } }
            item { Stat("${c.liked_matched}/${c.liked}", "Liked", TuneColors.Text) { onOpen("liked") } }
            if (c.with_duplicates > 0) item { Stat("${c.with_duplicates}", "Duplicates", TuneColors.TextMuted) { onOpen("matched") } }
        }
        Spacer(Modifier.height(10.dp))
        Text(when {
            summary.running || busy == "match" -> "Checking your library…"
            !summary.serviceAccount -> "Matching is off: the server has no Navidrome service account."
            summary.lastRun?.finished_at != null -> "Last checked ${summary.lastRun.finished_at.take(16).replace('T', ' ')} UTC"
            else -> "Not checked yet"
        }, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(onClick = onMatch, enabled = busy == null && !summary.running && summary.serviceAccount) { Text("Check again") }
            OutlinedButton(onClick = onImportLiked, enabled = busy == null && c.liked_matched > 0) {
                Icon(Icons.Rounded.Favorite, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Like matched songs")
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, color: Color, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHighest).clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
    }
}

@Composable
private fun PlaylistRow(p: SpotifyPlaylist, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(p.image, Modifier.size(52.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val (line, problem) = playlistStatusLine(p)
            Text(line + if (p.importedPlaylistId != null && !problem) " · saved" else "", style = MaterialTheme.typography.bodySmall,
                color = if (problem) Color(0xFFFFC862) else TuneColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AlbumRow(a: SpotifyAlbum, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(a.image, Modifier.size(52.dp), placeholder = Icons.Rounded.Album)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(a.artists.joinToString(", "), a.year).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = TuneColors.TextMuted, maxLines = 1)
        }
        Text(albumCardLine(a).substringAfter(" · "), style = MaterialTheme.typography.labelMedium,
            color = if (a.playableTracks > 0) TuneColors.Accent else TuneColors.TextMuted)
    }
}

@Composable
private fun ArtistRow(a: SpotifyArtist, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(a.image, Modifier.size(52.dp), shape = CircleShape, placeholder = Icons.Rounded.Person)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(a.local?.let { "${it.tracks} songs in your library" } ?: a.genres.take(2).joinToString(", ").ifEmpty { "Artist" },
                style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 1)
        }

    }
}


// ============================================================ filtered track lists

@HiltViewModel
class SpotifyTracksViewModel @Inject constructor(
    server: TuneServerRepository,
    player: PlayerController,
    handle: SavedStateHandle,
) : SpotifyBaseViewModel(server, player) {
    val filter: String = handle["filter"] ?: "missing"
    val query = MutableStateFlow("")
    private val _items = MutableStateFlow<Loadable<List<SpotifyTrack>>>(Loadable.Loading)
    val items: StateFlow<Loadable<List<SpotifyTrack>>> = _items.asStateFlow()
    private val _end = MutableStateFlow(false)
    val end: StateFlow<Boolean> = _end.asStateFlow()
    private var job: Job? = null

    init { reload() }

    private suspend fun page(offset: Int) = if (filter == "liked") server.tracks("all", liked = true, q = query.value.ifBlank { null }, offset = offset)
        else server.tracks(filter, q = query.value.ifBlank { null }, offset = offset)

    fun reload() {
        job?.cancel()
        job = viewModelScope.launch {
            delay(250)   // debounce typing
            _items.value = Loadable.Loading
            _items.value = try { page(0).also { _end.value = it.size < 50 }.let { Loadable.Ready(it) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Loadable.Error(e.userMessage()) }
        }
    }

    fun more() {
        val current = (_items.value as? Loadable.Ready)?.data ?: return
        if (_end.value || job?.isActive == true) return
        job = viewModelScope.launch {
            val next = runCatching { page(current.size) }.getOrNull() ?: return@launch
            _end.value = next.size < 50
            _items.value = Loadable.Ready((current + next).distinctBy { it.spotifyId })
        }
    }
}

@Composable
fun SpotifyTracksScreen(vm: SpotifyTracksViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val end by vm.end.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle()
    val playing by vm.player.state.collectAsStateWithLifecycle()
    val actions: TrackActionsViewModel = hiltViewModel()
    val nav = LocalAppNav.current
    var missing by remember { mutableStateOf<SpotifyTrack?>(null) }
    val title = when (vm.filter) {
        "missing" -> "Missing from your library"; "ambiguous" -> "Possible matches"
        "matched" -> "Spotify songs in your library"; else -> "Spotify Liked Songs"
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(title)
        OutlinedTextField(value = q, onValueChange = { vm.query.value = it; vm.reload() }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Filter") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        when (val s = items) {
            Loadable.Loading -> LoadingBox()
            is Loadable.Error -> MessageBox("Couldn't load", s.message, action = "Try again" to vm::reload)
            is Loadable.Ready -> if (s.data.isEmpty()) MessageBox("Nothing here", if (vm.filter == "missing")
                "Every Spotify song you have is in your library." else null) else LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
                if (s.data.any { it.playable }) item {
                    TextButton(onClick = { vm.playMatched(s.data, context = title) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Icon(Icons.Rounded.PlayArrow, null); Text("Play the ones in your library")
                    }
                }
                itemsIndexed(s.data, key = { _, t -> t.spotifyId }) { i, t ->
                    if (i >= s.data.size - 5 && !end) LaunchedEffect(s.data.size) { vm.more() }
                    TrackRow(t, null, isCurrent = t.local?.id != null && playing.current?.id == t.local.id) {
                        if (t.canPlay) vm.playMatched(s.data, t, context = title) else missing = t
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
    missing?.let { t ->
        TrackStatusSheet(t, actions, onDismiss = { missing = null }, onChanged = { vm.reload() },
            onAlbum = nav::spotifyAlbum, onArtist = nav::spotifyArtist)
    }
}
