package app.tune.music.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.tune.StatSong
import app.tune.music.data.tune.StatsDto
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.LocalBottomBarPadding
import app.tune.music.ui.common.CircleIcon
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.LoadViewModel
import app.tune.music.ui.common.LoadableContent
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.Pill
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.SongRow
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.player.SongActionsSheet
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject

enum class StatsRange(val key: String, val label: String) {
    MONTH("month", "Last 4 weeks"), HALF("6months", "Last 6 months"), YEAR("year", "This year"), ALL("all", "All time")
}

fun StatSong.toSong() = Song(id = id, title = title.orEmpty(), artist = artist, artistId = artistId, album = album,
    albumId = albumId, coverArt = coverArt, genre = genre)

/** "You listen most around 20:00" (null when there's nothing to say). */
fun peakHourLine(byHour: List<Int>): String? {
    val max = byHour.maxOrNull() ?: return null
    if (max <= 0) return null
    return "You listen most around %02d:00.".format(byHour.indexOf(max))
}

@HiltViewModel
class StatsViewModel @Inject constructor(
    private val server: TuneServerRepository,
    private val repo: MusicRepository,
    val player: PlayerController,
) : LoadViewModel<StatsDto>() {
    private val _range = MutableStateFlow(StatsRange.MONTH)
    val range = _range.asStateFlow()
    init { load() }

    fun setRange(r: StatsRange) { if (r != _range.value) { _range.value = r; load() } }

    override suspend fun fetch(): StatsDto = server.api.stats(_range.value.key, ZoneId.systemDefault().id)

    fun saveTopSongs(songs: List<Song>) = viewModelScope.launch {
        val name = "Your top songs · ${_range.value.label}"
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

/** Your stats, like Spotify Wrapped any day: what you played on the phone and the PC (private sessions aren't counted). */
@Composable
fun StatsScreen(vm: StatsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val range by vm.range.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    var menuFor by remember { mutableStateOf<Song?>(null) }
    var allSongs by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize().background(TuneColors.Background),
        contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(TuneColors.AccentDim.copy(alpha = 0.55f), TuneColors.Background)))
                .statusBarsPadding()) {
                IconButton(onClick = { nav.back() }, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("Your stats", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 16.dp))
                Text("What you've listened to on Tune, on this phone and your computer. Private sessions aren't counted.",
                    style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(StatsRange.entries.toList()) { _, r -> Pill(r.label, r == range) { vm.setRange(r) } }
                }
            }
        }
        item {
            LoadableContent(state, onRetry = vm::load) { s ->
                if (s.plays == 0) {
                    MessageBox("Nothing here yet", "Play some music: songs count after 30 seconds. Your stats fill in as you listen.",
                        icon = Icons.Rounded.BarChart, modifier = Modifier.height(360.dp))
                    return@LoadableContent
                }
                Column { Totals(s) }
            }
        }
        val s = (state as? app.tune.music.ui.common.Loadable.Ready)?.data
        if (s != null && s.plays > 0) {
            if (s.topArtists.isNotEmpty()) item {
                SectionHeader("Top artists")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(s.topArtists) { i, a ->
                        Column(Modifier.width(120.dp).clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = a.artistId != null) { a.artistId?.let(nav::artist) }.padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box {
                                CoverImage(a.coverArt, Modifier.size(112.dp), sizePx = 300, shape = CircleShape, placeholder = Icons.Rounded.Person)
                                Text("${i + 1}", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = TuneColors.Accent,
                                    modifier = Modifier.align(Alignment.TopStart))
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(a.name ?: "Unknown artist", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.minutes} min · ${a.plays} plays", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 1)
                        }
                    }
                }
            }
            if (s.topSongs.isNotEmpty()) {
                val songs = s.topSongs.map { it.toSong() }
                val context = "STATS:${range.key}"
                item {
                    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionHeader("Top songs", Modifier.weight(1f))
                        IconButton(onClick = { vm.saveTopSongs(songs) }, modifier = Modifier.padding(top = 16.dp)) {
                            Icon(Icons.Rounded.AddCircleOutline, "Save as a playlist", tint = TuneColors.TextMuted)
                        }
                        CircleIcon(if (player.contextId == context && player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "Play your top songs", 48.dp, TuneColors.Accent, TuneColors.Background,
                            onClick = {
                                if (player.contextId == context) vm.player.togglePlay()
                                else vm.player.play(songs, 0, contextName = "Your top songs", contextId = context)
                            }, modifier = Modifier.padding(top = 16.dp))
                    }
                }
                val shown = if (allSongs) s.topSongs else s.topSongs.take(10)
                itemsIndexed(shown, key = { i, t -> "$i-${t.id}" }) { i, t ->
                    SongRow(songs[i], isCurrent = player.current?.id == t.id, leadingNumber = i + 1,
                        onClick = { vm.player.play(songs, i, contextName = "Your top songs", contextId = context) },
                        onMore = { menuFor = songs[i] })
                }
                if (s.topSongs.size > 10) item {
                    Text(if (allSongs) "Show less" else "Show all ${s.topSongs.size}", fontWeight = FontWeight.Bold, fontSize = 14.sp,
                        color = TuneColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(4.dp))
                            .clickable { allSongs = !allSongs }.padding(4.dp))
                }
            }
            if (s.topGenres.isNotEmpty()) item {
                SectionHeader("Top genres")
                val max = s.topGenres.maxOf { it.minutes }.coerceAtLeast(1)
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    s.topGenres.forEach { g ->
                        Row(Modifier.clickable { nav.genre(g.name) }, verticalAlignment = Alignment.CenterVertically) {
                            Text(g.name, Modifier.width(110.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.weight(1f).height(10.dp)) {
                                Box(Modifier.fillMaxWidth(g.minutes.toFloat() / max).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(TuneColors.Accent))
                            }
                            Text("${g.minutes} min", Modifier.width(68.dp), textAlign = TextAlign.End,
                                style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                        }
                    }
                }
            }
            if (s.byHour.size == 24 && s.byHour.any { it > 0 }) item {
                SectionHeader("When you listen")
                HoursChart(s.byHour)
            }
        }
    }
    menuFor?.let { song -> SongActionsSheet(song, onDismiss = { menuFor = null }) }
}

