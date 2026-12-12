package app.tune.music.ui.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.marquee
import app.tune.music.ui.common.rememberCoverColor
import app.tune.music.ui.theme.TuneColors

@Composable
fun MiniPlayer(vm: PlayerViewModel, onExpand: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val liked by vm.liked.collectAsStateWithLifecycle()
    val song = state.current ?: return
    val color by rememberCoverColor(song.coverArt)
    var showDevices by remember { mutableStateOf(false) }
    if (showDevices) DevicesSheet(onDismiss = { showDevices = false })
    val progress = if (state.durationMs > 0) (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f

    Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(color)
                .clickable(onClick = onExpand)
                .pointerInput(Unit) {
                    var total = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            if (total < -120) vm.player.next() else if (total > 120) vm.player.previous()
                        },
                    ) { _, dx -> total += dx }
                }
        ) {
            Row(Modifier.padding(start = 8.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(song.coverArt, Modifier.size(42.dp), sizePx = 120, shape = RoundedCornerShape(4.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1,
                        modifier = Modifier.marquee())
                    // like Spotify: while music plays on another device, its name shows here in green
                    if (state.remoteDevice != null) PlayingOnLine(state.remoteDevice!!, state.remoteKind)
                    else Text(song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall,
                        color = TuneColors.Text.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DevicesButton(state.remoteKind) { showDevices = true }
                val isLiked = song.id in liked
                // Spotify's add button: a plus in a circle, a filled check once the song is in Liked Songs
                IconButton(onClick = { vm.toggleLike(song) }) {
                    Icon(if (isLiked) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
                        if (isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                        tint = if (isLiked) TuneColors.Accent else TuneColors.Text, modifier = Modifier.size(28.dp))
                }
                IconButton(onClick = { vm.player.togglePlay() }) {
                    Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (state.isPlaying) "Pause" else "Play", tint = TuneColors.Text, modifier = Modifier.size(30.dp))
                }
            }
            Box(Modifier.padding(horizontal = 8.dp).fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp))
                .background(TuneColors.Text.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxWidth(progress).height(2.dp).background(TuneColors.Text))
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}
