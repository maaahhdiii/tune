package app.tune.music.ui.create

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.player.NamePlaylistDialog
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CreateViewModel @Inject constructor(
    private val repo: MusicRepository,
    private val player: PlayerController,
) : ViewModel() {
    fun createPlaylist(name: String, open: (String) -> Unit) = viewModelScope.launch {
        try {
            val p = repo.createPlaylist(name)
            if (p != null) { player.messages.tryEmit("Created “$name”"); open(p.id) }
            else player.messages.tryEmit("Couldn't create the playlist")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            player.messages.tryEmit("Couldn't create the playlist: ${e.userMessage()}")
        }
    }
}

/**
 * The bottom bar's Create, like Spotify's: a rounded card floating above the bar, over the dimmed screen.
 * [onDone] closes it.
 */
@Composable
fun CreateCard(onDone: () -> Unit, vm: CreateViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    var naming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
        .clip(RoundedCornerShape(12.dp)).background(TuneColors.SurfaceHigh).padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(TuneColors.SurfaceHighest), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, tint = TuneColors.TextMuted, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Playlist", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Create a playlist with songs", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted)
            }
        }
        Row(Modifier.fillMaxWidth().clickable { onDone(); nav.prompt() }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(TuneColors.SurfaceHighest), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = TuneColors.TextMuted, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Playlist from a prompt", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Describe it, Tune picks the songs", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted)
            }
        }
    }
    if (naming) {
        NamePlaylistDialog("Give your playlist a name", "My playlist", onDismiss = { naming = false; onDone() }) { name ->
            naming = false
            onDone()
            vm.createPlaylist(name) { id -> nav.playlist(id) }
        }
    }
}
