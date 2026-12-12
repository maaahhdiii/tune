package app.tune.music.ui.common

import androidx.compose.ui.draw.alpha
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import app.tune.music.data.api.Song
import app.tune.music.ui.theme.TuneColors
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Builds an authenticated cover-art URL: (coverArtId, sizePx) -> url. */
val LocalCoverUrl = staticCompositionLocalOf<(String?, Int) -> String?> { { _, _ -> null } }

@Composable
fun CoverImage(
    coverId: String?,
    modifier: Modifier = Modifier,
    sizePx: Int = 300,
    shape: Shape = RoundedCornerShape(4.dp),
    placeholder: ImageVector = Icons.Rounded.MusicNote,
) {
    val url = LocalCoverUrl.current(coverId, sizePx)
    Box(modifier.clip(shape).background(TuneColors.SurfaceHighest), contentAlignment = Alignment.Center) {
        Icon(placeholder, null, tint = TuneColors.TextFaint, modifier = Modifier.fillMaxSize(0.38f))
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize())
        }
    }
}

private val colorCache = ConcurrentHashMap<String, Color>()

/** Dark, saturated color pulled from the cover, animated when it changes. */
@Composable
fun rememberCoverColor(coverId: String?, fallback: Color = TuneColors.SurfaceHighest): State<Color> {
    val context = LocalContext.current
    val url = LocalCoverUrl.current(coverId, 96)
    val target = remember(url) { mutableStateOf(url?.let { colorCache[it] } ?: fallback) }
    LaunchedEffect(url) {
        if (url == null) { target.value = fallback; return@LaunchedEffect }
        colorCache[url]?.let { target.value = it; return@LaunchedEffect }
        val result = context.imageLoader.execute(
            ImageRequest.Builder(context).data(url).allowHardware(false).size(96).build()
        )
        val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val palette = withContext(Dispatchers.Default) { Palette.from(bitmap).generate() }
        val argb = palette.getDarkVibrantColor(palette.getDarkMutedColor(palette.getDominantColor(fallback.toArgb())))
        val color = Color(argb).let { if (it.luminance() > 0.35f) it.darken(0.55f) else it }
        colorCache[url] = color
        target.value = color
    }
    return animateColorAsState(target.value, tween(600), label = "coverColor")
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
private fun Color.darken(f: Float) = Color(red * f, green * f, blue * f, alpha)

fun formatDuration(seconds: Int?): String {
    val s = (seconds ?: 0).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

fun formatMs(ms: Long): String = formatDuration((ms / 1000).toInt())

fun formatTotal(seconds: Int): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    return if (h > 0) "$h h $m min" else "$m min"
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: Pair<String, () -> Unit>? = null) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f))
        action?.let { (label, onClick) ->
            Text(label, style = MaterialTheme.typography.labelLarge, color = TuneColors.TextMuted,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick).padding(4.dp))
        }
    }
}

data class CardItem(val id: String, val title: String, val subtitle: String?, val coverArt: String?,
                    val circle: Boolean = false,
                    /** A plain image URL (e.g. Spotify artwork), used instead of [coverArt]. */
                    val imageUrl: String? = null, val onClick: () -> Unit)

@Composable
fun CardRow(items: List<CardItem>, cardSize: Dp = 148.dp) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items, key = { it.id }) { MediaCard(it, cardSize) }
    }
}

@Composable
fun MediaCard(item: CardItem, size: Dp = 148.dp) {
    Column(Modifier.width(size).clickable(onClick = item.onClick)) {
        if (item.imageUrl != null) RemoteImage(item.imageUrl, Modifier.size(size),
            shape = if (item.circle) CircleShape else RoundedCornerShape(6.dp))
        else CoverImage(item.coverArt, Modifier.size(size),
            shape = if (item.circle) CircleShape else RoundedCornerShape(6.dp))
        Spacer(Modifier.height(8.dp))
        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = if (item.circle) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth())
        item.subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = if (item.circle) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    leadingNumber: Int? = null,
    showCover: Boolean = true,
    downloaded: Boolean = false,
) {
    val isHidden = song.id in rememberHiddenSongs()
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)
            .then(if (isHidden) Modifier.alpha(0.45f) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leadingNumber != null && isCurrent -> Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { PlayingBars() }
            leadingNumber != null -> Text(
                "$leadingNumber", style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) TuneColors.Accent else TuneColors.TextMuted,
                textAlign = TextAlign.Center, modifier = Modifier.width(28.dp),
            )
            showCover -> CoverImage(song.coverArt, Modifier.size(48.dp), sizePx = 120)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) TuneColors.Accent else TuneColors.Text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurrent && leadingNumber == null) {
                    PlayingBars(size = 12.dp)
                    Spacer(Modifier.width(6.dp))
                }
                if (downloaded) {
                    Icon(Icons.Rounded.DownloadForOffline, "Downloaded", tint = TuneColors.Accent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(listOfNotNull(song.artist).joinToString() + if (isHidden) " · Hidden" else "", style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, "More", tint = TuneColors.TextMuted) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.marquee(): Modifier = this.basicMarquee(iterations = Int.MAX_VALUE)

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Spotify's loader: a thick accent ring spinning on nothing
        CircularProgressIndicator(Modifier.size(44.dp), color = TuneColors.Accent, strokeWidth = 5.dp,
            trackColor = Color.Transparent, strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

@Composable
fun MessageBox(title: String, body: String?, modifier: Modifier = Modifier,
               icon: ImageVector = Icons.Rounded.CloudOff, action: Pair<String, () -> Unit>? = null) {
    Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = TuneColors.TextFaint, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        body?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted, textAlign = TextAlign.Center)
        }
        action?.let { (label, onClick) ->
            Spacer(Modifier.height(20.dp))
            Button(onClick = onClick) { Text(label) }
        }
    }
}

@Composable
fun <T> LoadableContent(state: Loadable<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
    when (state) {
        Loadable.Loading -> LoadingBox()
        is Loadable.Error -> MessageBox("Couldn't load this", state.message, action = "Try again" to onRetry)
        is Loadable.Ready -> content(state.data)
    }
}

@Composable
fun CircleIcon(icon: ImageVector, contentDescription: String, size: Dp, background: Color, tint: Color,
               onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.size(size).pressable(onClick = onClick).clip(CircleShape).background(background),
        contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

/** Click with a small press-down scale and optional haptic tick, used on primary controls. */
@Composable
fun Modifier.pressable(haptic: Boolean = true, enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(stiffness = 600f), label = "press")
    val feedback = LocalHapticFeedback.current
    return this
        .scale(scale)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
            if (haptic) feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
}
