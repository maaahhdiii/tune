package app.tune.music.ui.collection

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import app.tune.music.data.api.Song
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.theme.TuneColors
import kotlinx.coroutines.launch

sealed interface CoverChange {
    class New(val jpeg: ByteArray) : CoverChange
    data object Remove : CoverChange
}

/** What Spotify's "Edit playlist" saves at once. [songIds] is null when the songs didn't change. */
data class PlaylistEdits(val name: String, val description: String, val songIds: List<String>?, val cover: CoverChange?)

private val ROW = 64.dp

/** Spotify's Edit playlist screen: picture, name, description, and the songs (remove, drag to reorder). */
@Composable
fun EditPlaylistDialog(
    ui: CollectionUi,
    hasOwnCover: Boolean,
    makeJpeg: suspend (Uri) -> ByteArray,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (PlaylistEdits) -> Unit,
) {
    var name by remember { mutableStateOf(ui.title) }
    var description by remember { mutableStateOf(ui.description.orEmpty()) }
    var cover by remember { mutableStateOf<CoverChange?>(null) }
    val songs = remember { mutableStateListOf<Pair<Int, Song>>().apply { addAll(ui.songs.withIndex().map { it.index to it.value }) } }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            runCatching { makeJpeg(uri) }.onSuccess { cover = CoverChange.New(it) }.onFailure { onError("Couldn't read that picture") }
        }
    }
    val preview = remember(cover) { (cover as? CoverChange.New)?.jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    var dragging by remember { mutableStateOf<Int?>(null) }     // the original index of the song being dragged
    var offset by remember { mutableFloatStateOf(0f) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(TuneColors.Background).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Cancel") }
                Text("Edit playlist", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val ids = songs.map { it.second.id }
                    onSave(PlaylistEdits(name.trim(), description.trim(), ids.takeIf { it != ui.songs.map { s -> s.id } }, cover))
                }) { Text("Save", color = if (name.isNotBlank()) TuneColors.Text else TuneColors.TextFaint, fontWeight = FontWeight.Bold) }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(150.dp).shadow(16.dp, RoundedCornerShape(4.dp)).clip(RoundedCornerShape(4.dp))) {
                            when {
                                preview != null -> Image(preview, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                cover == CoverChange.Remove -> CoverImage(null, Modifier.fillMaxSize())
                                else -> CoverImage(ui.coverArt, Modifier.fillMaxSize(), sizePx = 400)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                                Text("Change image", color = TuneColors.Text)
                            }
                            if (cover is CoverChange.New || (hasOwnCover && cover == null)) {
                                TextButton(onClick = { cover = CoverChange.Remove }) { Text("Remove image", color = TuneColors.TextMuted) }
                            }
                        }
                    }
                }
                item {
                    val colors = TextFieldDefaults.colors(focusedContainerColor = TuneColors.Background, unfocusedContainerColor = TuneColors.Background,
                        focusedIndicatorColor = TuneColors.Text, unfocusedIndicatorColor = TuneColors.TextFaint, cursorColor = TuneColors.Accent)
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        TextField(name, { name = it.take(100) }, singleLine = true, label = { Text("Name") }, colors = colors,
                            textStyle = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth())
                        TextField(description, { description = it.take(300) }, label = { Text("Description") }, placeholder = { Text("Add description") },
                            colors = colors, maxLines = 4, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                }
                itemsIndexed(songs, key = { _, s -> s.first }) { _, (orig, song) ->
                    val isDragged = dragging == orig
                    Row(Modifier.fillMaxWidth().height(ROW).zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragged) offset else 0f }
                        .background(if (isDragged) TuneColors.SurfaceHighest else TuneColors.Background)
                        .padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { songs.removeAll { it.first == orig } }) {
                            Icon(Icons.Rounded.RemoveCircleOutline, "Remove ${song.title}", tint = TuneColors.TextMuted)
                        }
                        CoverImage(song.coverArt, Modifier.size(44.dp), sizePx = 120)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // drag the handle up or down: the song swaps places as it passes its neighbours
                        Icon(Icons.Rounded.DragHandle, "Drag to reorder", tint = TuneColors.TextMuted,
                            modifier = Modifier.size(48.dp).padding(12.dp).pointerInput(orig) {
                                detectDragGestures(
                                    onDragStart = { dragging = orig; offset = 0f },
                                    onDragEnd = { dragging = null; offset = 0f },
                                    onDragCancel = { dragging = null; offset = 0f },
                                ) { change, amount ->
                                    change.consume()
                                    offset += amount.y
                                    val at = songs.indexOfFirst { it.first == orig }
                                    if (offset > rowPx / 2 && at < songs.size - 1) {
                                        songs.add(at + 1, songs.removeAt(at)); offset -= rowPx
                                    } else if (offset < -rowPx / 2 && at > 0) {
                                        songs.add(at - 1, songs.removeAt(at)); offset += rowPx
                                    }
                                }
                            })
                    }
                }
                if (songs.isEmpty()) item {
                    Text("No songs", color = TuneColors.TextMuted, modifier = Modifier.padding(24.dp))
                }
            }
        }
    }
}
