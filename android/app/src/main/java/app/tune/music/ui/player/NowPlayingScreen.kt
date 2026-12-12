package app.tune.music.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Share
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.tune.music.ui.LocalAppNav
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.formatMs
import app.tune.music.ui.common.marquee
import app.tune.music.ui.common.rememberCoverColor
import app.tune.music.ui.theme.TuneColors

/** Where the music comes from, as Spotify writes it above the player ("Playing from Playlist"). */
fun contextKind(contextId: String?): String = when {
    contextId == null -> "Playing from"
    contextId.startsWith("sp:playlist") || contextId.startsWith("PLAYLIST") -> "Playing from Playlist"
    contextId.startsWith("sp:liked") || contextId.startsWith("LIKED") -> "Playing from Playlist"
    contextId.startsWith("sp:album") || contextId.startsWith("ALBUM") -> "Playing from Album"
    contextId.startsWith("sp:artist") || contextId.startsWith("ARTIST") -> "Playing from Artist"
    contextId.startsWith("RADIO") -> "Playing from Radio"
    contextId.startsWith("search") -> "Playing from Search"
    else -> "Playing from"
}

/**
 * Spotify's Now Playing: the artwork fills the screen behind everything (moving slowly, Tune's stand-in for
 * Spotify's video backgrounds), the song and controls sit at the bottom, and the lyrics card is below them.
 */
@Composable
fun NowPlayingScreen(vm: PlayerViewModel, onCollapse: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val liked by vm.liked.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val song = state.current ?: return
    val nav = LocalAppNav.current
    val color by rememberCoverColor(song.coverArt)
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showDevices by remember { mutableStateOf(false) }
    val zoom by rememberInfiniteTransition(label = "canvas").animateFloat(
        1f, 1.14f, infiniteRepeatable(tween(20_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")

    BoxWithConstraints(Modifier.fillMaxSize().background(color).clickable(enabled = false) {}) {
        val pageHeight = maxHeight
        // the artwork, full screen
        Crossfade(song.coverArt, animationSpec = tween(600), label = "artwork", modifier = Modifier.fillMaxSize()) { cover ->
            CoverImage(cover, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }, sizePx = 1000,
                shape = RectangleShape)
        }
        // shade at the top and bottom so the text stays readable on any picture
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.55f), 0.22f to Color.Transparent, 0.45f to Color.Transparent,
            0.72f to Color.Black.copy(alpha = 0.55f), 1f to Color.Black.copy(alpha = 0.9f))))

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().height(pageHeight).statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
                // top bar
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, "Close player", modifier = Modifier.size(34.dp)) }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(contextKind(state.contextId), fontSize = 13.sp, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
                        Text(state.contextName ?: song.album.orEmpty(), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { showActions = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = Color.White) }
                }

                // the open middle: swipe sideways to skip, like on the artwork before
                Box(Modifier.weight(1f).fillMaxWidth().pointerInput(song.id) {
                    var total = 0f
                    detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
                        if (total < -150) vm.player.next() else if (total > 150) vm.player.previous()
                    }) { _, dx -> total += dx }
                })

                // the song
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(song.coverArt, Modifier.size(56.dp), sizePx = 200, shape = RoundedCornerShape(4.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(song.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1,
                            modifier = Modifier.marquee())
                        Text(song.artist.orEmpty(), fontSize = 17.sp, color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = song.artistId != null) {
                                song.artistId?.let { onCollapse(); nav.artist(it) }
                            })
                    }
                    val isLiked = song.id in liked
                    // Spotify's add button: a plus in a circle, a green check once it's in Liked Songs
                    IconButton(onClick = { vm.toggleLike(song) }, modifier = Modifier.size(48.dp)) {
                        Icon(if (isLiked) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
                            if (isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                            tint = if (isLiked) TuneColors.Accent else Color.White, modifier = Modifier.size(32.dp))
                    }
                }

                Spacer(Modifier.height(14.dp))
                SeekBar(state.positionMs, state.durationMs, onSeek = { vm.player.seekTo(it) })

                // transport controls
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    ToggleIcon(Icons.Rounded.Shuffle, if (state.smart) "Smart Shuffle" else "Shuffle", state.shuffle,
                        sparkle = state.smart) { vm.player.toggleShuffle() }
                    IconButton(onClick = { vm.player.previous() }, modifier = Modifier.size(64.dp)) {
                        Icon(Icons.Rounded.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(44.dp))
                    }
                    Box(Modifier.size(76.dp).clip(CircleShape).background(Color.White).clickable { vm.player.togglePlay() },
                        contentAlignment = Alignment.Center) {
                        Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (state.isPlaying) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(40.dp))
                        if (state.isBuffering) CircularProgressIndicator(Modifier.fillMaxSize(), color = TuneColors.Accent, strokeWidth = 2.dp)
                    }
                    IconButton(onClick = { vm.player.next() }, modifier = Modifier.size(64.dp)) {
                        Icon(Icons.Rounded.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(44.dp))
                    }
                    ToggleIcon(if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        "Repeat", state.repeatMode != Player.REPEAT_MODE_OFF) { vm.player.cycleRepeat() }
                }

                // the computer's volume, while the phone controls it
                state.remoteVolume?.let { v -> RemoteVolume(v, Modifier.padding(top = 4.dp)) { vm.player.setRemoteVolume(it) } }

                // devices at the left; share and queue at the right
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).clickable { showDevices = true },
                        verticalAlignment = Alignment.CenterVertically) {
                        DevicesButton(state.remoteKind) { showDevices = true }
                        state.remoteDevice?.let { PlayingOnLine(it, null) }
                    }
                    if (state.sleepAt != null) IconButton(onClick = { showSleep = true }) {
                        Icon(Icons.Rounded.Bedtime, "Sleep timer", tint = TuneColors.Accent)
                    }
                    IconButton(onClick = { vm.share(song.id, "${song.title} · ${song.artist.orEmpty()}") }) {
                        Icon(Icons.Rounded.Share, "Share", tint = Color.White)
                    }
                    IconButton(onClick = { showQueue = true }) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Queue", tint = Color.White)
                    }
                }
            }

            // below the player: the lyrics card, like Spotify's
            (lyrics as? LyricsState.Ready)?.let { ready ->
                LyricsCard(ready, state.positionMs, color, onOpen = { showLyrics = true })
            }
            Spacer(Modifier.navigationBarsPadding().height(24.dp))
        }

        if (showLyrics) FullLyrics(song.title, song.artist.orEmpty(), lyrics, state.positionMs, state.isPlaying, color,
            onSeek = { vm.player.seekTo(it) }, onTogglePlay = { vm.player.togglePlay() }, onClose = { showLyrics = false })
    }

    BackHandler(enabled = showLyrics) { showLyrics = false }
    ShareEffect(vm)
    if (showSleep) SleepTimerSheet(vm, onDismiss = { showSleep = false })
    if (showQueue) QueueSheet(vm, onDismiss = { showQueue = false })
    if (showDevices) DevicesSheet(onDismiss = { showDevices = false })
    if (showActions) SongActionsSheet(song, onDismiss = { showActions = false }, beforeNavigate = onCollapse,
        onSleepTimer = { showSleep = true })
}

