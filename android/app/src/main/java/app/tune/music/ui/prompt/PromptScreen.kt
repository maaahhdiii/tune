package app.tune.music.ui.prompt

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.tune.PromptBody
import app.tune.music.data.tune.PromptResult
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.LocalBottomBarPadding
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.Pill
import app.tune.music.ui.common.SongRow
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.player.NamePlaylistDialog
import app.tune.music.ui.player.SongActionsSheet
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

val PROMPT_IDEAS = listOf("chill 90s rock", "upbeat songs for a road trip", "my favourites from this year",
    "rainy night jazz, 40 songs", "rock I haven't heard", "workout hip-hop")

sealed interface PromptState {
    data object Idle : PromptState
    data object Working : PromptState
    data class Done(val prompt: String, val result: PromptResult) : PromptState
    data class Failed(val message: String) : PromptState
}

@HiltViewModel
class PromptViewModel @Inject constructor(
    private val server: TuneServerRepository,
    private val repo: MusicRepository,
    val player: PlayerController,
) : ViewModel() {
    private val _state = MutableStateFlow<PromptState>(PromptState.Idle)
    val state = _state.asStateFlow()
    private var job: Job? = null

    fun make(prompt: String) {
        val p = prompt.trim()
        if (p.isEmpty()) return
        job?.cancel()
        _state.value = PromptState.Working
        job = viewModelScope.launch {
            _state.value = try {
                PromptState.Done(p, server.api.promptPlaylist(PromptBody(p)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PromptState.Failed(e.userMessage())
            }
        }
    }

    fun save(name: String, songs: List<Song>) = viewModelScope.launch {
        try {
            if (repo.createPlaylist(name, songs.map { it.id }) != null) player.messages.tryEmit("Saved “$name”")
            else player.messages.tryEmit("Couldn't save the playlist")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            player.messages.tryEmit("Couldn't save the playlist: ${e.userMessage()}")
        }
    }
}

/**
 * Create → Playlist from a prompt: describe a mood, genre, artist or decade and the server picks matching songs from
 * your library. It reads the words itself (nothing is sent to an outside AI service).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptScreen(vm: PromptViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val state by vm.state.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<Song?>(null) }
    var saving by remember { mutableStateOf<PromptState.Done?>(null) }
    fun go(p: String = text) { text = p; focus.clearFocus(); vm.make(p) }

    LazyColumn(Modifier.fillMaxSize().background(TuneColors.Background),
        contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                IconButton(onClick = { nav.back() }, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("Playlist from a prompt", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp,
                    modifier = Modifier.padding(horizontal = 16.dp))
                Text("Describe what you want to hear: a mood, a genre, an artist, a decade, or “songs I haven't heard”. Tune picks from your server.",
                    style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp))
                OutlinedTextField(text, { text = it.take(200) }, singleLine = true,
                    placeholder = { Text("e.g. chill 90s rock for a rainy night") },
                    leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, tint = TuneColors.Accent) },
                    trailingIcon = {
                        TextButton(onClick = { go() }, enabled = text.isNotBlank() && state !is PromptState.Working) {
                            Text("Create", fontWeight = FontWeight.Bold, color = if (text.isNotBlank()) TuneColors.Accent else TuneColors.TextFaint)
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }),
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = TuneColors.Text, unfocusedBorderColor = TuneColors.TextFaint,
                        cursorColor = TuneColors.Accent),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
        }
        when (val s = state) {
            PromptState.Idle -> item {
                FlowRow(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PROMPT_IDEAS.forEach { idea -> Pill(idea, false) { go(idea) } }
                }
            }
            PromptState.Working -> item {
                Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TuneColors.Accent)
                }
            }
            is PromptState.Failed -> item {
                Text(s.message, color = TuneColors.TextMuted, modifier = Modifier.padding(16.dp))
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PROMPT_IDEAS.forEach { idea -> Pill(idea, false) { go(idea) } }
                }
            }
            is PromptState.Done -> {
                val songs = s.result.songs
                val context = "PROMPT:${s.prompt}"
                item {
                    Text(s.result.title.ifBlank { s.prompt }, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 28.sp,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp))
                    Text((listOf(if (songs.size == 1) "1 song" else "${songs.size} songs") + s.result.understood).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { saving = s }) { Icon(Icons.Rounded.AddCircleOutline, "Save as a playlist", tint = TuneColors.TextMuted, modifier = Modifier.size(28.dp)) }
                        IconButton(onClick = { vm.make(s.prompt) }) { Icon(Icons.Rounded.Refresh, "Pick other songs", tint = TuneColors.TextMuted, modifier = Modifier.size(28.dp)) }
                        Spacer(Modifier.weight(1f))
                        CircleIcon(if (player.contextId == context && player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "Play", 52.dp, TuneColors.Accent, TuneColors.Background, onClick = {
                                if (player.contextId == context) vm.player.togglePlay()
                                else vm.player.play(songs, 0, contextName = s.result.title, contextId = context)
                            })
                        Spacer(Modifier.width(8.dp))
                    }
                }
                itemsIndexed(songs, key = { i, song -> "$i-${song.id}" }) { i, song ->
                    SongRow(song, isCurrent = player.current?.id == song.id,
                        onClick = { vm.player.play(songs, i, contextName = s.result.title, contextId = context) },
                        onMore = { menuFor = song })
                }
            }
        }
    }
    menuFor?.let { song -> SongActionsSheet(song, onDismiss = { menuFor = null }) }
    saving?.let { s ->
        NamePlaylistDialog("Save as a playlist", s.result.title.ifBlank { s.prompt }, onDismiss = { saving = null }) { name ->
            saving = null
            vm.save(name, s.result.songs)
        }
    }
}
