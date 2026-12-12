package app.tune.music.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** The app's main colour (buttons, progress, what's playing). */
enum class AccentColor(val label: String, val color: Color) {
    GREEN("Green", Color(0xFF1ED760)),     // Spotify's, the default
    ORANGE("Orange", Color(0xFFFF8A3D)),   // Tune's original
    BLUE("Blue", Color(0xFF4C9AFF)),
    PURPLE("Purple", Color(0xFFA970FF)),
    PINK("Pink", Color(0xFFFF5CA8)),
    RED("Red", Color(0xFFFF5252)),
    YELLOW("Yellow", Color(0xFFFFC738)),
    TEAL("Teal", Color(0xFF2DD4BF)),
}

/** The colour of the app's background and cards. */
enum class BackgroundStyle(
    val label: String,
    val description: String,
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val surfaceHighest: Color,
) {
    DARK("Dark", "Spotify's dark grey", Color(0xFF121212), Color(0xFF181818), Color(0xFF202020), Color(0xFF282828)),
    BLACK("Black", "Pure black, saves battery on OLED screens", Color(0xFF000000), Color(0xFF0C0C0C), Color(0xFF171717), Color(0xFF232323)),
    DIM("Dim", "A softer blue-grey", Color(0xFF1A1C22), Color(0xFF20232A), Color(0xFF292C34), Color(0xFF33363F)),
}

/** What the app looks like right now. Compose reads these, so a change recolours every screen at once. */
object AppearanceState {
    var accent by mutableStateOf(AccentColor.GREEN)
    var background by mutableStateOf(BackgroundStyle.DARK)
}

private val Context.appearanceStore by preferencesDataStore("appearance")

/** Saves the chosen look on the phone. */
@Singleton
class AppearanceRepository @Inject constructor(@ApplicationContext private val context: Context) {
    /** Applies the saved look (call before the first frame, so the app doesn't flash in the default colours). */
    suspend fun load() {
        val p = context.appearanceStore.data.first()
        AppearanceState.accent = p[ACCENT]?.let { n -> AccentColor.entries.firstOrNull { it.name == n } } ?: AccentColor.GREEN
        AppearanceState.background = p[BACKGROUND]?.let { n -> BackgroundStyle.entries.firstOrNull { it.name == n } } ?: BackgroundStyle.DARK
    }

    suspend fun setAccent(a: AccentColor) {
        AppearanceState.accent = a
        context.appearanceStore.edit { it[ACCENT] = a.name }
    }

    suspend fun setBackground(b: BackgroundStyle) {
        AppearanceState.background = b
        context.appearanceStore.edit { it[BACKGROUND] = b.name }
    }

    private companion object {
        val ACCENT = stringPreferencesKey("accent")
        val BACKGROUND = stringPreferencesKey("background")
    }
}
