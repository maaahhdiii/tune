package app.tune.music.ui.acquisition

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import app.tune.music.data.tune.SongJob
import app.tune.music.data.tune.SongsSummary
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.Loadable
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.common.MessageBox
import app.tune.music.ui.common.SectionHeader
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Which downloads the list shows; the server filters by one status (null: active first, then recent). */
enum class JobFilter(val label: String, val status: String?) {
    Recent("Recent", null), Waiting("Waiting", "queued"), Saved("Saved", "done"),
    NotFound("Not found", "not_found"), Failed("Failed", "failed"),
}

@HiltViewModel
class AcquisitionViewModel @Inject constructor(
    private val server: TuneServerRepository,
    private val player: PlayerController,
    tuneAuth: TuneAuth,
) : ViewModel() {
    private val _jobs = MutableStateFlow<Loadable<List<SongJob>>>(Loadable.Loading)
    val jobs: StateFlow<Loadable<List<SongJob>>> = _jobs.asStateFlow()
    private val _summary = MutableStateFlow<SongsSummary?>(null)
    val summary: StateFlow<SongsSummary?> = _summary.asStateFlow()
    val filter = MutableStateFlow(JobFilter.Recent)
    val admin: StateFlow<Boolean?> = tuneAuth.admin
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    init {
        // Live view while the screen is open (the ViewModel is cleared when it closes).
        viewModelScope.launch {
            while (isActive) {
                refresh()
                val active = (_jobs.value as? Loadable.Ready)?.data?.any { it.status in setOf("searching", "downloading") } == true
                delay(if (active) 3_000 else 10_000)
            }
        }
    }

    suspend fun refresh() {
        _summary.value = runCatching { server.songsSummary() }.getOrElse { if (it is CancellationException) throw it; _summary.value }
        try { _jobs.value = Loadable.Ready(server.songJobs(filter.value.status)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (_jobs.value !is Loadable.Ready) _jobs.value = Loadable.Error(e.userMessage()) else say(e.userMessage()) }
    }

    fun show(f: JobFilter) {
        if (filter.value == f) return
        filter.value = f
        viewModelScope.launch { _jobs.value = Loadable.Loading; refresh() }
    }

    fun reload() = viewModelScope.launch { _jobs.value = Loadable.Loading; refresh() }

    private fun say(m: String) { player.messages.tryEmit(m) }

    private fun action(key: String, block: suspend () -> String) {
        if (_busy.value != null) return
        _busy.value = key
        viewModelScope.launch {
            try { say(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.userMessage()) }
            _busy.value = null
            refresh()
        }
    }

    fun retrySong(j: SongJob, sources: List<String>? = null) = action("song${j.id}") {
        server.retrySong(j.id, sources); "Trying “${j.title}” again"
    }

    fun cancelSong(j: SongJob, deleteFile: Boolean = false) = action("song${j.id}") {
        val r = server.cancelSong(j.id, deleteFile)
        if (r.fileDeleted) "Removed “${j.title}” and its file" else "Cancelled “${j.title}”"
    }

    fun addLink(url: String, onDone: () -> Unit) = action("link") {
        val j = server.songLink(url, null)
        onDone()
        "Downloading “${j.title.ifEmpty { "the video" }}” from YouTube"
    }
}

private fun summaryLine(s: SongsSummary): String {
    val sources = s.enabled.joinToString(" → ") { if (it == "youtube") "YouTube" else "Soulseek" }.ifEmpty { "none" }
    return listOfNotNull(
        "Sources: $sources",
        "${s.startedLastHour} of ${s.perHour} this hour",
        s.freeGb?.let { "%.1f GB free".format(it) },
    ).joinToString(" · ")
}

@Composable
fun AcquisitionScreen(vm: AcquisitionViewModel = hiltViewModel()) {
    val jobs by vm.jobs.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val admin by vm.admin.collectAsStateWithLifecycle()
    val nav = LocalAppNav.current
    var adding by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Server downloads", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (admin == true) IconButton(onClick = { adding = true }) { Icon(Icons.Rounded.Add, "Download a YouTube link") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
            summary?.let { s ->
                item {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tile("${(s.counts["queued"] ?: 0) + (s.counts["searching"] ?: 0) + (s.counts["downloading"] ?: 0)}", "Waiting") { vm.show(JobFilter.Waiting) }
                        Tile("${s.counts["done"] ?: 0}", "Saved") { vm.show(JobFilter.Saved) }
                        Tile("${(s.counts["not_found"] ?: 0) + (s.counts["failed"] ?: 0)}", "Not found or failed") { vm.show(JobFilter.NotFound) }
                    }
                    Note(summaryLine(s))
                    if (s.soulseek.configured && !s.soulseek.loggedIn) Note("Soulseek isn't logged in right now; its downloads wait.")
                    if (s.youtubePaused) Note("YouTube asked to confirm the server isn't a bot. YouTube downloads wait an hour; Soulseek keeps going.")
                    if (!s.auto) Note("Automatic downloads are off: only songs you choose are downloaded (Profile → Downloads).")
                }
            }
            item {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JobFilter.entries.forEach { f ->
                        FilterChip(selected = filter == f, onClick = { vm.show(f) }, label = { Text(f.label) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = TuneColors.Accent,
                                selectedLabelColor = TuneColors.Background))
                    }
                }
            }
            when (val s = jobs) {
                Loadable.Loading -> item { LoadingBox(Modifier.height(200.dp)) }
                is Loadable.Error -> item { MessageBox("Couldn't load downloads", s.message, Modifier.height(260.dp), action = "Try again" to { vm.reload() }) }
                is Loadable.Ready -> {
                    if (s.data.isEmpty()) item {
                        Note(if (filter == JobFilter.Recent) "Nothing downloaded yet. Search for any song and tap Download, or turn on automatic downloads."
                             else "Nothing here.")
                    }
                    if (filter == JobFilter.Recent && s.data.isNotEmpty()) item { SectionHeader("Songs") }
                    items(s.data, key = { "s" + it.id }) { j ->
                        SongJobRow(j, admin == true, busy == "song${j.id}", onRetry = { vm.retrySong(j) }, onCancel = { vm.cancelSong(j) })
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (adding) AddLinkDialog(busy == "link", onDismiss = { adding = false }) { url -> vm.addLink(url) { adding = false } }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
private fun RowScope.Tile(value: String, label: String, onClick: () -> Unit) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHigh).clickable(onClick = onClick).padding(12.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge)
        Text(label, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AddLinkDialog(busy: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    val valid = url.trim().let { "youtube.com/" in it || "youtu.be/" in it }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download from YouTube") },
        text = {
            Column {
                Text("Paste a YouTube or YouTube Music link. The audio is saved as an MP3 in your library.",
                    style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("YouTube link") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(url.trim()) }, enabled = valid && !busy) { Text(if (busy) "Adding…" else "Download") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Label + color for a song download. */
fun songJobLabel(j: SongJob): Pair<String, Color> {
    val src = if (j.source == "youtube") "YouTube" else "Soulseek"
    return when (j.status) {
        "queued" -> "Waiting · $src" to TuneColors.TextMuted
        "searching" -> "Searching $src" to TuneColors.Accent
        "downloading" -> "Downloading from $src" to TuneColors.Accent
        "done" -> "Saved from $src" + (j.format?.let { " · ${it.uppercase()}" } ?: "") to TuneColors.Accent
        "not_found" -> "Not found" to TuneColors.TextMuted
        "failed" -> "Failed" to TuneColors.Error
        "cancelled" -> "Cancelled" to TuneColors.TextFaint
        else -> j.status to TuneColors.TextMuted
    }
}

@Composable
private fun SongJobRow(j: SongJob, admin: Boolean, busy: Boolean, onRetry: () -> Unit, onCancel: () -> Unit) {
    val (label, color) = songJobLabel(j)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(j.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(j.artistLine.ifEmpty { null }, label,
                    j.progress?.takeIf { j.status == "downloading" && it > 0 }?.let { "${(it * 100).toInt()}%" }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (admin && j.status in setOf("failed", "not_found", "cancelled", "done")) {
                TextButton(onClick = onRetry, enabled = !busy) { Text(if (j.status == "done") "Redo" else "Retry") }
            }
            if (admin && (j.status == "queued" || (j.status == "downloading" && j.source == "soulseek"))) {
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel", color = TuneColors.TextMuted) }
            }
        }
        j.progress?.takeIf { j.status == "downloading" }?.let { p ->
            LinearProgressIndicator(progress = { p.toFloat() }, color = color, trackColor = TuneColors.SurfaceHighest,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        j.message?.takeIf { j.status != "done" }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted, maxLines = 3,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
