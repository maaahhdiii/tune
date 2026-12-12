package app.tune.music.ui.profile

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.BuildConfig
import app.tune.music.data.MusicRepository
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.downloads.DownloadState
import app.tune.music.data.session.SessionManager
import app.tune.music.player.EqState
import app.tune.music.player.EqualizerManager
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.tune.music.data.session.TuneAuth
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.ui.common.userMessage
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

data class SyncInfo(
    val connected: Boolean,
    val account: String?,
    val running: Boolean,
    val playlists: Int,
    val unreadable: Int = 0,
    val tracks: Int,
    val liked: Int,
    val lastRun: String?,
    val lastStatus: String?,
    val nextRun: String?,
)

sealed interface SyncState {
    data object Loading : SyncState
    data class Ready(val info: SyncInfo) : SyncState
    data class Unavailable(val reason: String) : SyncState
}

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val sessions: SessionManager,
    private val repo: MusicRepository,
    private val downloadsRepo: DownloadRepository,
    val equalizer: EqualizerManager,
    val playback: app.tune.music.player.PlaybackPrefs,
    private val tune: TuneServerRepository,
    private val tuneAuth: TuneAuth,
    private val appearance: app.tune.music.ui.theme.AppearanceRepository,
) : ViewModel() {

    val username = sessions.active?.username.orEmpty()
    val server = sessions.active?.serverUrl.orEmpty()
    val streamQuality = sessions.maxBitRate
    val downloadQuality = sessions.downloadBitRate
    val overCellular = sessions.downloadOverCellular
    val downloads: StateFlow<DownloadState?> = downloadsRepo.state.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _email = MutableStateFlow<String?>(null)
    val email = _email.asStateFlow()
    private val _isAdmin = MutableStateFlow(false)
    val isAdmin = _isAdmin.asStateFlow()
    private val _sync = MutableStateFlow<SyncState>(SyncState.Loading)
    val sync = _sync.asStateFlow()

    val syncDashboard get() = server.trimEnd('/') + "/sync/"

    /** How often the server re-reads Spotify and whether it gets music on its own. Null until loaded / if unreachable. */
    private val _settings = MutableStateFlow<app.tune.music.data.tune.ServerSettings?>(null)
    val settings = _settings.asStateFlow()

    fun setSyncInterval(hours: Double) = saveSettings { tune.putSettings(syncIntervalHours = hours) }
    fun setSongsAuto(on: Boolean) = saveSettings { tune.putSettings(songsAuto = on) }
    fun setSongsPerHour(n: Int) = saveSettings { tune.putSettings(songsPerHour = n) }
    fun setSongSources(order: List<String>) = saveSettings { tune.putSettings(songSources = order) }
    fun setSoulseekPrefer(fmt: String) = saveSettings { tune.putSettings(soulseekPrefer = fmt) }

    /** Per-song sources: Soulseek login state, jobs by status. Null until loaded / if the server is older. */
    private val _songs = MutableStateFlow<app.tune.music.data.tune.SongsSummary?>(null)
    val songs = _songs.asStateFlow()

    private fun saveSettings(call: suspend () -> app.tune.music.data.tune.ServerSettings) = viewModelScope.launch {
        try { _settings.value = call() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            _message.value = e.userMessage()
        }
    }

    fun syncNow() = viewModelScope.launch {
        _message.value = try {
            val r = tune.syncNow()
            if (r.started) "Syncing your Spotify library…" else (r.reason ?: "A sync is already running")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e.userMessage() }
        _sync.value = loadSync()
    }

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            runCatching { repo.user(username) }.getOrNull()?.let { _email.value = it.email; _isAdmin.value = it.adminRole }
        }
        viewModelScope.launch { _sync.value = loadSync() }
        viewModelScope.launch { runCatching { tune.settings() }.getOrNull()?.let { _settings.value = it } }
        viewModelScope.launch { runCatching { tune.songsSummary() }.getOrNull()?.let { _songs.value = it } }
    }

    private suspend fun loadSync(): SyncState = try {
        val o = tune.syncStatus()
        SyncState.Ready(SyncInfo(
            connected = o.connected,
            account = o.account?.name,
            running = o.running,
            playlists = o.counts.playlists,
            unreadable = o.counts.playlists_unreadable,
            tracks = o.counts.tracks,
            liked = o.counts.liked,
            lastRun = prettyTime(o.last_run?.finished_at ?: o.last_run?.started_at),
            lastStatus = o.last_run?.status,
            nextRun = prettyTime(o.next_run),
        ))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
        SyncState.Unavailable(e.userMessage())
    }

    private fun prettyTime(iso: String?): String? = iso?.let {
        runCatching {
            OffsetDateTime.parse(it).atZoneSameInstant(java.time.ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()))
        }.getOrDefault(it)
    }

    fun setAccent(a: app.tune.music.ui.theme.AccentColor) = viewModelScope.launch { appearance.setAccent(a) }
    fun setBackground(b: app.tune.music.ui.theme.BackgroundStyle) = viewModelScope.launch { appearance.setBackground(b) }
    /** "measured X of Y" for Normalize volume, while the server is still measuring. */
    val loudness = MutableStateFlow<app.tune.music.data.tune.LoudnessSummary?>(null)
    fun loadLoudness() = viewModelScope.launch { loudness.value = runCatching { tune.api.loudnessSummary() }.getOrNull() }

    fun setStreamQuality(kbps: Int) = viewModelScope.launch { sessions.setMaxBitRate(kbps) }
    fun setDownloadQuality(kbps: Int) = viewModelScope.launch { sessions.setDownloadBitRate(kbps) }
    fun clearDownloads() = viewModelScope.launch { downloadsRepo.removeAll() }
    fun setOverCellular(on: Boolean) = viewModelScope.launch { downloadsRepo.setOverCellular(on) }
    fun retryFailedDownloads() = viewModelScope.launch { downloadsRepo.retryFailed() }
    fun logout() = viewModelScope.launch {
        downloadsRepo.removeAll()
        withContext(Dispatchers.IO) { tuneAuth.signOut(sessions.active?.serverUrl) }   // ends the server session too
        sessions.logout()
    }
}

