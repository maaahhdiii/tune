package app.tune.music.ui.missing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.session.TuneAuth
import app.tune.music.data.tune.MatchCandidate
import app.tune.music.data.tune.MissingAlbum
import app.tune.music.data.tune.MissingArtist
import app.tune.music.data.tune.MissingSummary
import app.tune.music.data.tune.MissingTrack
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.RemoteImage
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A page of rows from the server plus how many there are in total. */
data class Rows<T>(val items: List<T>, val total: Int)

enum class MissingTab(val title: String) { ALBUMS("Albums"), ARTISTS("Artists"), SONGS("Songs"), REVIEW("Review") }

/** State filters offered on the Albums and Songs tabs (server state names). */
val STATE_FILTERS = listOf(null to "All", "missing" to "Not downloaded", "queued" to "Waiting", "downloading" to "Downloading",
    "unavailable" to "Not found", "failed" to "Failed")

@HiltViewModel
class MissingViewModel @Inject constructor(
    private val server: TuneServerRepository,
    tuneAuth: TuneAuth,
    private val player: PlayerController,
) : ViewModel() {
    /** null until the server has said whether this user is an administrator. */
    val admin: StateFlow<Boolean?> = tuneAuth.admin

    private val _summary = MutableStateFlow<Loadable<MissingSummary>>(Loadable.Loading)
    val summary: StateFlow<Loadable<MissingSummary>> = _summary.asStateFlow()

    private val _tab = MutableStateFlow(MissingTab.ALBUMS)
    val tab: StateFlow<MissingTab> = _tab.asStateFlow()
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _filter = MutableStateFlow<String?>(null)
    val filter: StateFlow<String?> = _filter.asStateFlow()

    private val _albums = MutableStateFlow<Loadable<Rows<MissingAlbum>>>(Loadable.Loading)
    val albums: StateFlow<Loadable<Rows<MissingAlbum>>> = _albums.asStateFlow()
    private val _artists = MutableStateFlow<Loadable<Rows<MissingArtist>>>(Loadable.Loading)
    val artists: StateFlow<Loadable<Rows<MissingArtist>>> = _artists.asStateFlow()
    private val _songs = MutableStateFlow<Loadable<Rows<MissingTrack>>>(Loadable.Loading)
    val songs: StateFlow<Loadable<Rows<MissingTrack>>> = _songs.asStateFlow()

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private var listJob: Job? = null
    private var searchJob: Job? = null

    init {
        loadSummary()
        loadList()
        // Keep counts live while something is being fetched (the ViewModel ends when the screen closes).
        viewModelScope.launch {
            while (isActive) {
                delay(15_000)
                val s = (_summary.value as? Loadable.Ready)?.data ?: continue
                if (inProgressCount(s) > 0) { refreshSummary(); loadList(keep = true) }
            }
        }
    }

    fun loadSummary() = viewModelScope.launch {
        if (_summary.value !is Loadable.Ready) _summary.value = Loadable.Loading
        refreshSummary()
    }

    private suspend fun refreshSummary() {
        try { _summary.value = Loadable.Ready(server.missingSummary()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (_summary.value is Loadable.Ready) say(e.userMessage()) else _summary.value = Loadable.Error(e.userMessage()) }
    }

    fun selectTab(t: MissingTab) {
        if (t == _tab.value) return
        _tab.value = t
        if (t == MissingTab.ARTISTS || t == MissingTab.REVIEW) _filter.value = null
        loadList()
    }

    /** Opens the Songs tab filtered by [state] (from the summary tiles). */
    fun showSongs(state: String?) {
        _tab.value = if (state == "needs_review") MissingTab.REVIEW else MissingTab.SONGS
        _filter.value = state.takeUnless { it == "needs_review" }
        loadList()
    }

    fun setFilter(state: String?) { _filter.value = state; loadList() }

    fun setQuery(q: String) {
        _query.value = q
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(350); loadList() }
    }

    /** Albums of one artist (from the Artists tab). */
    fun showArtist(name: String) { _tab.value = MissingTab.ALBUMS; _filter.value = null; _query.value = name; loadList() }

    fun loadList(keep: Boolean = false, more: Boolean = false) {
        listJob?.cancel()
        listJob = viewModelScope.launch {
            val q = _query.value.trim().takeIf { it.isNotEmpty() }
            val f = _filter.value
            try {
                when (_tab.value) {
                    MissingTab.ALBUMS -> _albums.page(keep, more) { off -> server.missingAlbums(f, q, off).let { it.items to it.total } }
                    MissingTab.ARTISTS -> _artists.page(keep, more) { off -> server.missingArtists(q, off).let { it.items to it.total } }
                    MissingTab.SONGS -> _songs.page(keep, more) { off ->
                        server.missingTracks(state = f, q = q, offset = off).let { it.items to it.total }
                    }
                    MissingTab.REVIEW -> _songs.page(keep, more) { off ->
                        server.missingTracks(state = "needs_review", q = q, offset = off).let { it.items to it.total }
                    }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val target = when (_tab.value) { MissingTab.ALBUMS -> _albums; MissingTab.ARTISTS -> _artists; else -> _songs }
                @Suppress("UNCHECKED_CAST")
                if (keep || more) say(e.userMessage()) else (target as MutableStateFlow<Loadable<Any>>).value = Loadable.Error(e.userMessage())
            }
        }
    }

    private suspend fun <T> MutableStateFlow<Loadable<Rows<T>>>.page(keep: Boolean, more: Boolean, fetch: suspend (Int) -> Pair<List<T>, Int>) {
        val current = (value as? Loadable.Ready)?.data
        if (!keep && !more) value = Loadable.Loading
        val offset = if (more) current?.items?.size ?: 0 else 0
        val (items, total) = fetch(offset)
        value = Loadable.Ready(Rows(if (more && current != null) current.items + items else items, total))
    }

    private fun say(m: String) { player.messages.tryEmit(m) }

    private fun action(key: String, block: suspend () -> String) {
        if (_busy.value != null) return
        _busy.value = key
        viewModelScope.launch {
            try { say(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.userMessage()) }
            _busy.value = null
            refreshSummary()
            loadList(keep = true)
        }
    }

    /** Downloads the missing songs of an album (Spotify album id, or the album key for imported files). */
    fun getAlbum(a: MissingAlbum) = action("album:${a.key}") {
        val r = server.requestSongs("album", a.spotifyAlbumId ?: a.key)
        when {
            r.queued > 0 -> "Downloading ${r.queued} song${if (r.queued == 1) "" else "s"} of “${a.album}”"
            r.alreadyQueued > 0 -> "“${a.album}” is already downloading"
            else -> r.note ?: "Nothing to download"
        }
    }

    /** Per-song sources: sources null = the server's order (Soulseek, then YouTube). */
    fun getSong(t: MissingTrack, sources: List<String>?) = action("song:${t.spotifyId}") {
        val r = server.requestSongs("track", t.spotifyId, sources)
        when {
            r.queued > 0 -> "Getting “${t.title}” from ${sourcesLabel(sources)}. It appears in your library when it's done."
            r.alreadyQueued > 0 -> "“${t.title}” is already being downloaded"
            else -> r.note ?: "Nothing to download"
        }
    }

    fun songLink(t: MissingTrack, url: String) = action("song:${t.spotifyId}") {
        server.songLink(url, t.spotifyId); "Downloading that YouTube video as “${t.title}”"
    }

    fun getAllSongs() = action("songs:all") {
        val r = server.requestSongs("all")
        if (r.queued > 0) "Queued ${r.queued} missing song(s): Soulseek first, then YouTube. Follow them in Downloads."
        else r.note ?: "Every missing song is already queued"
    }

    fun approve(t: MissingTrack, c: MatchCandidate) = action("review:${t.spotifyId}") {
        server.approve(t.spotifyId, c.songId); "Matched “${t.title}” to your copy. Rechecking the library…"
    }

    fun reject(t: MissingTrack, c: MatchCandidate) = action("review:${t.spotifyId}") {
        server.reject(t.spotifyId, c.songId); "Not a match: “${c.title ?: "that song"}” won't be suggested again"
    }
}

@Composable
fun MissingScreen(vm: MissingViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val summary by vm.summary.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val artists by vm.artists.collectAsStateWithLifecycle()
    val songs by vm.songs.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val admin by vm.admin.collectAsStateWithLifecycle()
    val isAdmin = admin == true
    var picking by remember { mutableStateOf<MissingTrack?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Missing music", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { vm.loadSummary(); vm.loadList() }) { Icon(Icons.Rounded.Refresh, "Refresh") }
        }
        when (val s = summary) {
            Loadable.Loading -> LoadingBox()
            is Loadable.Error -> MessageBox("Couldn't load missing music", s.message, action = "Try again" to { vm.loadSummary(); vm.loadList() })
            is Loadable.Ready -> LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
                item { SummaryBlock(s.data, onState = vm::showSongs, onDownloads = { nav.acquisition() }) }
                if (isAdmin) item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Songs are downloaded one by one from Soulseek, then YouTube. Tap a song for options.",
                            style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = vm::getAllSongs, enabled = busy == null,
                            colors = ButtonDefaults.buttonColors(containerColor = TuneColors.Accent, contentColor = TuneColors.Background)) {
                            Text(if (busy == "songs:all") "…" else "Get all", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (admin == false) item {
                    Note("You can see what's missing. Only an administrator of your server can download songs or confirm matches.")
                }
                item {
                    LazyRow(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                        items(MissingTab.entries.toList()) { t ->
                            val label = if (t == MissingTab.REVIEW) "Review (${s.data.states["needs_review"] ?: 0})" else t.title
                            Chip(label, tab == t) { vm.selectTab(t) }
                        }
                    }
                }
                item {
                    OutlinedTextField(query, vm::setQuery, singleLine = true, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        placeholder = { Text(if (tab == MissingTab.ARTISTS) "Search artists" else "Search artist, album or song") },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                }
                if (tab == MissingTab.ALBUMS || tab == MissingTab.SONGS) item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                        items(STATE_FILTERS) { (state, label) -> Chip(label, filter == state, small = true) { vm.setFilter(state) } }
                    }
                }
                when (tab) {
                    MissingTab.ALBUMS -> rows(albums, "No missing albums here.", onMore = { vm.loadList(more = true) }) { a ->
                        AlbumRow(a, isAdmin, busy == "album:${a.key}") { vm.getAlbum(a) }
                    }
                    MissingTab.ARTISTS -> rows(artists, "No missing artists here.", onMore = { vm.loadList(more = true) }) { a ->
                        ArtistRow(a) { vm.showArtist(a.artist) }
                    }
                    MissingTab.SONGS -> rows(songs, "No missing songs here.", onMore = { vm.loadList(more = true) }) { t ->
                        SongRow(t, isAdmin, busy, onApprove = vm::approve, onReject = vm::reject,
                            onPick = { picking = t })
                    }
                    MissingTab.REVIEW -> rows(songs, "Nothing to review. Possible matches show up here for you to confirm or reject.",
                        onMore = { vm.loadList(more = true) }) { t ->
                        SongRow(t, isAdmin, busy, onApprove = vm::approve, onReject = vm::reject,
                            onPick = { picking = t })
                    }
                }
                item { Spacer(Modifier.height(32.dp)) }
            }
        }
    }
    picking?.let { t ->
        GetSongDialog(t, busy != null, onDismiss = { picking = null },
            onSources = { src -> picking = null; vm.getSong(t, src) },
            onLink = { url -> picking = null; vm.songLink(t, url) })
    }
}

