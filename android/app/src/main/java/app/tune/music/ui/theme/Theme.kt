package app.tune.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import app.tune.music.R
import androidx.compose.ui.unit.sp

/** Tune's palette. Background and accent follow the user's choice in Settings > Appearance. */
object TuneColors {
    val Background: Color get() = AppearanceState.background.background
    val Surface: Color get() = AppearanceState.background.surface
    val SurfaceHigh: Color get() = AppearanceState.background.surfaceHigh
    val SurfaceHighest: Color get() = AppearanceState.background.surfaceHighest
    val Accent: Color get() = AppearanceState.accent.color
    val AccentDim: Color get() = lerp(AppearanceState.accent.color, Color.Black, 0.3f)
    val Text = Color(0xFFFFFFFF)
    val TextMuted = Color(0xFFB3B3B3)
    val TextFaint = Color(0xFF727272)
    val Error = Color(0xFFFF6B6B)

    /** Colors for genre tiles (picked by name hash). */
    val Tiles = listOf(
        Color(0xFF8C3B5E), Color(0xFF2E6B8F), Color(0xFF5B4A9E), Color(0xFF2F7D5B),
        Color(0xFFB0562B), Color(0xFF7A3F8F), Color(0xFF346F6A), Color(0xFF9C4040),
        Color(0xFF4F5F9E), Color(0xFF8A6A2B),
    )
}

private fun scheme() = darkColorScheme(
    primary = TuneColors.Accent,
    onPrimary = Color(0xFF1A0E05),
    secondary = TuneColors.Accent,
    onSecondary = Color(0xFF1A0E05),
    background = TuneColors.Background,
    onBackground = TuneColors.Text,
    surface = TuneColors.Background,
    onSurface = TuneColors.Text,
    surfaceVariant = TuneColors.SurfaceHigh,
    onSurfaceVariant = TuneColors.TextMuted,
    surfaceContainer = TuneColors.Surface,
    surfaceContainerHigh = TuneColors.SurfaceHigh,
    surfaceContainerHighest = TuneColors.SurfaceHighest,
    surfaceContainerLow = TuneColors.Surface,
    outline = TuneColors.TextFaint,
    outlineVariant = TuneColors.SurfaceHighest,
    error = TuneColors.Error,
)

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: FontWeight) =
    Font(R.font.inter, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

/** Inter (SIL Open Font License), bundled as a variable font. */
val Inter = FontFamily(
    inter(FontWeight.Normal), inter(FontWeight.Medium), inter(FontWeight.SemiBold),
    inter(FontWeight.Bold), inter(FontWeight.ExtraBold), inter(FontWeight.Black),
)

private val base = Typography()
private fun TextStyle.inter(weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) =
    copy(fontFamily = Inter, fontWeight = weight, letterSpacing = spacing.sp)

private val typography = Typography(
    displayLarge = base.displayLarge.inter(FontWeight.Black, -2f),
    displayMedium = base.displayMedium.inter(FontWeight.Black, -1.5f),
    displaySmall = base.displaySmall.inter(FontWeight.ExtraBold, -1f),
    headlineLarge = base.headlineLarge.inter(FontWeight.ExtraBold, -0.8f),
    headlineMedium = base.headlineMedium.copy(fontSize = 24.sp).inter(FontWeight.Bold, -0.5f),
    headlineSmall = base.headlineSmall.copy(fontSize = 22.sp).inter(FontWeight.Bold, -0.3f),
    titleLarge = base.titleLarge.copy(fontSize = 20.sp).inter(FontWeight.Bold, -0.3f),
    titleMedium = base.titleMedium.inter(FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontSize = 14.sp).inter(FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp).inter(),
    bodyMedium = base.bodyMedium.inter(),
    bodySmall = base.bodySmall.copy(fontSize = 13.sp, color = TuneColors.TextMuted).inter(),
    labelLarge = base.labelLarge.inter(FontWeight.SemiBold),
    labelMedium = base.labelMedium.inter(FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp).inter(FontWeight.Bold, 1f),
)

@Composable
fun TuneTheme(content: @Composable () -> Unit) {
    // reads the chosen colours, so picking another one recolours the app right away
    MaterialTheme(colorScheme = scheme(), typography = typography, content = content)
}