/** Shuffle and repeat: green with a dot under them when on. */
@Composable
private fun ToggleIcon(icon: ImageVector, label: String, on: Boolean, sparkle: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = label; selected = on },
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (on) TuneColors.Accent else Color.White, modifier = Modifier.size(28.dp))
        // Smart Shuffle: the shuffle arrows with a small sparkle
        if (sparkle) Icon(Icons.Rounded.AutoAwesome, null, tint = TuneColors.Accent,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 6.dp, top = 6.dp).size(12.dp))
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp).clip(CircleShape).background(TuneColors.Accent))
    }
}

/** Spotify's thin progress bar: white line, small round knob, the times underneath. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1)
    val seek by rememberUpdatedState(onSeek)
    val frac = drag ?: (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(28.dp)
                .pointerInput(duration) {
                    detectTapGestures { o -> seek(((o.x / size.width).coerceIn(0f, 1f) * duration).toLong()) }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { drag?.let { seek((it * duration).toLong()) }; drag = null },
                        onDragCancel = { drag = null },
                    ) { change, _ -> drag = (change.position.x / size.width).coerceIn(0f, 1f) }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val knob = if (drag != null) 16.dp else 12.dp
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f)))
            Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White))
            Box(Modifier.offset(x = (maxWidth * frac - knob / 2).coerceAtLeast(0.dp)).size(knob).clip(CircleShape).background(Color.White))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatMs((frac * duration).toLong()), fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f))
            Text(formatMs(durationMs), fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f))
        }
    }
}

/** The card under the player: the lyrics around the current line; tap for all of them. */
@Composable
private fun LyricsCard(state: LyricsState.Ready, positionMs: Long, color: Color, onOpen: () -> Unit) {
    val lines = state.lyrics.line
    val synced = state.lyrics.synced
    val current = if (synced) lines.indexOfLast { (it.start ?: Long.MAX_VALUE) <= positionMs } else -1
    val from = if (synced) (current - 1).coerceAtLeast(0) else 0
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(color.copy(alpha = 1f).lighten()).clickable(onClick = onOpen).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Lyrics", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            Box(Modifier.size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.3f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.OpenInFull, "Show all lyrics", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        lines.drop(from).take(7).forEachIndexed { k, line ->
            val i = from + k
            Text(line.value.ifBlank { "♪" }, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp,
                color = when {
                    !synced || i == current -> Color.White
                    i < current -> Color.White.copy(alpha = 0.55f)
                    else -> Color.Black.copy(alpha = 0.75f)
                }, modifier = Modifier.padding(vertical = 3.dp))
        }
    }
}

