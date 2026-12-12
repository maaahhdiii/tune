package app.tune.music.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppearanceTest {
    @After fun reset() {
        AppearanceState.accent = AccentColor.GREEN
        AppearanceState.background = BackgroundStyle.DARK
    }

    @Test fun defaultIsSpotifysLook() {
        assertEquals(Color(0xFF1ED760), TuneColors.Accent)   // Spotify green
        assertEquals(Color(0xFF121212), TuneColors.Background)
    }

    @Test fun paletteFollowsTheChoice() {
        AppearanceState.accent = AccentColor.GREEN
        AppearanceState.background = BackgroundStyle.BLACK
        assertEquals(Color(0xFF1ED760), TuneColors.Accent)
        assertEquals(Color.Black, TuneColors.Background)
        assertNotEquals(TuneColors.Accent, TuneColors.AccentDim)   // a darker shade of the same colour
    }

    @Test fun surfacesGetLighterFromBackgroundUp() {
        BackgroundStyle.entries.forEach { b ->
            val l = listOf(b.background, b.surface, b.surfaceHigh, b.surfaceHighest).map { it.red + it.green + it.blue }
            assertEquals("${b.name} surfaces should get lighter", l.sorted(), l)
        }
    }
}
