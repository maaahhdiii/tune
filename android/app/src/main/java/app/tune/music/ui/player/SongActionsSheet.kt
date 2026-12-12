package app.tune.music.ui.player

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Info
import app.tune.music.ui.common.formatDuration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.data.api.Song
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.LoadingBox
import app.tune.music.ui.theme.TuneColors

/** Extra action for songs shown inside one of the user's playlists. */
data class PlaylistContext(
    val playlistName: String,
    val onRemove: () -> Unit,
    val onMoveUp: (() -> Unit)? = null,
    val onMoveDown: (() -> Unit)? = null,
)

/** Bottom sheet with the per-song actions (⋮ menu). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongActionsSheet(song: Song, onDismiss: () -> Unit, beforeNavigate: () -> Unit = {},
                     inPlaylist: PlaylistContext? = null, onSleepTimer: (() -> Unit)? = null,
                     vm: PlayerViewModel = hiltViewModel()) {
    val nav = LocalAppNav.current
    val liked by vm.liked.collectAsStateWithLifecycle()
    val isLiked = song.id in liked
    val hiddenIds by vm.hidden.collectAsStateWithLifecycle()
    var pickPlaylist by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }

    if (showInfo) {
        SongInfoDialog(song, onDismiss = { showInfo = false; onDismiss() })
        return
    }
    if (pickPlaylist) {
        AddToPlaylistSheet(listOf(song), onDismiss = { pickPlaylist = false; onDismiss() }, vm = vm)
        return
    }
    ShareEffect(vm)

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(song.coverArt, Modifier.size(52.dp), sizePx = 120)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            HorizontalDivider(color = TuneColors.SurfaceHighest, modifier = Modifier.padding(vertical = 8.dp))
            SheetAction(if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                tint = if (isLiked) TuneColors.Accent else TuneColors.TextMuted) { vm.toggleLike(song); onDismiss() }
            SheetAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist") { vm.loadPlaylists(); pickPlaylist = true }
            inPlaylist?.let { ctx ->
                SheetAction(Icons.Rounded.PlaylistRemove, "Remove from ${ctx.playlistName}") { ctx.onRemove(); onDismiss() }
                ctx.onMoveUp?.let { up -> SheetAction(Icons.Rounded.ArrowUpward, "Move up") { up(); onDismiss() } }
                ctx.onMoveDown?.let { down -> SheetAction(Icons.Rounded.ArrowDownward, "Move down") { down(); onDismiss() } }
            }
            SheetAction(Icons.AutoMirrored.Rounded.QueueMusic, "Play next") { vm.playNext(song); onDismiss() }
            SheetAction(Icons.Rounded.Add, "Add to queue") { vm.addToQueue(song); onDismiss() }
            SheetAction(Icons.Rounded.Radio, "Go to song radio") { vm.startRadio(song); onDismiss() }
            val isHidden = song.id in hiddenIds
            SheetAction(if (isHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                if (isHidden) "Unhide song" else "Hide song") { vm.setHidden(song, !isHidden); onDismiss() }
            song.albumId?.let { id ->
                SheetAction(Icons.Rounded.Album, "Go to album") { onDismiss(); beforeNavigate(); nav.album(id) }
            }
            song.artistId?.let { id ->
                SheetAction(Icons.Rounded.Person, "Go to artist") { onDismiss(); beforeNavigate(); nav.artist(id) }
            }
            onSleepTimer?.let { open -> SheetAction(Icons.Rounded.Bedtime, "Sleep timer") { onDismiss(); open() } }
            SheetAction(Icons.Rounded.Info, "Song info") { showInfo = true }
            SheetAction(Icons.Rounded.Share, "Share") { vm.share(song.id, "${song.title} · ${song.artist.orEmpty()}") }
        }
    }
}

/** Track details as Navidrome reports them. */
@Composable
fun SongInfoDialog(song: Song, onDismiss: () -> Unit) {
    val rows = listOfNotNull(
        "Title" to song.title,
        song.artist?.let { "Artist" to it },
        song.album?.let { "Album" to it },
        song.track?.let { "Track" to (song.discNumber?.let { d -> "$d-" }.orEmpty() + it) },
        song.year?.let { "Year" to "$it" },
        song.genre?.let { "Genre" to it },
        "Duration" to formatDuration(song.duration),
        song.suffix?.let { "Format" to it.uppercase() + (song.bitRate?.let { b -> " · $b kbps" }.orEmpty()) },
        song.playCount?.let { "Plays" to "$it" },
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Song info") },
        text = {
            Column {
                rows.forEach { (k, v) ->
                    Row(Modifier.padding(vertical = 3.dp)) {
                        Text(k, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, modifier = Modifier.width(84.dp))
                        Text(v, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Opens Android's share sheet when a share link arrives. */
@Composable
fun ShareEffect(vm: PlayerViewModel) {
    val context = LocalContext.current
    val link by vm.shareLink.collectAsStateWithLifecycle()
    LaunchedEffect(link) {
        val url = link ?: return@LaunchedEffect
        context.startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share"))
        vm.shareHandled()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(songs: List<Song>, onDismiss: () -> Unit, vm: PlayerViewModel = hiltViewModel()) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (playlists == null) vm.loadPlaylists() }

    if (creating) {
        NamePlaylistDialog(title = "Name your playlist", initial = "", onDismiss = { creating = false }) { name ->
            vm.createPlaylistWith(name, songs); creating = false; onDismiss()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding()) {
            Text("Add to playlist", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            SheetAction(Icons.Rounded.Add, "New playlist") { creating = true }
            when (val list = playlists) {
                null -> LoadingBox(Modifier.heightIn(max = 160.dp))
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list, key = { it.id }) { p ->
                        Row(Modifier.fillMaxWidth().clickable { vm.addToPlaylist(p, songs); onDismiss() }
                            .padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            CoverImage(vm.extras.cover(p), Modifier.size(48.dp), sizePx = 120)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${p.songCount ?: 0} songs", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NamePlaylistDialog(title: String, initial: String, initialDescription: String? = null,
                       onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TuneColors.SurfaceHighest,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun SheetAction(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = TuneColors.TextMuted, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)).background(androidx.compose.ui.graphics.Color.Transparent),
            contentAlignment = Alignment.Center) { Icon(icon, null, tint = tint) }
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
