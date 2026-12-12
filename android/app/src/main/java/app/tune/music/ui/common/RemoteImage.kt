package app.tune.music.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.tune.music.ui.theme.TuneColors
import coil.compose.AsyncImage

/** Artwork from a full URL (Spotify / MusicBrainz images), with the same placeholder as [CoverImage]. */
@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(4.dp),
    placeholder: ImageVector = Icons.Rounded.MusicNote,
) {
    Box(modifier.clip(shape).background(TuneColors.SurfaceHighest), contentAlignment = Alignment.Center) {
        Icon(placeholder, null, tint = TuneColors.TextFaint, modifier = Modifier.fillMaxSize(0.38f))
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}
