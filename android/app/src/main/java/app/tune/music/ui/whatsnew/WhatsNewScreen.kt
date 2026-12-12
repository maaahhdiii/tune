package app.tune.music.ui.whatsnew

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Album
import app.tune.music.data.library.WhatsNew
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.LocalBottomBarPadding
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/** "Today", "Yesterday", "3 days ago", then the date. */
fun addedLabel(at: Long?, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault(),
               locale: java.util.Locale = java.util.Locale.getDefault()): String? {
    at ?: return null
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(day, today)
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> "$days days ago"
        day.year == today.year -> day.format(DateTimeFormatter.ofPattern("d MMM", locale))
        else -> day.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }
}

@HiltViewModel
class WhatsNewViewModel @Inject constructor(
    private val repo: MusicRepository,
    val whatsNew: WhatsNew,
    val player: PlayerController,
) : LoadViewModel<List<Album>>() {
    init { load() }
    override suspend fun fetch(): List<Album> = repo.albumList("newest", 60)

    fun play(a: Album) = viewModelScope.launch {
        try {
            val songs = repo.album(a.id).song
            player.play(songs, 0, contextName = a.name, contextId = "ALBUM:${a.id}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            player.messages.tryEmit("Couldn't play ${a.name}: ${e.userMessage()}")
        }
    }
}

/** What's New, like Spotify's bell on Home: the albums most recently added to your server, newest first. */
@Composable
fun WhatsNewScreen(vm: WhatsNewViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    // what was new when the page opened stays marked while you look; leaving it marks everything seen
    val seenAt = remember { vm.whatsNew.seenAt.value }
    DisposableEffect(Unit) { onDispose { vm.whatsNew.markSeen() } }

    Column(Modifier.fillMaxSize().background(TuneColors.Background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("What's New", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        LoadableContent(state, onRetry = vm::load) { albums ->
            if (albums.isEmpty()) {
                MessageBox("Nothing new yet", "Albums added to your server show up here.", icon = Icons.Rounded.NotificationsNone)
                return@LoadableContent
            }
            Text("The latest additions to your server.", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
                modifier = Modifier.padding(horizontal = 16.dp))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = LocalBottomBarPadding.current + 16.dp)) {
                items(albums, key = { it.id }) { a ->
                    val new = WhatsNew.isNew(a, seenAt)
                    val context = "ALBUM:${a.id}"
                    Row(Modifier.fillMaxWidth().clickable { nav.album(a.id) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(a.coverArt, Modifier.size(72.dp), sizePx = 200)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (new) {
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(TuneColors.Accent).semantics { contentDescription = "New" })
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(listOfNotNull(addedLabel(WhatsNew.addedAt(a)), a.year?.toString()).joinToString(" · ").ifEmpty { "Album" },
                                    style = MaterialTheme.typography.bodySmall, color = if (new) TuneColors.Accent else TuneColors.TextMuted)
                            }
                            Text(a.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Album · ${a.artist ?: "Unknown artist"}", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { if (player.contextId == context) vm.player.togglePlay() else vm.play(a) }) {
                            Icon(if (player.contextId == context && player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                "Play ${a.name}", tint = TuneColors.Text, modifier = Modifier.size(30.dp))
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}