private fun Color.lighten(): Color = androidx.compose.ui.graphics.lerp(this, Color.White, 0.18f)

/** All the lyrics, full screen on the song's colour, following the music. */
@Composable
private fun FullLyrics(title: String, artist: String, lyrics: LyricsState, positionMs: Long, isPlaying: Boolean, color: Color,
                       onSeek: (Long) -> Unit, onTogglePlay: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().background(color.lighten()).clickable(enabled = false) {}
        .statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Close lyrics", tint = Color.White, modifier = Modifier.size(34.dp)) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(artist, fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.size(48.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { LyricsPanel(lyrics, positionMs, onSeek) }
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Color.White).clickable(onClick = onTogglePlay), contentAlignment = Alignment.Center) {
                Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (isPlaying) "Pause" else "Play",
                    tint = Color.Black, modifier = Modifier.size(34.dp))
            }
        }
    }
}

@Composable
private fun LyricsPanel(state: LyricsState, positionMs: Long, onSeek: (Long) -> Unit) {
    when (state) {
        LyricsState.Loading -> CircularProgressIndicator(color = TuneColors.Accent)
        LyricsState.None -> Text("Looks like we don't have the lyrics for this song.", color = TuneColors.Text.copy(alpha = 0.7f),
            textAlign = TextAlign.Center)
        is LyricsState.Ready -> {
            val lines = state.lyrics.line
            val synced = state.lyrics.synced
            val current = if (synced) lines.indexOfLast { (it.start ?: Long.MAX_VALUE) <= positionMs } else -1
            val listState = rememberLazyListState()
            LaunchedEffect(current) { if (current > 1) listState.animateScrollToItem(current - 1) }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)),
                contentPadding = PaddingValues(vertical = 24.dp)) {
                itemsIndexed(lines) { i, line ->
                    val active = !synced || i == current
                    Text(
                        line.value.ifBlank { "♪" },
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = when {
                            !synced || active -> Color.White
                            i < current -> Color.White.copy(alpha = 0.55f)
                            else -> Color.Black.copy(alpha = 0.75f)
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                            .clickable(enabled = synced && line.start != null) { line.start?.let(onSeek) },
                    )
                }
                if (state.lyrics.source == "lrclib") item {
                    Text("Lyrics provided by LRCLIB", color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 20.dp))
                }
                item { Spacer(Modifier.height(120.dp)) }
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text("Sleep timer", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            val sleepAt = state.sleepAt
            if (sleepAt != null) {
                val label = if (sleepAt < 0) "Stops at the end of this song"
                    else "Stops in ${((sleepAt - System.currentTimeMillis()) / 60_000).coerceAtLeast(1)} min"
                Text(label, style = MaterialTheme.typography.bodyMedium, color = TuneColors.Accent,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            listOf(5, 10, 15, 30, 45, 60).forEach { m ->
                SheetAction(Icons.Rounded.Bedtime, "$m minutes") { vm.player.setSleepTimer(m); onDismiss() }
            }
            SheetAction(Icons.Rounded.Bedtime, "End of song") { vm.player.setSleepTimer(0); onDismiss() }
            if (sleepAt != null) SheetAction(Icons.Rounded.Bedtime, "Turn off timer", tint = TuneColors.Error) {
                vm.player.cancelSleepTimer(); onDismiss()
            }
        }
    }
}