/** "Soulseek, then YouTube" for a source list (null = the server's order). */
fun sourcesLabel(sources: List<String>?): String = when (sources) {
    null -> "Soulseek, then YouTube"
    else -> sources.joinToString(", then ") { if (it == "youtube") "YouTube" else "Soulseek" }
}

/** States where downloading the song itself makes sense (not playable, not waiting on a review). */
fun canGetSong(state: String) = state !in setOf("in_library", "needs_review", "queued", "searching", "downloading", "scanning")

/** A YouTube / YouTube Music / youtu.be video link. */
fun isYoutubeLink(url: String) =
    Regex("""^https?://(www\.|m\.|music\.)?(youtube\.com/(watch\?\S*v=|shorts/)|youtu\.be/)[\w-]{11}\S*$""").matches(url.trim())

@Composable
private fun GetSongDialog(
    t: MissingTrack, busy: Boolean, onDismiss: () -> Unit, onSources: (List<String>?) -> Unit,
    onLink: (String) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(listOfNotNull(t.artistLine, t.album).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = TuneColors.TextMuted)
                Spacer(Modifier.height(12.dp))
                OptionButton("Soulseek, then YouTube", "Best quality first (MP3 320 or FLAC)", !busy) { onSources(null) }
                OptionButton("YouTube only", "Fast; MP3 converted from the video", !busy) { onSources(listOf("youtube")) }
                OptionButton("Soulseek only", "Waits for another user to share it", !busy) { onSources(listOf("soulseek")) }
                Spacer(Modifier.height(10.dp))
                Text("Wrong song downloaded? Paste the right YouTube link:", style = MaterialTheme.typography.bodySmall,
                    color = TuneColors.TextMuted)
                OutlinedTextField(link, { link = it }, singleLine = true, placeholder = { Text("https://youtu.be/…") },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onLink(link) }, enabled = isYoutubeLink(link) && !busy) { Text("Use this link") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun OptionButton(title: String, subtitle: String, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHighest)
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
    }
}

