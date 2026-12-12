package app.tune.music.player

import android.content.Context
import android.media.audiofx.Equalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class EqState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    val presets: List<String> = emptyList(),
    val preset: Int = -1,                 // -1 = custom
    val bandHz: List<Int> = emptyList(),
    val levels: List<Int> = emptyList(),  // millibels
    val minLevel: Int = -1500,
    val maxLevel: Int = 1500,
)

/** System equalizer attached to the player's audio session; settings survive restarts. */
@Singleton
class EqualizerManager @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("equalizer", Context.MODE_PRIVATE)
    private var eq: Equalizer? = null
    private val _state = MutableStateFlow(EqState())
    val state: StateFlow<EqState> = _state.asStateFlow()

    fun attach(audioSessionId: Int) {
        release()
        eq = runCatching { Equalizer(0, audioSessionId) }.getOrNull() ?: return
        val e = eq!!
        runCatching {
            val savedPreset = prefs.getInt("preset", -1)
            if (savedPreset >= 0 && savedPreset < e.numberOfPresets) e.usePreset(savedPreset.toShort())
            else for (b in 0 until e.numberOfBands) {
                val lvl = prefs.getInt("band$b", Int.MIN_VALUE)
                if (lvl != Int.MIN_VALUE) e.setBandLevel(b.toShort(), lvl.toShort())
            }
            e.enabled = prefs.getBoolean("enabled", false)
        }
        publish(prefs.getInt("preset", -1))
    }

    fun release() {
        eq?.release()
        eq = null
    }

    fun setEnabled(on: Boolean) {
        eq?.enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
        publish(_state.value.preset)
    }

    fun usePreset(index: Int) {
        val e = eq ?: return
        runCatching { e.usePreset(index.toShort()) }
        prefs.edit().putInt("preset", index).apply()
        publish(index)
    }

    fun setBand(band: Int, level: Int) {
        val e = eq ?: return
        runCatching { e.setBandLevel(band.toShort(), level.toShort()) }
        prefs.edit().putInt("band$band", level).putInt("preset", -1).apply()
        publish(-1)
    }

    private fun publish(preset: Int) {
        val e = eq ?: run { _state.value = EqState(); return }
        _state.value = runCatching {
            val range = e.bandLevelRange
            EqState(
                available = true,
                enabled = e.enabled,
                presets = (0 until e.numberOfPresets).map { e.getPresetName(it.toShort()) },
                preset = preset,
                bandHz = (0 until e.numberOfBands).map { e.getCenterFreq(it.toShort()) / 1000 },
                levels = (0 until e.numberOfBands).map { e.getBandLevel(it.toShort()).toInt() },
                minLevel = range[0].toInt(),
                maxLevel = range[1].toInt(),
            )
        }.getOrDefault(EqState())
    }
}