private val streamOptions = listOf(0 to "Original (lossless if available)", 320 to "Very high · 320 kbps", 192 to "High · 192 kbps",
    128 to "Normal · 128 kbps", 96 to "Data saver · 96 kbps")
private val intervalOptions = listOf(1.0, 3.0, 6.0, 12.0, 24.0)

fun intervalLabel(hours: Double): String = when {
    hours == 1.0 -> "Hour"
    hours < 24 && hours % 1.0 == 0.0 -> "${hours.toInt()} hours"
    hours == 24.0 -> "Day"
    hours % 24.0 == 0.0 -> "${(hours / 24).toInt()} days"
    else -> "$hours hours"
}

private val downloadOptions = listOf(0 to "Original file", 320 to "Very high · 320 kbps", 192 to "High · 192 kbps", 128 to "Normal · 128 kbps")

@Composable
fun ProfileScreen(vm: ProfileViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val email by vm.email.collectAsStateWithLifecycle()
    val isAdmin by vm.isAdmin.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val songs by vm.songs.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) {
        message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show(); vm.messageShown() }
    }
    val stream by vm.streamQuality.collectAsStateWithLifecycle()
    val dlQuality by vm.downloadQuality.collectAsStateWithLifecycle()
    val cellular by vm.overCellular.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val eq by vm.equalizer.state.collectAsStateWithLifecycle()
    val pb by vm.playback.state.collectAsStateWithLifecycle()
    val loud by vm.loudness.collectAsStateWithLifecycle()
    var crossfadeDialog by remember { mutableStateOf(false) }

    var picker by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var showEq by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.refresh(); vm.loadLoudness() }

    LazyColumn(Modifier.fillMaxSize().background(TuneColors.Background), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(TuneColors.AccentDim.copy(alpha = 0.5f), TuneColors.Background)))
                .statusBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(96.dp).clip(CircleShape).background(TuneColors.Accent), contentAlignment = Alignment.Center) {
                    Text(vm.username.take(1).uppercase(), style = MaterialTheme.typography.displaySmall, color = TuneColors.Background)
                }
                Spacer(Modifier.height(12.dp))
                Text(vm.username, style = MaterialTheme.typography.headlineMedium)
                email?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted) }
                Text(vm.server.removePrefix("https://").removePrefix("http://").trimEnd('/') + if (isAdmin) " · admin" else "",
                    style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint)
            }
        }

        item { Group("Your listening") }
        item { SettingRow(Icons.Rounded.BarChart, "Your stats", "Top songs, artists and genres, from this phone and your computer") { nav.stats() } }
        item { SettingRow(Icons.Rounded.NotificationsNone, "What's New", "The latest albums on your server") { nav.whatsNew() } }

        item { Group("Appearance") }
        item { AccentPicker(vm::setAccent) }
        item { BackgroundPicker(vm::setBackground) }

        item { Group("Spotify library sync") }
        item {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(TuneColors.SurfaceHigh).padding(16.dp)) {
                when (val s = sync) {
                    SyncState.Loading -> Text("Checking…", color = TuneColors.TextMuted)
                    is SyncState.Unavailable -> Text(s.reason, color = TuneColors.TextMuted)
                    is SyncState.Ready -> {
                        val i = s.info
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Sync, null, tint = if (i.connected) TuneColors.Accent else TuneColors.TextFaint)
                            Spacer(Modifier.width(10.dp))
                            Text(if (i.connected) "Connected as ${i.account ?: "Spotify user"}" else "Not connected",
                                style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(8.dp))
                        if (i.connected) {
                            Text("${i.playlists} playlists · ${i.tracks} songs · ${i.liked} liked" +
                                (if (i.unreadable > 0) " · ${i.unreadable} playlists unreadable" else ""), color = TuneColors.TextMuted,
                                style = MaterialTheme.typography.bodyMedium)
                            Text(when {
                                i.running -> "Syncing now…"
                                i.lastRun != null -> "Last sync ${i.lastRun} (${i.lastStatus ?: "?"})"
                                else -> "Never synced"
                            }, color = TuneColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                            i.nextRun?.let { Text("Next sync $it", color = TuneColors.TextFaint, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
        if (isAdmin) item { SettingRow(Icons.Rounded.Sync, "Sync now", "Read your Spotify library again (new playlists, likes and saves)") { vm.syncNow() } }
        settings?.let { st ->
            item {
                SettingRow(Icons.Rounded.Schedule, "Sync every", intervalLabel(st.syncIntervalHours) + if (isAdmin) "" else " · set by the admin") {
                    if (isAdmin) picker = "interval"
                }
            }
        }

        if (isAdmin) settings?.takeIf { it.songSources.isNotEmpty() }?.let { st ->
            item { Group("Getting songs to your server") }
            item {
                Row(Modifier.fillMaxWidth().clickable { vm.setSongsAuto(!st.songsAuto) }
                    .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.QueueMusic, null, tint = TuneColors.TextMuted)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Download missing songs automatically", style = MaterialTheme.typography.titleMedium)
                        Text(songsLine(st, songs), style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                    }
                    Switch(st.songsAuto, onCheckedChange = { on -> vm.setSongsAuto(on) },
                        colors = SwitchDefaults.colors(checkedTrackColor = TuneColors.Accent))
                }
            }
            item { SettingRow(Icons.Rounded.SwapVert, "Song sources", orderLabel(st.songSources)) { picker = "sources" } }
            item {
                SettingRow(Icons.Rounded.HighQuality, "Soulseek format",
                    if (st.soulseekPrefer == "flac") "Prefer FLAC (lossless, ~30 MB a song)" else "Prefer MP3 (320 kbps, ~9 MB a song)") {
                    vm.setSoulseekPrefer(if (st.soulseekPrefer == "flac") "mp3" else "flac")
                }
            }
            item { SettingRow(Icons.Rounded.Speed, "Songs per hour", "${st.songsPerHour} download attempts an hour") { picker = "songsperhour" } }
        }

        item { Group("Your server") }
        item { SettingRow(Icons.Rounded.TravelExplore, "Missing music", "Spotify songs not on your server, possible matches to review") { nav.missing() } }
        item { SettingRow(Icons.Rounded.CloudDownload, "Server downloads", "Songs downloading from Soulseek and YouTube, and what failed") { nav.acquisition() } }
        item { SettingRow(Icons.Rounded.LibraryMusic, "Spotify match overview", "Match counts per playlist, liked songs, albums and artists") { nav.spotify() } }
        if (isAdmin) item { SettingRow(Icons.Rounded.UploadFile, "Import playlists", "Spotify data export, CSV, JSON, M3U or a Spotify link") { nav.playlistImport() } }
        item {
            SettingRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open sync dashboard", "Connect Spotify or run a sync now") {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(vm.syncDashboard)))
            }
        }

        item { Group("Playback") }
        item { SettingRow(Icons.Rounded.GraphicEq, "Streaming quality", streamOptions.firstOrNull { it.first == stream }?.second) { picker = "stream" } }
        item {
            SettingRow(Icons.Rounded.Equalizer, "Equalizer",
                when { !eq.available -> "Starts after the first song plays"; eq.enabled -> "On"; else -> "Off" }) { showEq = true }
        }
        item {
            SettingRow(Icons.Rounded.SwapVert, "Crossfade",
                if (pb.crossfadeSec == 0) "Off" else "${pb.crossfadeSec} s: the end of a song fades into the next") { crossfadeDialog = true }
        }
        item {
            SwitchRow(Icons.Rounded.AllInclusive, "Autoplay", "When your music ends, keep playing similar songs", pb.autoplay, vm.playback::setAutoplay)
        }
        item {
            val l = loud
            SwitchRow(Icons.Rounded.GraphicEq, "Normalize volume",
                "Set the same volume level for all songs" + if (l != null && l.measured < l.total) " · ${l.measured} of ${l.total} measured so far" else "",
                pb.normalize, vm.playback::setNormalize)
        }
        item {
            SwitchRow(Icons.Rounded.Lock, "Private session", "Nothing you play is recorded in Recently played, your history or play counts",
                pb.privateSession, vm.playback::setPrivateSession)
        }

        item { Group("Downloads on this phone") }
        item { SettingRow(Icons.Rounded.CloudDownload, "Download quality", downloadOptions.firstOrNull { it.first == dlQuality }?.second) { picker = "download" } }
        item {
            Row(Modifier.fillMaxWidth().clickable { vm.setOverCellular(!cellular) }
                .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CloudDownload, null, tint = TuneColors.TextMuted)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("Download using cellular", style = MaterialTheme.typography.titleMedium)
                    Text(if (cellular) "Downloads use mobile data too" else "Downloads wait for Wi-Fi",
                        style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                }
                Switch(cellular, onCheckedChange = { on -> vm.setOverCellular(on) },
                    colors = SwitchDefaults.colors(checkedTrackColor = TuneColors.Accent))
            }
        }
        item {
            val d = downloads
            SettingRow(Icons.Rounded.CloudDownload, "Downloaded music",
                if (d == null) "…" else "${d.doneCount} songs · ${formatBytes(d.totalBytes)}" + if (d.pendingCount > 0) " · ${d.pendingCount} to download" else "") {
                nav.downloads()
            }
        }
        downloads?.failedCount?.takeIf { it > 0 }?.let { n ->
            item { SettingRow(Icons.Rounded.CloudDownload, "Retry $n failed downloads", "Songs that couldn't be saved to this phone") { vm.retryFailedDownloads() } }
        }
        item { SettingRow(null, "Remove all downloads", null, danger = true) { confirm = "downloads" } }

        item { Group("About") }
        item { SettingRow(Icons.Rounded.Info, "Tune ${BuildConfig.VERSION_NAME}", "Music from your own Navidrome server") {} }
        item { SettingRow(Icons.AutoMirrored.Rounded.Logout, "Sign out", "Also removes downloaded music", danger = true) { confirm = "logout" } }
        item { Spacer(Modifier.height(32.dp)) }
    }

    if (picker == "interval") settings?.let { st ->
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text("Sync your Spotify library every") },
            text = {
                Column {
                    intervalOptions.forEach { h ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { vm.setSyncInterval(h); picker = null }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = h == st.syncIntervalHours, onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = TuneColors.Accent))
                            Spacer(Modifier.width(12.dp))
                            Text(intervalLabel(h))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Each sync only re-reads playlists that changed.", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Close", color = TuneColors.Accent) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }

    if (picker == "sources") settings?.let { st ->
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text("Where single songs come from") },
            text = {
                Column {
                    SOURCE_ORDERS.forEach { order ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { vm.setSongSources(order); picker = null }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = order == st.songSources, onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = TuneColors.Accent))
                            Spacer(Modifier.width(12.dp))
                            Text(orderLabel(order))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("When the first source doesn't have a song, Tune tries the next one.",
                        style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Close", color = TuneColors.Accent) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }

    if (picker == "songsperhour") settings?.let { st ->
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text("Songs per hour") },
            text = {
                Column {
                    listOf(10, 20, 40, 80).forEach { n ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { vm.setSongsPerHour(n); picker = null }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = n == st.songsPerHour, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = TuneColors.Accent))
                            Spacer(Modifier.width(12.dp))
                            Text("$n")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Each attempt is one Soulseek search or one YouTube download. Lower it if your server is slow.",
                        style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Close", color = TuneColors.Accent) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }

    picker?.takeIf { it !in setOf("interval", "sources", "songsperhour") }?.let { which ->
        val (options, current) = if (which == "stream") streamOptions to stream else downloadOptions to dlQuality
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text(if (which == "stream") "Streaming quality" else "Download quality") },
            text = {
                Column {
                    options.forEach { (kbps, label) ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable {
                            if (which == "stream") vm.setStreamQuality(kbps) else vm.setDownloadQuality(kbps); picker = null
                        }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = kbps == current, onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = TuneColors.Accent))
                            Spacer(Modifier.width(12.dp))
                            Text(label)
                        }
                    }
                    if (which == "download") {
                        Spacer(Modifier.height(8.dp))
                        Text("Applies to songs downloaded from now on.", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Close", color = TuneColors.Accent) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }

    confirm?.let { what ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (what == "logout") "Sign out?" else "Remove all downloads?") },
            text = { Text(if (what == "logout") "Downloaded music will be removed from this phone." else "You'll need a connection to play this music again.") },
            confirmButton = {
                TextButton(onClick = { if (what == "logout") vm.logout() else vm.clearDownloads(); confirm = null }) {
                    Text(if (what == "logout") "Sign out" else "Remove", color = TuneColors.Error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", color = TuneColors.Text) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }

    if (showEq) EqualizerDialog(eq, vm.equalizer) { showEq = false }
    if (crossfadeDialog) {
        var sec by remember { mutableStateOf(pb.crossfadeSec.toFloat()) }
        AlertDialog(
            onDismissRequest = { crossfadeDialog = false },
            title = { Text("Crossfade") },
            text = {
                Column {
                    Text(if (sec.toInt() == 0) "Off" else "${sec.toInt()} s", style = MaterialTheme.typography.titleMedium)
                    Slider(sec, { sec = it }, valueRange = 0f..app.tune.music.player.PlaybackPrefs.CROSSFADE_MAX.toFloat(),
                        steps = app.tune.music.player.PlaybackPrefs.CROSSFADE_MAX - 1,
                        colors = SliderDefaults.colors(thumbColor = TuneColors.Text, activeTrackColor = TuneColors.Accent))
                    Text("Lets the end of one song overlap the start of the next.", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                }
            },
            confirmButton = { TextButton(onClick = { vm.playback.setCrossfade(sec.toInt()); crossfadeDialog = false }) { Text("Done", color = TuneColors.Accent) } },
            dismissButton = { TextButton(onClick = { crossfadeDialog = false }) { Text("Cancel", color = TuneColors.Text) } },
            containerColor = TuneColors.SurfaceHighest,
        )
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, subtitle: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TuneColors.TextMuted)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TuneColors.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Switch(on, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = TuneColors.Accent))
    }
}

@Composable
private fun Group(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = TuneColors.Text,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp))
}

@Composable
private fun SettingRow(icon: ImageVector?, title: String, subtitle: String?, danger: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, tint = if (danger) TuneColors.Error else TuneColors.TextMuted)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) TuneColors.Error else TuneColors.Text)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun EqualizerDialog(eq: EqState, manager: EqualizerManager, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Equalizer", Modifier.weight(1f))
                if (eq.available) Switch(eq.enabled, manager::setEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = TuneColors.Accent, checkedThumbColor = TuneColors.Text))
            }
        },
        text = {
            if (!eq.available) {
                Text("Play a song first, then open the equalizer. Some phones don't offer an equalizer to apps.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(eq.presets.size) { i ->
                            val sel = eq.preset == i
                            Text(eq.presets[i], style = MaterialTheme.typography.labelLarge,
                                color = if (sel) TuneColors.Background else TuneColors.Text,
                                modifier = Modifier.clip(RoundedCornerShape(50))
                                    .background(if (sel) TuneColors.Accent else TuneColors.SurfaceHigh)
                                    .clickable(enabled = eq.enabled) { manager.usePreset(i) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    eq.bandHz.forEachIndexed { b, hz ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (hz >= 1000) "${hz / 1000}k" else "$hz", Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = eq.levels.getOrElse(b) { 0 }.toFloat(),
                                onValueChange = { manager.setBand(b, it.toInt()) },
                                valueRange = eq.minLevel.toFloat()..eq.maxLevel.toFloat(),
                                enabled = eq.enabled,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = TuneColors.Text, activeTrackColor = TuneColors.Accent,
                                    inactiveTrackColor = TuneColors.SurfaceHigh),
                            )
                            Text("%+.0f dB".format(eq.levels.getOrElse(b) { 0 } / 100f), Modifier.width(52.dp),
                                style = MaterialTheme.typography.labelSmall, color = TuneColors.TextMuted)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = TuneColors.Accent) } },
        containerColor = TuneColors.SurfaceHighest,
    )
}

private fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    b > 0 -> "${b / 1024} KB"
    else -> "0 MB"
}


/** Source orders offered in settings. */
val SOURCE_ORDERS = listOf(listOf("soulseek", "youtube"), listOf("youtube", "soulseek"), listOf("youtube"), listOf("soulseek"))

fun orderLabel(order: List<String>): String =
    order.joinToString(", then ") { if (it == "youtube") "YouTube" else "Soulseek" }.ifEmpty { "None" } +
        if (order.size == 1) " only" else ""

/** "On · Soulseek connected · 12 waiting, 340 saved" for the switch row. */
fun songsLine(st: app.tune.music.data.tune.ServerSettings, s: app.tune.music.data.tune.SongsSummary?): String {
    val sl = s?.soulseek
    val soulseek = when {
        "soulseek" !in st.songSources -> null
        sl == null -> null
        !sl.configured -> "Soulseek not set up"
        sl.loggedIn -> "Soulseek connected"
        else -> "Soulseek offline"
    }
    val counts = s?.counts.orEmpty()
    val waiting = (counts["queued"] ?: 0) + (counts["searching"] ?: 0) + (counts["downloading"] ?: 0)
    val jobs = listOfNotNull(waiting.takeIf { it > 0 }?.let { "$it waiting" }, counts["done"]?.let { "$it saved" })
        .joinToString(", ").ifEmpty { null }
    return listOfNotNull(if (st.songsAuto) "On: missing songs are fetched, liked ones first" else "Off: only songs you pick",
        soulseek, jobs).joinToString(" · ")
}