private fun <T> androidx.compose.foundation.lazy.LazyListScope.rows(
    state: Loadable<Rows<T>>, empty: String, onMore: () -> Unit, row: @Composable (T) -> Unit,
) {
    when (state) {
        Loadable.Loading -> item { LinearProgressIndicator(color = TuneColors.Accent, modifier = Modifier.fillMaxWidth().padding(16.dp)) }
        is Loadable.Error -> item { Note(state.message, TuneColors.Error) }
        is Loadable.Ready -> {
            if (state.data.items.isEmpty()) item { Note(empty) }
            items(state.data.items) { row(it) }
            if (state.data.items.size < state.data.total) item {
                TextButton(onClick = onMore, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("Show more (${state.data.total - state.data.items.size} left)")
                }
            }
        }
    }
}

@Composable
private fun SummaryBlock(s: MissingSummary, onState: (String?) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(TuneColors.SurfaceHigh).padding(16.dp)) {
        Text(summaryLine(s), style = MaterialTheme.typography.titleMedium)
        Text("${s.librarySongs} songs on your server · ${s.duplicates} with duplicate copies",
            style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Stat("${s.matched}", "In library", TuneColors.Accent, onClick = null) }
            item { Stat("${s.states["needs_review"] ?: 0}", "Review", Color(0xFFFFC862)) { onState("needs_review") } }
            item { Stat("${inProgressCount(s)}", "Downloading", TuneColors.Text) { onDownloads() } }
            item { Stat("${s.states["missing"] ?: s.states["not_checked"] ?: 0}", "Not downloaded", TuneColors.TextFaint) { onState("missing") } }
            item { Stat("${s.states["unavailable"] ?: 0}", "Not found", TuneColors.TextMuted) { onState("unavailable") } }
            item { Stat("${s.states["failed"] ?: 0}", "Failed", TuneColors.Error) { onState("failed") } }
        }
        Text("Downloads come from Soulseek first, then YouTube. Tune never swaps in a different recording: a song only " +
            "plays once the downloaded file matches it.", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint,
            modifier = Modifier.padding(top = 8.dp))
        TextButton(onClick = onDownloads, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("See downloads")
        }
    }
}

