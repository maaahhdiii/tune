package app.tune.music.ui.imports

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.session.TuneAuth
import app.tune.music.data.tune.FileImportResult
import app.tune.music.data.tune.LinkResult
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** Same limit the server enforces; checked here so a huge file isn't read into memory for nothing. */
const val MAX_IMPORT_BYTES = 20L * 1024 * 1024

sealed interface ImportOutcome {
    data class File(val name: String, val result: FileImportResult) : ImportOutcome
    data class Link(val result: LinkResult) : ImportOutcome
    data class Failed(val message: String) : ImportOutcome
}

/** Text for one imported playlist's outcome ("created", "updated", "filled", "skipped"). */
fun importActionLabel(action: String): String = when (action) {
    "created" -> "Added"
    "updated" -> "Updated (no duplicate created)"
    "filled" -> "Filled in the songs Spotify didn't share"
    "skipped" -> "Skipped: Spotify already shares this playlist's songs"
    else -> action
}

/** Accepts open.spotify.com/playlist/… links and spotify:playlist:… URIs. */
fun looksLikePlaylistLink(text: String): Boolean {
    val t = text.trim()
    return Regex("""^(https?://)?open\.spotify\.com/(intl-[a-z-]+/)?(user/[^/]+/)?playlist/[A-Za-z0-9]{10,}""").containsMatchIn(t) ||
        Regex("""^spotify:(user:[^:]+:)?playlist:[A-Za-z0-9]{10,}$""").matches(t)
}

@HiltViewModel
class PlaylistImportViewModel @Inject constructor(
    private val server: TuneServerRepository,
    tuneAuth: TuneAuth,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val admin: StateFlow<Boolean?> = tuneAuth.admin
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _outcome = MutableStateFlow<ImportOutcome?>(null)
    val outcome: StateFlow<ImportOutcome?> = _outcome.asStateFlow()

    private fun run(block: suspend () -> ImportOutcome) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            _outcome.value = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { ImportOutcome.Failed(e.userMessage()) }
            _busy.value = false
        }
    }

    fun importFile(uri: Uri) = run {
        val (name, mime, bytes) = withContext(Dispatchers.IO) { read(uri) }
        ImportOutcome.File(name, server.importFile(name, bytes, mime))
    }

    fun importLink(url: String) = run { ImportOutcome.Link(server.importLink(url)) }

    private fun read(uri: Uri): Triple<String, String?, ByteArray> {
        val resolver = context.contentResolver
        var name = "playlist"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size > MAX_IMPORT_BYTES) throw IOException("That file is larger than 20 MB. Export fewer playlists at a time.")
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_IMPORT_BYTES) throw IOException("That file is larger than 20 MB. Export fewer playlists at a time.")
            }
            out.toByteArray()
        } ?: throw IOException("Couldn't open that file")
        return Triple(name, resolver.getType(uri), bytes)
    }
}

@Composable
fun PlaylistImportScreen(vm: PlaylistImportViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val outcome by vm.outcome.collectAsStateWithLifecycle()
    val admin by vm.admin.collectAsStateWithLifecycle()
    var link by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importFile) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Import playlists", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = app.tune.music.ui.LocalBottomBarPadding.current)) {
            if (admin == false) {
                Text("Only an administrator of your server can import playlists.", color = TuneColors.TextMuted,
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 12.dp))
                return@Column
            }
            Section(Icons.Rounded.FileOpen, "From a file") {
                Text("Your Spotify data export (the .zip, or Playlist1.json / YourLibrary.json from it), a CSV file " +
                    "(for example from Exportify), a JSON list, or an .m3u playlist. Song order and details are kept; " +
                    "importing the same file again updates the playlist instead of adding a copy.",
                    style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = TuneColors.Accent, contentColor = TuneColors.Background)) {
                    Text("Choose file")
                }
            }
            Section(Icons.Rounded.Link, "From a Spotify link") {
                Text("Paste a link to a public playlist. Tune reads it through your connected Spotify account; if Spotify " +
                    "refuses, you'll see the exact reason.", style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                OutlinedTextField(link, { link = it }, singleLine = true, label = { Text("open.spotify.com/playlist/…") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                val valid = looksLikePlaylistLink(link)
                if (link.isNotBlank() && !valid) Text("That doesn't look like a Spotify playlist link.",
                    style = MaterialTheme.typography.bodySmall, color = TuneColors.Error)
                OutlinedButton(onClick = { vm.importLink(link) }, enabled = valid && !busy, modifier = Modifier.padding(top = 8.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Add playlist")
                }
            }
            if (busy) LinearProgressIndicator(color = TuneColors.Accent, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
            outcome?.let { Result(it, onOpen = { id -> nav.spotifyPlaylist(id) }) }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Section(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(TuneColors.SurfaceHigh).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = TuneColors.Accent); Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun Result(o: ImportOutcome, onOpen: (String) -> Unit) {
    Column(Modifier.padding(vertical = 8.dp)) {
        when (o) {
            is ImportOutcome.Failed -> Text(o.message, color = TuneColors.Error, style = MaterialTheme.typography.bodyMedium)
            is ImportOutcome.Link -> {
                val r = o.result
                val ok = r.status in setOf("ok", "partial", "empty")
                Text(if (ok) "Added “${r.name ?: "playlist"}”" else "Spotify didn't share this playlist's songs",
                    style = MaterialTheme.typography.titleMedium, color = if (ok) TuneColors.Text else TuneColors.Error)
                r.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted) }
                r.playlistId?.takeIf { ok }?.let { id ->
                    Text("Open playlist", color = TuneColors.Accent, modifier = Modifier.clickable { onOpen(id) }.padding(vertical = 8.dp))
                }
            }
            is ImportOutcome.File -> {
                Text("${o.name} · ${o.result.format ?: "file"}", style = MaterialTheme.typography.titleMedium)
                o.result.playlists.forEach { p ->
                    Column(Modifier.fillMaxWidth().then(if (p.playlistId != null && p.action != "skipped") Modifier.clickable { onOpen(p.playlistId) } else Modifier)
                        .padding(vertical = 8.dp)) {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge)
                        Text(p.reason?.takeIf { p.action == "skipped" }?.let { "Skipped: $it" } ?: importActionLabel(p.action), style = MaterialTheme.typography.bodySmall,
                            color = if (p.action == "skipped") TuneColors.TextMuted else TuneColors.Accent)
                        Text(listOfNotNull("${p.tracks} songs", p.newTracks.takeIf { it > 0 }?.let { "$it new" },
                            p.duplicatesRemoved.takeIf { it > 0 }?.let { "$it duplicate(s) removed" },
                            p.skipped.takeIf { it > 0 }?.let { "$it unreadable line(s) skipped" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint)
                    }
                }
                Text("Matching against your library has started; open a playlist to see which songs you have.",
                    style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
            }
        }
    }
}
