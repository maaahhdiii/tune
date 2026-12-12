package app.tune.music.ui.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tune.music.ui.theme.TuneColors

/** Whether music is playing right now (provided at the top of the app), so "now playing" marks can move. */
val LocalIsPlaying = compositionLocalOf { false }

/** Each bar's own speed and range, so they never move in step (Spotify's equalizer). */
private val SPEEDS = intArrayOf(430, 610, 520, 700)
private val LOWS = floatArrayOf(0.25f, 0.35f, 0.2f, 0.3f)
private val REST = floatArrayOf(0.45f, 0.8f, 0.6f, 0.35f)

/**
 * Spotify's "now playing" mark: green bars bouncing at different speeds while music plays,
 * standing still while it's paused.
 */
@Composable
fun PlayingBars(modifier: Modifier = Modifier, playing: Boolean = LocalIsPlaying.current, size: Dp = 14.dp,
                color: Color = TuneColors.Accent, bars: Int = 4) {
    val heights: List<State<Float>> = if (playing) {
        val t = rememberInfiniteTransition(label = "bars")
        List(bars) { i ->
            t.animateFloat(LOWS[i % 4], 1f, infiniteRepeatable(tween(SPEEDS[i % 4], easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "bar$i")
        }
    } else List(bars) { i -> remember { mutableFloatStateOf(REST[i % 4]) } }
    Canvas(modifier.size(size).semantics { contentDescription = if (playing) "Playing" else "Paused" }) {
        val gap = this.size.width * 0.12f
        val w = (this.size.width - gap * (bars - 1)) / bars
        heights.forEachIndexed { i, h ->
            val bh = this.size.height * h.value
            drawRoundRect(color, Offset(i * (w + gap), this.size.height - bh), Size(w, bh), CornerRadius(w / 3))
        }
    }
}
