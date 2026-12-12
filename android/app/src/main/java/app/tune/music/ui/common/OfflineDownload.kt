package app.tune.music.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.tune.music.data.downloads.DownloadProgress
import app.tune.music.ui.theme.TuneColors

/**
 * Spotify's download button: an outlined arrow, filled green when the collection is kept on the phone,
 * with a ring while its songs download. Removing asks first.
 */
@Composable
fun OfflineDownloadButton(kept: Boolean, progress: DownloadProgress?, what: String, enabled: Boolean = true,
                          onDownload: () -> Unit, onRemove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.Center) {
        IconButton(onClick = { if (kept) confirm = true else onDownload() }, enabled = enabled) {
            Icon(if (kept) Icons.Rounded.DownloadForOffline else Icons.Rounded.ArrowCircleDown,
                if (kept) "Remove download" else "Download to this phone",
                tint = when { kept -> TuneColors.Accent; enabled -> TuneColors.TextMuted; else -> TuneColors.TextFaint },
                modifier = Modifier.size(30.dp))
        }
        if (kept && progress != null && !progress.complete && progress.total > 0) {
            CircularProgressIndicator(progress = { progress.fraction }, modifier = Modifier.size(38.dp),
                color = TuneColors.Accent, strokeWidth = 2.dp, trackColor = Color.Transparent)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Remove from downloads?") },
        text = { Text("You won't be able to play this $what offline.") },
        confirmButton = { TextButton(onClick = { confirm = false; onRemove() }) { Text("Remove", color = TuneColors.Error) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

/** "Downloaded", "Downloading 12 of 40", "Waiting for Wi-Fi"…, shown under a kept collection's buttons. */
fun offlineStatusLine(progress: DownloadProgress, waitingForWifi: Boolean, notOnServer: Int = 0): String {
    val main = when {
        progress.total == 0 -> "Nothing to download yet"
        progress.complete -> "Downloaded · ${progress.total} songs on this phone"
        waitingForWifi -> "Waiting for Wi-Fi · ${progress.done} of ${progress.total} downloaded"
        progress.failed > 0 && progress.done + progress.failed == progress.total ->
            "${progress.done} of ${progress.total} downloaded · ${progress.failed} failed, trying again later"
        else -> "Downloading · ${progress.done} of ${progress.total}"
    }
    val later = if (notOnServer > 0) " · $notOnServer more when they reach your server" else ""
    return main + later
}

@Composable
fun OfflineStatus(text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.DownloadForOffline, null, tint = TuneColors.Accent, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
    }
}
