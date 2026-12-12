package app.tune.music.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Genre
import app.tune.music.data.api.Song
import app.tune.music.data.local.SearchDao
import app.tune.music.data.local.SearchEntry
import app.tune.music.data.search.MergedSearch
import app.tune.music.data.search.SearchMerger
import app.tune.music.data.search.TextFold
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CardItem
import app.tune.music.ui.common.CardRow
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.RemoteImage
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.pressable
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.player.SongActionsSheet
import app.tune.music.ui.spotify.TrackActionsViewModel
import app.tune.music.ui.spotify.TrackStatusSheet
import app.tune.music.ui.spotify.availability
import app.tune.music.ui.spotify.canDownload
import app.tune.music.ui.theme.TuneColors
import app.tune.music.ui.common.ProfileAvatar
import app.tune.music.ui.common.PageTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

/** What the search screen shows for the current query. */
data class SearchUi(
    val result: MergedSearch,
    val loadingMore: Boolean = false,
    /** Set when Spotify couldn't be searched (only songs you have are shown). */
    val remoteError: String? = null,
) {
    val canLoadMore get() = result.next != null
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repo: MusicRepository,
    private val server: TuneServerRepository,
    val player: PlayerController,
    private val searches: SearchDao,
    sessions: app.tune.music.data.session.SessionManager,
) : ViewModel() {
    val username: String = sessions.active?.username.orEmpty()
    val query = MutableStateFlow("")
    val genres = MutableStateFlow<Loadable<List<Genre>>>(Loadable.Loading)
    val history: StateFlow<List<SearchEntry>> = searches.recent().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val genreCovers = MutableStateFlow<Map<String, String?>>(emptyMap())

    private val _ui = MutableStateFlow<Loadable<SearchUi>?>(null)
    val ui: StateFlow<Loadable<SearchUi>?> = _ui.asStateFlow()
    private var moreJob: Job? = null

    fun saveQuery(q: String = query.value) {
        val t = q.trim()
        if (t.length >= 2) viewModelScope.launch { searches.add(SearchEntry(t, System.currentTimeMillis())) }
    }
    fun forget(q: String) = viewModelScope.launch { searches.remove(q) }
    fun clearHistory() = viewModelScope.launch { searches.clear() }

    fun loadGenreCover(genre: String) {
        if (genre in genreCovers.value) return
        genreCovers.value = genreCovers.value + (genre to null)
        viewModelScope.launch {
            val cover = runCatching { repo.albumList("byGenre", 1, genre).firstOrNull()?.coverArt }.getOrNull()
            genreCovers.value = genreCovers.value + (genre to cover)
        }
    }

    /** Searches Spotify (through the Tune server), like Spotify does. Obsolete queries are cancelled. */
    private suspend fun runSearch(q: String): Loadable<SearchUi> = try {
        val r = server.search(q)
        Loadable.Ready(SearchUi(SearchMerger.merge(q, r),
            remoteError = r.catalogError?.takeIf { !r.catalog }?.let { "Spotify couldn't be searched ($it). Showing songs you have." }))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Loadable.Error(e.userMessage())
    }

    private val search = query
        .map { it.trim() }
        .debounce(300)
        .distinctUntilChanged()
        .flatMapLatest { q ->
            if (q.isEmpty()) flowOf<Loadable<SearchUi>?>(null)
            else flow<Loadable<SearchUi>?> { emit(Loadable.Loading); emit(runSearch(q)) }
        }

    fun loadMoreSongs() {
        val current = (_ui.value as? Loadable.Ready)?.data ?: return
        val next = current.result.next ?: return
        if (current.loadingMore || moreJob?.isActive == true) return
        val q = current.result.query
        _ui.value = Loadable.Ready(current.copy(loadingMore = true))
        moreJob = viewModelScope.launch {
            val page = runCatching { server.search(q, offset = next) }
            page.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            val latest = (_ui.value as? Loadable.Ready)?.data ?: return@launch
            if (latest.result.query != q) return@launch
            _ui.value = Loadable.Ready(page.getOrNull()?.let { latest.copy(result = SearchMerger.append(latest.result, it), loadingMore = false) }
                ?: latest.copy(loadingMore = false))
        }
    }

    /** Plays [t] and queues the other playable songs of the results after it. */
    fun playTrack(data: MergedSearch, t: SpotifyTrack) {
        val list = data.playable
        val i = list.indexOfFirst { it.first.spotifyId == t.spotifyId }
        if (i >= 0) playSongs(list.map { it.second }, i)
    }

    fun playSongs(songs: List<Song>, index: Int) {
        saveQuery()
        player.play(songs, index, contextName = "Search \"${query.value.trim()}\"")
    }

    init {
        loadGenres()
        viewModelScope.launch { search.collect { _ui.value = it } }
    }

    /** Searches the current query again (e.g. after a download started, to show its state). */
    fun refresh() {
        val q = query.value.trim()
        if (q.isEmpty()) return
        viewModelScope.launch {
            val r = runSearch(q) as? Loadable.Ready ?: return@launch
            val cur = (_ui.value as? Loadable.Ready)?.data ?: return@launch
            if (query.value.trim() != q || cur.result.query != q) return@launch
            // keep the extra pages already loaded; refresh the states of the songs on the first page
            val fresh = r.data.result.tracks.associateBy { it.spotifyId }
            _ui.value = Loadable.Ready(cur.copy(result = cur.result.copy(tracks = cur.result.tracks.map { fresh[it.spotifyId] ?: it })))
        }
    }

    fun loadGenres() {
        viewModelScope.launch {
            genres.value = try { Loadable.Ready(repo.genres()) } catch (e: Exception) { Loadable.Error(e.userMessage()) }
        }
    }
}

