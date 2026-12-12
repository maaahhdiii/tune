package app.tune.music.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Artist
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ArtistViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val repo: MusicRepository,
    private val player: PlayerController,
) : LoadViewModel<Artist>() {
    private val id: String = checkNotNull(saved["id"])
    init { load() }
    override suspend fun fetch() = repo.artist(id)

    /** Plays every song by the artist (newest albums first), optionally shuffled. */
    fun playAll(artist: Artist, shuffle: Boolean) {
        viewModelScope.launch {
            val songs = coroutineScope {
                artist.album.sortedByDescending { it.year ?: 0 }.take(12)
                    .map { async { runCatching { repo.album(it.id).song }.getOrDefault(emptyList()) } }
                    .awaitAll().flatten()
            }
            player.play(songs, shuffle = shuffle, contextName = artist.name, contextId = "ARTIST:${artist.id}")
        }
    }
}

@Composable
fun ArtistScreen(vm: ArtistViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    LoadableContent(state, onRetry = vm::load) { artist ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
            item {
                Box(Modifier.fillMaxWidth().height(320.dp)) {
                    CoverImage(artist.coverArt, Modifier.fillMaxSize(), sizePx = 900, shape = RoundedCornerShape(0.dp),
                        placeholder = Icons.Rounded.Person)
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent, TuneColors.Background))
                    ))
                    IconButton(onClick = { nav.back() }, modifier = Modifier.statusBarsPadding().padding(4.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                    }
                    Text(artist.name, style = MaterialTheme.typography.displaySmall, maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(16.dp))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${artist.album.size} albums", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.playAll(artist, shuffle = true) }) {
                        Icon(Icons.Rounded.Shuffle, "Shuffle play", tint = TuneColors.TextMuted, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    CircleIcon(Icons.Rounded.PlayArrow, "Play", 56.dp, TuneColors.Accent, TuneColors.Background,
                        onClick = { vm.playAll(artist, shuffle = false) })
                }
            }
            item {
                Text("Discography", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
            }
            items(artist.album.sortedByDescending { it.year ?: 0 }, key = { it.id }) { album ->
                Row(Modifier.fillMaxWidth().clickable { nav.album(album.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(album.coverArt, Modifier.size(72.dp), sizePx = 200)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(album.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(album.year?.toString(), app.tune.music.ui.collection.songCount(album.songCount ?: 0)).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