@Composable
private fun Totals(s: StatsDto) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(TuneColors.Accent, TuneColors.AccentDim))).padding(18.dp)) {
            Text("%,d".format(s.minutes).replace(',', ' '), fontSize = 48.sp, fontWeight = FontWeight.ExtraBold, color = TuneColors.Background)
            Text("minutes listened", fontWeight = FontWeight.Bold, color = TuneColors.Background)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(Modifier.weight(1f), s.plays, "plays")
            Tile(Modifier.weight(1f), s.songs, "songs")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(Modifier.weight(1f), s.artists, "artists")
            Tile(Modifier.weight(1f), s.days, if (s.days == 1) "day with music" else "days with music")
        }
    }
}

@Composable
private fun Tile(modifier: Modifier, n: Int, label: String) {
    Column(modifier.clip(RoundedCornerShape(10.dp)).background(TuneColors.SurfaceHigh).padding(14.dp)) {
        Text("$n", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted)
    }
}

@Composable
private fun HoursChart(byHour: List<Int>) {
    val max = byHour.max().coerceAtLeast(1)
    val peak = byHour.indexOf(byHour.max())
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = peakHourLine(byHour) ?: "Listening by hour" },
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
            byHour.forEachIndexed { h, m ->
                Box(Modifier.weight(1f).fillMaxHeight((m.toFloat() / max).coerceAtLeast(0.03f))
                    .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                    .background(if (h == peak) TuneColors.Accent else TuneColors.SurfaceHighest))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            listOf("0", "6", "12", "18", "23").forEachIndexed { i, l ->
                Text(l, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint,
                    textAlign = if (i == 0) TextAlign.Start else if (i == 4) TextAlign.End else TextAlign.Center)
            }
        }
        peakHourLine(byHour)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