// ============================================================ UI

@Composable
fun HighlightText(text: String, query: String, style: TextStyle, color: Color = TuneColors.Text,
                  modifier: Modifier = Modifier, maxLines: Int = 1) {
    val accent = TuneColors.Accent
    val annotated: AnnotatedString = remember(text, query, accent) {
        val ranges = TextFold.highlights(text, query)
        buildAnnotatedString {
            append(text)
            ranges.forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = accent), it.first, it.last + 1) }
        }
    }
    Text(annotated, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier)
}

@Composable
private fun StatusChip(label: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(color.copy(alpha = 0.18f)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

/** Label for a Spotify track's availability (see [availability]); playable ones read "In your library". */
fun trackStatusLabel(t: SpotifyTrack): Pair<String, Color> = availability(t).let { a ->
    if (a.label.isEmpty()) "In your library" to TuneColors.Accent else a.label to a.color
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(vm: SearchViewModel = hiltViewModel()) {
    val query by vm.query.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val genres by vm.genres.collectAsStateWithLifecycle()
    val current by vm.player.state.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val covers by vm.genreCovers.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    val focus = LocalFocusManager.current
    var menuFor by remember { mutableStateOf<Song?>(null) }
    var missing by remember { mutableStateOf<SpotifyTrack?>(null) }
    val trackActions: TrackActionsViewModel = hiltViewModel()
    val admin by trackActions.admin.collectAsStateWithLifecycle()
    val busy by trackActions.busy.collectAsStateWithLifecycle()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
        item {
            Row(Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(vm.username, onClick = { nav.profile() })
                Spacer(Modifier.width(12.dp))
                PageTitle("Search")
            }
        }
        item {
            TextField(
                value = query, onValueChange = { vm.query.value = it },
                placeholder = { Text("What do you want to listen to?", fontWeight = FontWeight.SemiBold, fontSize = 15.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Rounded.Close, "Clear search") } },
                singleLine = true, shape = RoundedCornerShape(6.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.saveQuery(); focus.clearFocus() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = TuneColors.Text, unfocusedContainerColor = TuneColors.Text,
                    focusedTextColor = TuneColors.Background, unfocusedTextColor = TuneColors.Background,
                    focusedPlaceholderColor = Color(0xFF535353), unfocusedPlaceholderColor = Color(0xFF535353),
                    focusedLeadingIconColor = TuneColors.Background, unfocusedLeadingIconColor = TuneColors.Background,
                    focusedTrailingIconColor = TuneColors.Background, unfocusedTrailingIconColor = TuneColors.Background,
                    focusedIndicatorColor = TuneColors.Text, unfocusedIndicatorColor = TuneColors.Text,
                    cursorColor = TuneColors.AccentDim,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }

        when (val state = ui) {
            null -> {
                if (history.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Recent searches", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.clearHistory() }) { Text("Clear", color = TuneColors.TextMuted) }
                        }
                    }
                    items(history, key = { "h" + it.query }) { h ->
                        Row(Modifier.fillMaxWidth().clickable { vm.query.value = h.query; vm.saveQuery(h.query) }
                            .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.History, null, tint = TuneColors.TextMuted)
                            Spacer(Modifier.width(16.dp))
                            Text(h.query, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { vm.forget(h.query) }) { Icon(Icons.Rounded.Close, "Remove ${h.query}", tint = TuneColors.TextMuted) }
                        }
                    }
                }
                // Spotify puts the tiles straight under the search box
                item { Spacer(Modifier.height(if (history.isEmpty()) 12.dp else 8.dp)) }
                when (val g = genres) {
                    Loadable.Loading -> item { LoadingBox(Modifier.height(200.dp)) }
                    is Loadable.Error -> item { MessageBox("Couldn't load genres", g.message, Modifier.height(260.dp), action = "Try again" to vm::loadGenres) }
                    is Loadable.Ready -> {
                        if (g.data.isEmpty()) item {
                            Text("Genres appear here once your library has music.", color = TuneColors.TextMuted,
                                modifier = Modifier.padding(horizontal = 16.dp))
                        }
                        items(g.data.chunked(2)) { pair ->
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                pair.forEach { genre ->
                                    val color = TuneColors.Tiles[abs(genre.value.hashCode()) % TuneColors.Tiles.size]
                                    LaunchedEffect(genre.value) { vm.loadGenreCover(genre.value) }
                                    // Spotify's tile: bold name top left, a tilted cover poking out bottom right
                                    Box(Modifier.weight(1f).height(92.dp).clip(RoundedCornerShape(6.dp)).background(color)
                                        .pressable(haptic = false) { nav.genre(genre.value) }) {
                                        covers[genre.value]?.let { cover ->
                                            CoverImage(cover, Modifier.size(62.dp).align(Alignment.BottomEnd)
                                                .offset(x = 14.dp, y = 6.dp).rotate(25f), sizePx = 150, shape = RoundedCornerShape(4.dp))
                                        }
                                        Text(genre.value, fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 19.sp, color = Color.White,
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(0.72f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            Loadable.Loading -> item { LoadingBox(Modifier.height(240.dp)) }
            is Loadable.Error -> item {
                MessageBox("Search failed", state.message, Modifier.height(280.dp), action = "Try again" to {
                    val q = vm.query.value; vm.query.value = ""; vm.query.value = q
                })
            }
            is Loadable.Ready -> {
                val s = state.data
                val data = s.result
                val q = data.query

                s.remoteError?.let { msg ->
                    item { Text(msg, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                }
                if (data.isEmpty) {
                    item { MessageBox("No results for \"$q\"", "Check the spelling, or try fewer or different words.",
                        Modifier.height(320.dp), icon = Icons.Rounded.SearchOff) }
                }

                // ---- top result: an artist named like the query, else Spotify's best song
                val topArtist = data.topArtist
                val topTrack = data.topTrack
                if (topArtist != null || topTrack != null) item {
                    SectionHeader("Top result")
                    val topSong = topTrack?.local?.takeIf { topTrack.playable }?.toSong()
                    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHigh)
                        .pressable(haptic = false) {
                            vm.saveQuery()
                            when {
                                topArtist != null -> nav.spotifyArtist(topArtist.spotifyId)
                                topSong != null -> vm.playTrack(data, topTrack)
                                topTrack != null -> missing = topTrack
                            }
                        }.padding(16.dp)) {
                        if (topArtist != null) RemoteImage(topArtist.image, Modifier.size(92.dp), shape = CircleShape, placeholder = Icons.Rounded.Person)
                        else if (topTrack != null) RemoteImage(topTrack.image, Modifier.size(92.dp))
                        Spacer(Modifier.height(14.dp))
                        val (title, sub) = if (topArtist != null) topArtist.name to "Artist"
                            else topTrack!!.title to "Song · ${topTrack.artistLine}"
                        HighlightText(title, q, MaterialTheme.typography.headlineSmall, maxLines = 2)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sub, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, modifier = Modifier.weight(1f, fill = false))
                            if (topArtist == null && topTrack != null && topSong == null) {
                                val (label, color) = trackStatusLabel(topTrack)
                                Spacer(Modifier.width(8.dp)); StatusChip(label, color)
                            }
                        }
                    }
                }

                // ---- songs, in Spotify's order: yours play, the others can be downloaded (Soulseek, then YouTube)
                if (data.tracks.isNotEmpty()) {
                    item { SectionHeader("Songs") }
                    items(data.tracks, key = { "t" + it.spotifyId }) { t ->
                        val song = t.local?.takeIf { t.playable }?.toSong()
                        if (song != null) {
                            SearchSongRow(t, song, q, isCurrent = current.current?.id == song.id,
                                onClick = { vm.playTrack(data, t) }, onMore = { menuFor = song })
                        } else {
                            MissingTrackRow(t, q, canGet = admin == true && canDownload(t), busy = busy,
                                onDownload = { vm.saveQuery(); trackActions.download("track", t.spotifyId) { vm.refresh() } }) {
                                vm.saveQuery(); missing = t
                            }
                        }
                    }
                    if (s.canLoadMore) item {
                        LaunchedEffect(data.tracks.size) { /* auto-load when the end comes into view */ vm.loadMoreSongs() }
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            if (s.loadingMore) LoadingBox(Modifier.height(48.dp))
                            else TextButton(onClick = vm::loadMoreSongs) { Text("Show more songs") }
                        }
                    }
                }
                if (data.artists.isNotEmpty()) item {
                    SectionHeader("Artists")
                    CardRow(data.artists.map { a -> CardItem("sp" + a.spotifyId, a.name, "Artist", null, circle = true, imageUrl = a.image) {
                        vm.saveQuery(); nav.spotifyArtist(a.spotifyId) } }, 120.dp)
                }
                if (data.albums.isNotEmpty()) item {
                    SectionHeader("Albums")
                    CardRow(data.albums.map { a -> CardItem("sp" + a.spotifyId, a.name,
                        listOfNotNull(a.year, a.artists.firstOrNull()).joinToString(" · "), null, imageUrl = a.image) {
                        vm.saveQuery(); nav.spotifyAlbum(a.spotifyId) } })
                }
                // people's public playlists, like Spotify's "Playlists" results
                if (data.playlists.isNotEmpty()) item {
                    SectionHeader("Playlists")
                    CardRow(data.playlists.map { p -> CardItem("pl" + p.spotifyId, p.name,
                        p.owner?.let { "By $it" } ?: "Playlist", null, imageUrl = p.image) {
                        vm.saveQuery(); nav.spotifyPlaylist(p.spotifyId) } })
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }

    menuFor?.let { SongActionsSheet(it, onDismiss = { menuFor = null }) }
    missing?.let { t ->
        TrackStatusSheet(t, trackActions, onDismiss = { missing = null }, onChanged = { vm.refresh() },
            onAlbum = nav::spotifyAlbum, onArtist = nav::spotifyArtist)
    }
}

@Composable
private fun SearchSongRow(t: SpotifyTrack, song: Song, q: String, isCurrent: Boolean, onClick: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (t.image != null) RemoteImage(t.image, Modifier.size(48.dp)) else CoverImage(song.coverArt, Modifier.size(48.dp), sizePx = 120)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            HighlightText(t.title, q, MaterialTheme.typography.bodyLarge, color = if (isCurrent) TuneColors.Accent else TuneColors.Text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.liked) {
                    Icon(Icons.Rounded.Favorite, "Liked on Spotify", tint = TuneColors.Accent, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                }
                HighlightText(listOfNotNull(t.artistLine, t.album).joinToString(" · "), q,
                    MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, modifier = Modifier.weight(1f, fill = false))
            }
        }
        IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, "More options for ${t.title}", tint = TuneColors.TextMuted) }
    }
}

@Composable
private fun MissingTrackRow(t: SpotifyTrack, q: String, canGet: Boolean, busy: Boolean, onDownload: () -> Unit, onClick: () -> Unit) {
    val (label, color) = trackStatusLabel(t)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(t.image, Modifier.size(48.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            HighlightText(t.title, q, MaterialTheme.typography.bodyLarge, color = TuneColors.TextMuted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.liked) { Icon(Icons.Rounded.Favorite, "Liked on Spotify", tint = TuneColors.TextFaint, modifier = Modifier.size(12.dp)); Spacer(Modifier.width(4.dp)) }
                HighlightText(listOfNotNull(t.artistLine, t.album).joinToString(" · "), q, MaterialTheme.typography.bodySmall,
                    color = TuneColors.TextFaint, modifier = Modifier.weight(1f, fill = false))
            }
            Spacer(Modifier.height(2.dp))
            StatusChip(label, color)
            t.progress?.takeIf { t.state == "downloading" }?.let { p ->
                LinearProgressIndicator(progress = { p.toFloat() }, color = TuneColors.Accent, trackColor = TuneColors.SurfaceHighest,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, end = 12.dp).height(2.dp))
            }
        }
        if (canGet) IconButton(onClick = onDownload, enabled = !busy) {
            Icon(Icons.Rounded.CloudDownload, "Download ${t.title}", tint = TuneColors.Accent)
        }
    }
}
