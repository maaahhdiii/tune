package app.tune.music.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tune.music.data.playlists.PlaylistExtras
import app.tune.music.player.PlayerController
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.player.NamePlaylistDialog
import app.tune.music.ui.player.SheetAction
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Pins and folders for anything in Your Library, shared with the PC app through the server. */
@HiltViewModel
class LibraryActionsViewModel @Inject constructor(val extras: PlaylistExtras, private val player: PlayerController) : ViewModel() {
    private fun run(done: String?, op: suspend () -> String?) = viewModelScope.launch {
        runCatching { op() }
            .onSuccess { (it ?: done)?.let(player.messages::tryEmit) }
            .onFailure { player.messages.tryEmit("Couldn't save Your Library: ${it.userMessage()}") }
    }
    fun togglePin(key: String) = run(null) { extras.togglePin(key) }
    fun moveTo(key: String, folderId: String?, folderName: String?) =
        run(if (folderId == null) "Removed from ${folderName ?: "folder"}" else "Moved to $folderName") { extras.moveToFolder(key, folderId); null }
    fun newFolder(name: String, withKey: String? = null) = run("Created “$name”") { extras.createFolder(name, withKey); null }
    fun renameFolder(id: String, name: String) = run("Folder renamed") { extras.renameFolder(id, name); null }
    fun deleteFolder(id: String) = run("Folder deleted") { extras.deleteFolder(id); null }
    fun refresh() = viewModelScope.launch { extras.refresh() }
}

/**
 * The long-press sheet of an item in Your Library (or a page's "more" sheet): Pin, Move to folder,
 * Remove from folder. [more] adds the item's own actions above them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryItemSheet(key: String, title: String, onDismiss: () -> Unit, vm: LibraryActionsViewModel = hiltViewModel(),
                     more: @Composable ColumnScope.() -> Unit = {}) {
    val layout by vm.extras.layout.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val inside = layout.folders.firstOrNull { key in it.items }
    if (naming) NamePlaylistDialog("Name your folder", "New Folder", onDismiss = { naming = false }) { name ->
        naming = false; vm.newFolder(name, key); onDismiss()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            if (picking) {
                SheetAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { picking = false }
                SheetAction(Icons.Rounded.CreateNewFolder, "Create folder") { naming = true }
                layout.folders.forEach { f ->
                    SheetAction(Icons.Rounded.Folder, f.name, tint = if (f.id == inside?.id) TuneColors.Accent else TuneColors.TextMuted) {
                        vm.moveTo(key, f.id, f.name); onDismiss()
                    }
                }
            } else {
                more()
                SheetAction(Icons.Rounded.PushPin, if (key in layout.pins) "Unpin" else "Pin",
                    tint = if (key in layout.pins) TuneColors.Accent else TuneColors.TextMuted) { vm.togglePin(key); onDismiss() }
                if (!key.startsWith("folder:")) {
                    SheetAction(Icons.Rounded.Folder, "Move to folder") { picking = true }
                    inside?.let { f -> SheetAction(Icons.Rounded.Close, "Remove from ${f.name}") { vm.moveTo(key, null, f.name); onDismiss() } }
                }
            }
        }
    }
}
