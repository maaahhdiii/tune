package app.tune.music.ui.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.tune.music.data.api.Song
import app.tune.music.ui.common.CoverImage

/** What a mix's cover and subtitle are made from: some of its covers and artists. */
data class MixPreview(val id: String, val covers: List<String> = emptyList(), val artists: List<String> = emptyList()) {
    companion object {
        fun of(id: String, songs: List<Song>) = MixPreview(id,
            songs.mapNotNull { it.coverArt }.distinct().take(4),
            songs.mapNotNull { it.artist?.takeIf(String::isNotBlank) }.let(::byCount))

        /** Artists, the most frequent first. */
        fun byCount(names: List<String>) = names.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.map { it.key }
    }
}

/** Spotify's mix subtitle: "Nine Inch Nails, Tool and Deftones" / "…, Tool and more". */
fun mixArtistLine(artists: List<String>): String? = when {
    artists.isEmpty() -> null
    artists.size == 1 -> artists[0]
    artists.size == 2 -> "${artists[0]} and ${artists[1]}"
    artists.size == 3 -> "${artists[0]}, ${artists[1]} and ${artists[2]}"
    else -> "${artists.take(3).joinToString(", ")} and more"
}

/**
 * A mix cover like Spotify's: the mix's own artwork, tinted with the mix colour at the bottom,
 * a small mark in the corner, the title over it and a solid colour band along the edge.
 */
@Composable
fun MixArt(id: String, covers: List<String>, modifier: Modifier = Modifier, titleSize: TextUnit,
           shape: Shape = RoundedCornerShape(4.dp), cornerMark: Dp = 18.dp) {
    val color = Mixes.color(id)
    Box(modifier.clip(shape).background(color)) {
        when {
            covers.size >= 4 -> Column(Modifier.fillMaxSize()) {
                for (row in 0..1) Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (col in 0..1) CoverImage(covers[row * 2 + col], Modifier.weight(1f).fillMaxHeight(),
                        sizePx = 300, shape = RectangleShape)
                }
            }
            covers.isNotEmpty() -> CoverImage(covers[0], Modifier.fillMaxSize(), sizePx = 600, shape = RectangleShape)
        }
        // the photo fades into the mix colour where the title sits
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.15f), 0.45f to Color.Transparent, 1f to color.copy(alpha = 0.92f))))
        Icon(Icons.Rounded.GraphicEq, null, tint = Color.White,
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp).size(cornerMark))
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            Text(Mixes.title(id), color = Color.White, fontSize = titleSize, fontWeight = FontWeight.ExtraBold,
                lineHeight = 1.05.em, letterSpacing = (-0.02).em, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp))
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.06f).background(color))
        }
    }
}
