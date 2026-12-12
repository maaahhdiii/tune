package app.tune.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.player.QueueEntry
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.SongRow
import app.tune.music.ui.theme.TuneColors
import kotlin.math.roundToInt

private val ROW_HEIGHT = 64.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }

    // Drag state: which row is being dragged and how far.
    var dragging by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState()
    val canReorder = !state.shuffle
    var menuFor by remember { mutableStateOf<app.tune.music.data.api.Song?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text("Now playing", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            state.current?.let { SongRow(it, isCurrent = true, onClick = onDismiss, onMore = { menuFor = it }) }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Next from: ${state.contextName ?: "your queue"}", style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (canReorder) "Hold and drag to reorder · swipe to remove" else "Turn off shuffle to reorder",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (state.upNext.isNotEmpty()) TextButton(onClick = { vm.player.clearUpNext() }) { Text("Clear") }
            }
            if (state.upNext.isEmpty()) {
                Text("Nothing up next. Use \"Add to queue\" on any song.", style = MaterialTheme.typography.bodyMedium,
                    color = TuneColors.TextMuted, modifier = Modifier.padding(16.dp))
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(state.upNext, key = { _, e -> "${e.index}-${e.song.id}" }) { pos, entry ->
                    val isDragged = dragging == pos
                    // Rows between the dragged row's start and its current target shift to make room.
                    val target = dragging?.let { d -> (d + (dragOffset / rowPx).roundToInt()).coerceIn(0, state.upNext.lastIndex) }
                    val shift = when {
                        dragging == null || isDragged || target == null -> 0f
                        pos in (dragging!! + 1)..target -> -rowPx
                        pos in target until dragging!! -> rowPx
                        else -> 0f
                    }
                    val dismiss = rememberSwipeToDismissBoxState(confirmValueChange = {
                        if (it != SwipeToDismissBoxValue.Settled) vm.player.removeFromQueue(entry.index)
                        it != SwipeToDismissBoxValue.Settled
                    })
                    Box(Modifier.zIndex(if (isDragged) 1f else 0f).graphicsLayer {
                        translationY = if (isDragged) dragOffset else shift
                    }) {
                        SwipeToDismissBox(dismiss, enableDismissFromStartToEnd = dragging == null,
                            enableDismissFromEndToStart = dragging == null, backgroundContent = {
                            Box(Modifier.fillMaxSize().background(TuneColors.Error.copy(alpha = 0.3f)).padding(horizontal = 24.dp),
                                contentAlignment = Alignment.CenterEnd) { Icon(Icons.Rounded.Delete, "Remove") }
                        }) {
                            QueueRow(entry, isDragged,
                                onClick = { vm.player.skipTo(entry.index) },
                                handle = if (!canReorder) Modifier else Modifier.pointerInput(entry.index) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            dragging = pos; dragOffset = 0f
                                        },
                                        onDragEnd = {
                                            val from = dragging
                                            if (from != null) {
                                                val to = (from + (dragOffset / rowPx).roundToInt()).coerceIn(0, state.upNext.lastIndex)
                                                vm.player.moveQueueItem(state.upNext[from].index, state.upNext[to].index)
                                            }
                                            dragging = null; dragOffset = 0f
                                        },
                                        onDragCancel = { dragging = null; dragOffset = 0f },
                                    ) { change, amount -> change.consume(); dragOffset += amount.y }
                                })
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
    menuFor?.let { SongActionsSheet(it, onDismiss = { menuFor = null }, beforeNavigate = onDismiss, vm = vm) }
}

@Composable
private fun QueueRow(entry: QueueEntry, lifted: Boolean, onClick: () -> Unit, handle: Modifier) {
    Row(
        Modifier.fillMaxWidth().height(ROW_HEIGHT)
            .then(if (lifted) Modifier.shadow(12.dp) else Modifier)
            .background(if (lifted) TuneColors.SurfaceHighest else TuneColors.SurfaceHigh)
            .clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(entry.song.coverArt, Modifier.size(44.dp), sizePx = 120)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val tag = when (entry.suggested) { "smart" -> " • Smart Shuffle"; "autoplay" -> " • Autoplay"; else -> "" }
            Text(entry.song.artist.orEmpty() + tag, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(handle.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DragHandle, "Reorder", tint = TuneColors.TextMuted)
        }
    }
}
