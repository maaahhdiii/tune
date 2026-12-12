package app.tune.music.ui.genre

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Album
import app.tune.music.data.api.Song
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.LocalBottomBarPadding
import app.tune.music.ui.collection.MixArt
import app.tune.music.ui.collection.MixPreview
import app.tune.music.ui.collection.mixArtistLine
import app.tune.music.ui.common.CardItem
import app.tune.music.ui.common.CardRow
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.SongRow
import app.tune.music.ui.player.SongActionsSheet
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import kotlin.math.abs

data class GenreData(val albums: List<Album>, val songs: List<Song>) {
    /** Artists of the genre's albums, the ones with the most albums first. */
    val artists: List<Pair<String, String>> = albums.filter { it.artistId != null && !it.artist.isNullOrBlank() }
        .groupBy { it.artistId!! }.entries.sortedByDescending { it.value.size }
        .map { (id, list) -> id to list.first().artist!! }
}

@HiltViewModel
class GenreViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val repo: MusicRepository,
    val player: PlayerController,
) : LoadViewModel<GenreData>() {
    val genre: String = checkNotNull(saved["name"])
    val mixId = "genre:$genre"
    init { load() }
    override suspend fun fetch() = coroutineScope {
        val albums = async { repo.albumList("byGenre", 200, genre = genre) }
        val songs = async { runCatching { repo.randomSongs(30, genre) }.getOrDefault(emptyList()) }
        GenreData(albums.await(), songs.await())
    }
}

/** A genre page like Spotify's: a big coloured header, then rows of what's in it. */
@Composable
fun GenreScreen(vm: GenreViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    val player by vm.player.state.collectAsStateWithLifecycle()
    val color = TuneColors.Tiles[abs(vm.genre.hashCode()) % TuneColors.Tiles.size]
    var showAllSongs by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Song?>(null) }
    val context = "GENRE:${vm.genre}"

    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(color, TuneColors.Background), endY = 900f))) {
        Box(Modifier.fillMaxWidth().statusBarsPadding().height(150.dp)) {
            IconButton(onClick = { nav.back() }, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(vm.genre, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.03).em, lineHeight = 1.05.em,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 8.dp))
        }
        LoadableContent(state, onRetry = vm::load) { data ->
            if (data.albums.isEmpty() && data.songs.isEmpty()) {
                MessageBox("Nothing in ${vm.genre} yet", "Songs tagged ${vm.genre} show up here once they're in your library.")
                return@LoadableContent
            }
            val mix = remember(data) {
                MixPreview(vm.mixId, data.albums.mapNotNull { it.coverArt }.distinct().shuffled().take(4),
                    MixPreview.byCount(data.albums.mapNotNull { it.artist }))
            }
            val songs = if (showAllSongs) data.songs else data.songs.take(5)
            fun play(i: Int = 0, shuffle: Boolean = false) =
                vm.player.play(data.songs, i, shuffle, contextName = vm.genre, contextId = context)

            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 16.dp)) {
                item {
                    SectionHeader("Made for you")
                    MixHero(mix, onOpen = { nav.mix(vm.mixId) },
                        playing = player.contextId == context && player.isPlaying,
                        onPlay = { if (player.contextId == context) vm.player.togglePlay() else play(shuffle = true) })
                }
                if (data.songs.isNotEmpty()) {
                    item { SectionHeader("Songs") }
                    itemsIndexed(songs, key = { i, s -> "$i-${s.id}" }) { i, song ->
                        SongRow(song, isCurrent = player.current?.id == song.id, onClick = { play(i) }, onMore = { menuFor = song })
                    }
                    if (data.songs.size > 5) item {
                        Text(if (showAllSongs) "Show less" else "See more", fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            color = TuneColors.TextMuted,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(4.dp))
                                .clickable { showAllSongs = !showAllSongs }.padding(4.dp))
                    }
                }
                if (data.albums.isNotEmpty()) item {
                    SectionHeader("Albums")
                    CardRow(data.albums.map { a -> CardItem(a.id, a.name, a.artist, a.coverArt) { nav.album(a.id) } })
                }
                if (data.artists.isNotEmpty()) item {
                    SectionHeader("Artists")
                    CardRow(data.artists.map { (id, name) -> CardItem(id, name, "Artist", "ar-$id", circle = true) { nav.artist(id) } }, 130.dp)
                }
            }
        }
    }
    menuFor?.let { song -> SongActionsSheet(song, onDismiss = { menuFor = null }) }
}

/** The genre's mix: its cover, who's in it, and a play button. */
@Composable
private fun MixHero(mix: MixPreview, onOpen: () -> Unit, playing: Boolean, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(8.dp))
        .background(TuneColors.SurfaceHigh).clickable(onClick = onOpen).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        MixArt(mix.id, mix.covers, Modifier.size(104.dp), titleSize = 15.sp, cornerMark = 14.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(app.tune.music.ui.collection.Mixes.title(mix.id), fontSize = 17.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(mixArtistLine(mix.artists) ?: "A fresh shuffle from your library", style = MaterialTheme.typography.bodyMedium,
                color = TuneColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        CircleIcon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", 48.dp,
            TuneColors.Accent, TuneColors.Background, onClick = onPlay)
    }
}