@Composable
private fun Stat(value: String, label: String, color: Color, onClick: (() -> Unit)?) {
    Column(Modifier.clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHighest)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, small: Boolean = false, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick,
        label = { Text(label, style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = TuneColors.Accent, selectedLabelColor = TuneColors.Background))
}

@Composable
private fun Note(text: String, color: Color = TuneColors.TextMuted) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun StateText(state: String, detail: String?) {
    val (label, color) = missingStateLabel(state)
    Text(label, style = MaterialTheme.typography.labelMedium, color = color)
    detail?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AlbumRow(a: MissingAlbum, admin: Boolean, busy: Boolean, onAcquire: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
        RemoteImage(a.image, Modifier.size(56.dp), placeholder = Icons.Rounded.Album)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.album ?: "Unknown album", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (a.liked > 0) { Icon(Icons.Rounded.Favorite, "Has liked songs", tint = TuneColors.Accent, modifier = Modifier.size(12.dp)); Spacer(Modifier.width(4.dp)) }
                Text("${a.artist} · ${a.missing} of ${a.tracks} songs missing", style = MaterialTheme.typography.bodySmall,
                    color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            StateText(a.state, null)
        }
        if (admin && albumDownloadable(a) > 0) {
            OutlinedButton(onClick = onAcquire, enabled = !busy, modifier = Modifier.padding(start = 8.dp)) {
                Text(if (busy) "…" else "Download", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ArtistRow(a: MissingArtist, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(a.image, Modifier.size(52.dp), shape = CircleShape, placeholder = Icons.Rounded.Person)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.artist, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${a.missing} of ${a.tracks} songs missing · ${a.albumCount} album(s)", style = MaterialTheme.typography.bodySmall,
                color = TuneColors.TextMuted, maxLines = 1)
        }
        val (label, color) = missingStateLabel(a.state)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}

@Composable
private fun SongRow(
    t: MissingTrack, admin: Boolean, busy: String?,
    onApprove: (MissingTrack, MatchCandidate) -> Unit, onReject: (MissingTrack, MatchCandidate) -> Unit,
    onPick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clickable(enabled = admin && t.state != "in_library", onClick = onPick)
        .padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            RemoteImage(t.image, Modifier.size(48.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (t.liked) { Icon(Icons.Rounded.Favorite, "Liked on Spotify", tint = TuneColors.Accent, modifier = Modifier.size(12.dp)); Spacer(Modifier.width(4.dp)) }
                    Text(listOfNotNull(t.artistLine, t.album).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                StateText(t.state, t.detail)
                if (t.duplicates > 0) Text("${t.duplicates} other copies in your library", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint)
            }
            if (admin && canGetSong(t.state)) {
                TextButton(onClick = onPick, enabled = busy == null) {
                    Text(if (busy == "song:${t.spotifyId}") "…" else "Download", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (t.state == "needs_review") t.candidates.forEach { c ->
            Row(Modifier.padding(start = 60.dp, top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHigh)
                .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your copy: ${c.title ?: "?"}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(c.artist, c.album).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    confidenceLabel(c.score, "fuzzy")?.let { Text("Similarity $it", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFC862)) }
                }
                if (admin) {
                    val working = busy == "review:${t.spotifyId}"
                    TextButton(onClick = { onReject(t, c) }, enabled = busy == null) { Text("Not it", color = TuneColors.TextMuted) }
                    TextButton(onClick = { onApprove(t, c) }, enabled = busy == null) { Text(if (working) "…" else "Same song") }
                }
            }
        }
    }
}
