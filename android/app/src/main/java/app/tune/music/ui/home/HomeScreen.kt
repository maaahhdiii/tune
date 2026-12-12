package app.tune.music.ui.home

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Album
import app.tune.music.data.api.Artist
import app.tune.music.data.api.Genre
import app.tune.music.data.api.Playlist
import app.tune.music.data.local.HistoryDao
import app.tune.music.data.local.PlayEvent
import app.tune.music.data.session.SessionManager
import app.tune.music.ui.AppNav
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.collection.Mixes
import app.tune.music.ui.common.CardItem
import app.tune.music.ui.common.CardRow
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.RemoteImage
import app.tune.music.data.tune.Acquisition
import app.tune.music.data.tune.HomeFeed
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.ui.missing.playlistStatusLine
import app.tune.music.ui.missing.missingStateLabel
import app.tune.music.ui.spotify.AlbumCard
import app.tune.music.ui.spotify.ArtistCard
import app.tune.music.ui.spotify.PlaylistCard
import app.tune.music.ui.spotify.availability
import app.tune.music.ui.spotify.canPlay
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.Pill
import app.tune.music.ui.common.ProfileAvatar
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.pressable
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import app.tune.music.ui.common.Loadable
import javax.inject.Inject

data class HomeData(
    val recentlyPlayed: List<PlayEvent>,
    val recentAlbums: List<Album>,
    val newest: List<Album>,
    val frequent: List<Album>,
    val random: List<Album>,
    val playlists: List<Playlist>,
    val likedCount: Int,
    val topGenres: List<Genre>,
    val suggestedArtists: List<Artist>,
    val hasRepeat: Boolean,
    /** The Spotify library and acquisitions from the Tune server (null if it couldn't be reached). */
    val spotify: HomeFeed? = null,
    /** "Made for you": each mix with a few of its covers and artists. */
    val mixes: List<app.tune.music.ui.collection.MixPreview> = emptyList(),
) {
    val isEmpty get() = newest.isEmpty() && playlists.isEmpty() && (spotify == null || spotify.playlists.isEmpty() && spotify.liked.total == 0)
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repo: MusicRepository,
    private val history: HistoryDao,
    private val server: TuneServerRepository,
    private val dailyMixes: app.tune.music.data.mixes.DailyMixes,
    private val listens: app.tune.music.data.listening.ListenUploader,
    val whatsNew: app.tune.music.data.library.WhatsNew,
    sessions: SessionManager,
    val player: app.tune.music.player.PlayerController,
) : LoadViewModel<HomeData>() {
    val username: String = sessions.active?.username.orEmpty()
    init {
        load()
        listens.schedule(3_000)     // what was played offline or before this version
        // While albums are being fetched, keep "Getting for you" and the Spotify sections current (no pull-to-refresh needed).
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(20_000)
                val cur = (state.value as? Loadable.Ready)?.data?.spotify ?: continue
                if (cur.acquisitions.none { it.status in LIVE_ACQUISITION }) continue
                runCatching { server.home() }.getOrNull()?.let { fresh -> updateReady { it.copy(spotify = fresh) } }
            }
        }
    }

    override suspend fun fetch(): HomeData = coroutineScope {
        val recent = async { repo.albumList("recent", 12) }
        val newest = async { repo.albumList("newest", 12) }
        val frequent = async { repo.albumList("frequent", 16) }
        val random = async { repo.albumList("random", 12) }
        val playlists = async { repo.playlists() }
        val starred = async { runCatching { repo.starred() }.getOrNull() }
        launch { repo.refreshSpotifyLiked() }
        val genres = async { runCatching { repo.genres() }.getOrDefault(emptyList()) }
        val artists = async { runCatching { repo.artists() }.getOrDefault(emptyList()) }
        val spotify = async { runCatching { server.home() }.getOrNull() }
        val played = history.recent(40).first().distinctBy { it.albumId ?: it.songId }.take(10)
        val made = async { runCatching { dailyMixes.today() }.getOrDefault(emptyList()) }
        val topGenres = genres.await().take(6)

        // Suggest artists that appear in your most-played albums but that you don't follow-play already… plus some you haven't heard lately.
        val frequentArtistIds = frequent.await().mapNotNull { it.artistId }.toSet()
        val allArtists = artists.await()
        val suggested = (allArtists.filter { it.id in frequentArtistIds } +
            allArtists.filter { it.id !in frequentArtistIds }.shuffled().take(6)).distinctBy { it.id }.take(10)

        // Spotify's "Made for you": Daily Mixes, Discover Weekly, Release Radar, On Repeat
        val mixes = made.await().map { app.tune.music.ui.collection.MixPreview.of(it.id, it.songs) }
        HomeData(played, recent.await(), newest.await(), frequent.await(), random.await(), playlists.await(),
            starred.await()?.song?.size ?: 0, topGenres, suggested, mixes.any { it.id == "repeat" }, spotify.await(), mixes)
    }
}

