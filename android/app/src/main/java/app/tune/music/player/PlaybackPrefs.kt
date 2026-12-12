package app.tune.music.player

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class PlaybackSettings(
    /** Keep playing similar songs when the queue runs out. */
    val autoplay: Boolean = true,
    /** Seconds the end of a song overlaps the next one; 0 = off. */
    val crossfadeSec: Int = 0,
    /** Play every song at about the same loudness (the server measures them). */
    val normalize: Boolean = true,
    /** Nothing played is recorded: no history, no scrobbles, no "now playing". */
    val privateSession: Boolean = false,
)

/** Playback settings on this phone. */
@Singleton
class PlaybackPrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(PlaybackSettings(
        autoplay = prefs.getBoolean("autoplay", true),
        crossfadeSec = prefs.getInt("crossfade", 0).coerceIn(0, CROSSFADE_MAX),
        normalize = prefs.getBoolean("normalize", true),
        privateSession = prefs.getBoolean("private", false),
    ))
    val state: StateFlow<PlaybackSettings> = _state.asStateFlow()
    val current get() = _state.value

    fun setAutoplay(on: Boolean) { prefs.edit().putBoolean("autoplay", on).apply(); _state.value = current.copy(autoplay = on) }
    fun setCrossfade(sec: Int) {
        val v = sec.coerceIn(0, CROSSFADE_MAX)
        prefs.edit().putInt("crossfade", v).apply(); _state.value = current.copy(crossfadeSec = v)
    }
    fun setNormalize(on: Boolean) { prefs.edit().putBoolean("normalize", on).apply(); _state.value = current.copy(normalize = on) }
    fun setPrivateSession(on: Boolean) { prefs.edit().putBoolean("private", on).apply(); _state.value = current.copy(privateSession = on) }

    companion object { const val CROSSFADE_MAX = 12 }
}
