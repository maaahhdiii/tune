package app.tune.music.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tune.music.ui.theme.AccentColor
import app.tune.music.ui.theme.AppearanceState
import app.tune.music.ui.theme.BackgroundStyle
import app.tune.music.ui.theme.TuneColors

/** Row of colour dots; the chosen one has a check. The whole app changes colour as soon as one is tapped. */
@Composable
fun AccentPicker(onPick: (AccentColor) -> Unit) {
    val current = AppearanceState.accent
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Accent colour", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        Text("${current.label} · buttons, progress and what's playing", style = MaterialTheme.typography.bodySmall,
            color = TuneColors.TextMuted, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(12.dp))
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(AccentColor.entries) { a ->
                val chosen = a == current
                Box(Modifier.size(44.dp).clip(CircleShape).background(a.color)
                    .then(if (chosen) Modifier.border(3.dp, TuneColors.Text, CircleShape) else Modifier)
                    .clickable(role = Role.RadioButton) { onPick(a) }
                    .semantics { contentDescription = a.label; selected = chosen },
                    contentAlignment = Alignment.Center) {
                    if (chosen) Icon(Icons.Rounded.Check, null, tint = Color.Black, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/** Three small previews of the app in each background colour. */
@Composable
fun BackgroundPicker(onPick: (BackgroundStyle) -> Unit) {
    val current = AppearanceState.background
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Background", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        Text(current.description, style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted,
            modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BackgroundStyle.entries.forEach { b ->
                val chosen = b == current
                Column(Modifier.weight(1f).clickable(role = Role.RadioButton) { onPick(b) }.semantics { selected = chosen },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    MiniApp(b, Modifier.fillMaxWidth().aspectRatio(0.62f).clip(RoundedCornerShape(10.dp))
                        .border(if (chosen) 3.dp else 1.dp, if (chosen) TuneColors.Accent else TuneColors.SurfaceHighest, RoundedCornerShape(10.dp)))
                    Text(b.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (chosen) TuneColors.Accent else TuneColors.Text, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/** A tiny sketch of a Tune screen: cover, a few rows and the play button, in the given background. */
@Composable
private fun MiniApp(b: BackgroundStyle, modifier: Modifier) {
    Column(modifier.background(b.background).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(4.dp)).background(b.surfaceHighest))
        repeat(3) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(2.dp)).background(b.surfaceHigh))
                Spacer(Modifier.width(4.dp))
                Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(b.surfaceHighest))
            }
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(b.surface).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(b.surfaceHighest))
            Spacer(Modifier.width(4.dp))
            Box(Modifier.size(12.dp).clip(CircleShape).background(TuneColors.Accent))
        }
    }
}
