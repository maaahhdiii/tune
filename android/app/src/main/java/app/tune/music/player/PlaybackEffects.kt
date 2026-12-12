package app.tune.music.player

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.tune.music.data.tune.TuneServerRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * What the service's player does beyond playing: volume normalisation and crossfade.
 *
 * Normalisation: the server measures every song (sync/library/loudness); a song louder than the target is
 * turned down with the player's volume, a quieter one is raised with a LoudnessEnhancer on the audio session.
 *
 * Crossfade: a few seconds before a song ends, a second "tail" player (same audio session, so the equalizer
 * applies; no audio focus of its own) picks up the end of that song while the main player moves on to the next
 * one; one fades out as the other fades in. The main player stays the one the notification and Connect see.
 * Everything here runs on the main thread, where the players live.
 */
/** The player volume for a gain in dB: cuts lower it, boosts keep it at 1 (the LoudnessEnhancer raises those). */
internal fun normalizedVolume(db: Double): Float = if (db < 0) 10.0.pow(db / 20).toFloat().coerceIn(0f, 1f) else 1f

@UnstableApi
@Singleton
class PlaybackEffects @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: PlaybackPrefs,
    private val tune: TuneServerRepository,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: ExoPlayer? = null
    private var session = C.AUDIO_SESSION_ID_UNSET
    private var enhancer: LoudnessEnhancer? = null

    /** Set by PlayerController while the sleep timer stops at the end of the song: no crossfade then. */
    @Volatile var stopAtEndOfSong = false

    private val gains = ConcurrentHashMap<String, Double>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    private var fadeIn = 1f

    private class Tail(val player: ExoPlayer, val mediaId: String, var fadeOut: Float = 1f, var started: Boolean = false)
    private var tail: Tail? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (tail?.started != true) fadeIn = 1f
            applyVolume()
            fetchGains()
        }
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = fetchGains()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (!playWhenReady) endCrossfade() }
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // a seek by hand: a tail that was getting ready no longer matches
            if (reason == Player.DISCONTINUITY_REASON_SEEK && tail?.started == false) dropTail()
        }
    }

    fun attach(p: ExoPlayer, audioSession: Int) {
        player = p; session = audioSession
        enhancer = runCatching { LoudnessEnhancer(audioSession) }.getOrNull()
        p.addListener(listener)
        scope.launch { prefs.state.drop(1).collect { applyVolume(); fetchGains() } }
        main.post(watch)
    }

    fun release() {
        main.removeCallbacks(watch)
        scope.coroutineContext.cancelChildren()
        dropTail()
        player?.removeListener(listener)
        player = null
        enhancer?.release(); enhancer = null
    }

    // ---------------------------------------------------------------- normalisation

    private fun gainOf(id: String?): Double = if (id == null || !prefs.current.normalize) 0.0 else gains[id] ?: 0.0
    private fun level(db: Double) = normalizedVolume(db)

    private fun applyVolume() {
        val p = player ?: return
        val g = gainOf(p.currentMediaItem?.mediaId)
        p.volume = (level(g) * fadeIn).coerceIn(0f, 1f)
        enhancer?.let { e -> runCatching {
            if (g > 0.05) { e.setTargetGain((g * 100).toInt()); e.enabled = true } else e.enabled = false
        } }
        tail?.let { t -> t.player.volume = (level(gainOf(t.mediaId)) * t.fadeOut).coerceIn(0f, 1f) }
    }

    /** Asks the server about the current song and the next ones (songs not measured yet are measured first). */
    private fun fetchGains() {
        val p = player ?: return
        if (!prefs.current.normalize || p.mediaItemCount == 0) return
        val from = p.currentMediaItemIndex.coerceAtLeast(0)
        val ids = (from until minOf(p.mediaItemCount, from + 25)).map { p.getMediaItemAt(it).mediaId }
            .filter { it.isNotEmpty() && !gains.containsKey(it) && asked.add(it) }
        if (ids.isEmpty()) return
        scope.launch {
            val r = runCatching { tune.api.loudness(ids.joinToString(",")) }.getOrNull()
            if (r == null) { asked.removeAll(ids.toSet()); return@launch }
            gains.putAll(r.gains)
            asked.removeAll(ids.filter { it !in r.gains }.toSet())    // not measured yet: ask again later
            val pl = player ?: return@launch
            if (pl.currentPosition < 10_000) applyVolume()            // not mid-song: a sudden jump would be worse
        }
    }

    // ---------------------------------------------------------------- crossfade

    private val watch = object : Runnable {
        override fun run() {
            runCatching { step() }
            main.postDelayed(this, if (tail != null) 50 else 250)
        }
    }

    private fun step() {
        val p = player ?: return
        val t = tail
        if (t != null && t.started) { fadeStep(t); return }
        val cfMs = prefs.current.crossfadeSec * 1000L
        val dur = p.duration
        if (cfMs <= 0 || !p.isPlaying || dur == C.TIME_UNSET || dur < cfMs * 3 || stopAtEndOfSong ||
            p.repeatMode == Player.REPEAT_MODE_ONE || !p.hasNextMediaItem()) { if (t != null) dropTail(); return }
        val left = dur - p.currentPosition
        val item = p.currentMediaItem ?: return
        if (t != null && t.mediaId != item.mediaId) dropTail()
        if (tail == null && left <= cfMs + PREPARE_MS && left > cfMs) prepareTail(item, dur - cfMs)
        val ready = tail
        if (ready != null && left <= cfMs) startCrossfade(ready, cfMs)
    }

    private fun prepareTail(item: MediaItem, at: Long) {
        val tp = ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ false)
            .build()
        if (session != C.AUDIO_SESSION_ID_UNSET) tp.setAudioSessionId(session)
        tp.volume = 0f
        tp.setMediaItem(item, at)
        tp.playWhenReady = false
        tp.prepare()
        tail = Tail(tp, item.mediaId)
    }

    private var fadeStart = 0L
    private var fadeLen = 1L

    private fun startCrossfade(t: Tail, cfMs: Long) {
        val p = player ?: return
        t.player.seekTo(p.currentPosition)
        t.started = true
        t.fadeOut = 1f
        t.player.play()
        fadeIn = 0f
        fadeStart = System.currentTimeMillis(); fadeLen = cfMs
        p.seekToNextMediaItem()
        applyVolume()
    }

    private fun fadeStep(t: Tail) {
        val f = ((System.currentTimeMillis() - fadeStart).toFloat() / fadeLen).coerceIn(0f, 1f)
        fadeIn = sin(f * PI / 2).toFloat()            // equal power: the sum sounds as loud throughout
        t.fadeOut = cos(f * PI / 2).toFloat()
        applyVolume()
        if (f >= 1f || t.player.playbackState == Player.STATE_ENDED) endCrossfade()
    }

    /** Stops the old song now and puts the new one at full level (pause, a skip, or the fade is done). */
    fun endCrossfade() {
        if (tail == null) return
        dropTail()
        fadeIn = 1f
        applyVolume()
    }

    private fun dropTail() {
        tail?.player?.let { runCatching { it.stop(); it.release() } }
        tail = null
    }

    companion object { private const val PREPARE_MS = 6_000L }
}