/** Acquisition statuses that still change (Home refreshes itself while any is shown). */
val LIVE_ACQUISITION = setOf("pending", "searching", "downloading", "awaiting_import", "importing")


private enum class HomeFilter(val label: String) { ALL("All"), MUSIC("Music"), PLAYLISTS("Playlists") }

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: HomeViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    var filter by rememberSaveable { mutableStateOf(HomeFilter.ALL) }
    val playing by vm.player.state.collectAsStateWithLifecycle()
    var refreshing by remember { mutableStateOf(false) }
    if (state !is app.tune.music.ui.common.Loadable.Loading) refreshing = false

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { refreshing = true; vm.load() }) {
        LazyColumn(Modifier.fillMaxSize().background(TuneColors.Background), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
            item {
                // Spotify's top row: your profile picture, then the filter pills, and What's New's bell
                val seenAt by vm.whatsNew.seenAt.collectAsStateWithLifecycle()
                val newest = (state as? Loadable.Ready)?.data?.newest.orEmpty()
                val unseen = newest.any { app.tune.music.data.library.WhatsNew.isNew(it, seenAt) }
                Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                    LazyRow(Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        item {
                            ProfileAvatar(vm.username, onClick = { nav.profile() })
                            Spacer(Modifier.width(4.dp))
                        }
                        items(HomeFilter.entries.toList()) { f ->
                            Pill(f.label, filter == f) { filter = f }
                        }
                    }
                    androidx.compose.material3.IconButton(onClick = { nav.whatsNew() }, modifier = Modifier.padding(end = 4.dp, bottom = 4.dp)) {
                        Box {
                            Icon(androidx.compose.material.icons.Icons.Rounded.NotificationsNone,
                                if (unseen) "What's New, new music" else "What's New", tint = TuneColors.Text)
                            if (unseen) Box(Modifier.align(Alignment.TopEnd).size(9.dp).clip(CircleShape).background(TuneColors.Accent))
                        }
                    }
                }
            }
            item {
                LoadableContent(state, onRetry = vm::load) { data ->
                    if (data.isEmpty) {
                        MessageBox("Your library is empty",
                            "Add music to your server's library folder. It will appear here after Navidrome's next scan.",
                            icon = Icons.Rounded.LibraryMusic, modifier = Modifier.height(420.dp))
                    } else {
                        Column { HomeContent(data, nav, filter, playing.contextId) }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun HomeContent(data: HomeData, nav: AppNav, filter: HomeFilter, playingContext: String?) {
    val showMusic = filter != HomeFilter.PLAYLISTS
    val showPlaylists = filter != HomeFilter.MUSIC

    QuickGrid(data, nav, playingContext)

    val sp = data.spotify
    if (showMusic && data.recentlyPlayed.isNotEmpty()) {
        SectionHeader("Recents", action = "Show all" to { nav.mix("recent") })
        CardRow(data.recentlyPlayed.map { e ->
            CardItem(e.albumId ?: e.songId, e.album ?: e.title, e.artist, e.coverArt) {
                e.albumId?.let(nav::album) ?: nav.mix("recent")
            }
        }, cardSize = 104.dp)
    }

    if (sp != null && sp.acquisitions.isNotEmpty()) {
        SectionHeader("Getting for you")
        Carousel(sp.acquisitions) { a ->
            PlaylistCard(a.album, a.image, acquisitionLine(a), size = 132.dp) { a.spotifyAlbumId?.let(nav::spotifyAlbum) ?: nav.acquisition() }
        }
    }

    if (showPlaylists && sp != null && sp.playlists.isNotEmpty()) {
        SectionHeader("Your playlists")
        Carousel(sp.playlists) { p ->
            PlaylistCard(p.name, p.image, playlistStatusLine(p).first, icon = Icons.Rounded.LibraryMusic, size = 144.dp) { nav.spotifyPlaylist(p.spotifyId) }
        }
    }

    if (showMusic && sp != null && sp.recentlyPlayed.isNotEmpty()) {
        SectionHeader("Recently played on Spotify")
        Carousel(sp.recentlyPlayed) { t ->
            PlaylistCard(t.title, t.image, if (t.canPlay) t.artistLine else availability(t).label + " · " + t.artistLine, size = 120.dp) {
                t.spotifyAlbumId?.let(nav::spotifyAlbum)
            }
        }
    }

    if (showPlaylists && data.mixes.isNotEmpty()) {
        SectionHeader("Made for you")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(data.mixes, key = { it.id }) { m -> MixCard(m) { nav.mix(m.id) } }
        }
    }

    if (showMusic && sp != null && sp.albums.isNotEmpty()) {
        SectionHeader("Your albums")
        Carousel(sp.albums) { a -> AlbumCard(a, size = 144.dp) { nav.spotifyAlbum(a.spotifyId) } }
    }
    if (showMusic && sp != null && sp.artists.isNotEmpty()) {
        SectionHeader("Your artists")
        Carousel(sp.artists) { a -> ArtistCard(a.name, a.image, a.local?.let { "${it.tracks} songs on your server" } ?: "Artist") { nav.spotifyArtist(a.spotifyId) } }
    }

    fun albums(list: List<Album>) = list.map { a -> CardItem(a.id, a.name, a.artist, a.coverArt) { nav.album(a.id) } }
    if (showMusic && data.newest.isNotEmpty()) { SectionHeader("New on your server"); CardRow(albums(data.newest)) }
    if (showMusic && data.frequent.isNotEmpty()) { SectionHeader("Your top albums"); CardRow(albums(data.frequent)) }
    if (showPlaylists && data.playlists.isNotEmpty()) {
        SectionHeader("Server playlists")
        CardRow(data.playlists.map { p -> CardItem(p.id, p.name, app.tune.music.ui.collection.songCount(p.songCount ?: 0), p.coverArt) { nav.playlist(p.id) } })
    }
    if (showMusic && data.suggestedArtists.isNotEmpty()) {
        SectionHeader("Artists on your server")
        CardRow(data.suggestedArtists.map { a -> CardItem(a.id, a.name, "Artist", a.coverArt, circle = true) { nav.artist(a.id) } }, 130.dp)
    }
    if (showMusic && data.random.isNotEmpty()) { SectionHeader("Rediscover"); CardRow(albums(data.random)) }
}

/** A horizontal row of cards with the standard spacing. */
@Composable
private fun <T> Carousel(items: List<T>, card: @Composable (T) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(items) { card(it) }
    }
}

/** "Downloading 40%", "Searching", "Imported"… for an album being acquired. */
fun acquisitionLine(a: Acquisition): String =
    (if (a.status == "imported") "Saved" else missingStateLabel(a.status).first) + (a.progress?.takeIf { a.status == "downloading" }?.let { " ${(it * 100).toInt()}%" } ?: "") +
        " · " + a.artist

/** Spotify's Liked Songs cover: purple to mint. */
val LikedGradient = Brush.linearGradient(listOf(Color(0xFF4A1FE8), Color(0xFF8A7CF5), Color(0xFFB9E8D6)))

@Composable
private fun QuickGrid(data: HomeData, nav: AppNav, playingContext: String?) {
    data class Quick(val key: String, val title: String, val cover: String?, val context: String?, val liked: Boolean = false,
                     val image: String? = null, val onClick: () -> Unit)
    val sp = data.spotify
    val quick = buildList {
        if (sp != null && sp.liked.total > 0) add(Quick("liked", "Liked Songs", null, "sp:liked:me", liked = true) { nav.spotifyLiked() })
        else if (data.likedCount > 0) add(Quick("liked", "Liked Songs", null, "LIKED:liked", liked = true) { nav.liked() })
        sp?.playlists?.take(5)?.forEach { add(Quick("s" + it.spotifyId, it.name, null, "sp:playlist:${it.spotifyId}", image = it.image) { nav.spotifyPlaylist(it.spotifyId) }) }
        data.playlists.take(3).forEach { add(Quick("p" + it.id, it.name, it.coverArt, "PLAYLIST:${it.id}") { nav.playlist(it.id) }) }
        data.recentAlbums.forEach { add(Quick("a" + it.id, it.name, it.coverArt, "ALBUM:${it.id}") { nav.album(it.id) }) }
    }.distinctBy { it.key }.take(8)

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        quick.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { q ->
                    Row(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(4.dp)).background(TuneColors.SurfaceHighest)
                        .pressable(haptic = false, onClick = q.onClick), verticalAlignment = Alignment.CenterVertically) {
                        if (q.liked) {
                            Box(Modifier.size(48.dp).background(LikedGradient), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Favorite, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        } else if (q.image != null) {
                            RemoteImage(q.image, Modifier.size(48.dp), shape = RoundedCornerShape(0.dp))
                        } else {
                            CoverImage(q.cover, Modifier.size(48.dp), sizePx = 150, shape = RoundedCornerShape(0.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(q.title, fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp, color = TuneColors.Text,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp))
                        if (q.context != null && q.context == playingContext) app.tune.music.ui.common.PlayingBars(Modifier.padding(end = 12.dp))
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MixCard(mix: app.tune.music.ui.collection.MixPreview, onClick: () -> Unit) {
    Column(Modifier.width(144.dp).pressable(haptic = false, onClick = onClick)) {
        app.tune.music.ui.collection.MixArt(mix.id, mix.covers, Modifier.size(144.dp), titleSize = 19.sp)
        Spacer(Modifier.height(8.dp))
        // Spotify's mix subtitle names who's in it
        Text(app.tune.music.ui.collection.mixArtistLine(mix.artists) ?: Mixes.description(mix.id).orEmpty(),
            style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
