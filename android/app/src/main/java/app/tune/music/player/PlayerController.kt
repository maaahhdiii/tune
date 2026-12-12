package app.tune.music.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.tune.music.connect.Command
import app.tune.music.connect.RemoteControl
import app.tune.music.connect.RemoteTarget
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Song
import app.tune.music.data.local.HistoryDao
import app.tune.music.data.local.PlayEvent
import app.tune.music.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** [suggested]: "autoplay" or "smart" when Tune added the song, not you. */
data class QueueEntry(val index: Int, val song: Song, val suggested: String? = null)

data class PlayerState(
    val current: Song? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    /** Smart Shuffle: shuffle with suggested songs mixed in (this phone only). */
    val smart: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val upNext: List<QueueEntry> = emptyList(),
    val contextName: String? = null,
    val contextId: String? = null,
    /** Epoch ms when the sleep timer pauses playback; -1 = at end of current song; null = off. */
    val sleepAt: Long? = null,
    val isOffline: Boolean = false,
    /** Set while the phone controls another device (Tune Connect): its name, kind and volume. */
    val remoteDevice: String? = null,
    val remoteKind: String? = null,
    val remoteVolume: Double? = null,
)

/** App-side remote control for [PlaybackService], exposed as a StateFlow for the UI. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: MusicRepository,
    private val items: MediaItemFactory,
    private val history: HistoryDao,
    @ApplicationScope private val scope: CoroutineScope,
    private val remote: RemoteControl,
    private val prefs: PlaybackPrefs,
    private val effects: PlaybackEffects,
    private val hidden: app.tune.music.data.library.HiddenSongs,
    private val listens: app.tune.music.data.listening.ListenUploader,
) {
    private val _state = MutableStateFlow(PlayerState())
    /** What this phone plays, whatever the controls point at (Tune Connect reports this). */
    val localState: StateFlow<PlayerState> = _state.asStateFlow()

    // What another device plays while the phone controls it, moved forward between its updates.
    private val remoteView = MutableStateFlow<PlayerState?>(null)

    /** What the UI shows: this phone, or the device it controls. */
    val state: StateFlow<PlayerState> = combine(_state, remoteView) { local, r -> r ?: local }
        .stateIn(scope, SharingStarted.Eagerly, PlayerState())

    /** Short confirmations ("Added to queue") shown as snackbars, app-wide. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()
    private var contextName: String? = null
    private var contextId: String? = null
    private var scrobbledId: String? = null
    private var sleepJob: Job? = null
    private var sleepAt: Long? = null

    // Autoplay and Smart Shuffle: songs Tune added (id → "autoplay" / "smart"), and the song autoplay last continued from
    private val suggested = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var smart = false
    private var toppedUpFrom: String? = null
    private var toppingUp = false

    // Listening-time tracking for history (recently played, mixes)
    private var listenSongId: String? = null
    private var listenMs = 0L
    private var listenEventId: Long? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            flushListen()
            if (sleepAt == END_OF_SONG && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                controller?.pause(); cancelSleepTimer()
            }
            val id = mediaItem?.mediaId ?: return
            scrobbledId = null
            listenSongId = id; listenMs = 0; listenEventId = null
            if (!prefs.current.privateSession) scope.launch { runCatching { repo.scrobble(id, submission = false) } }   // "now playing"
            controller?.let { autoplayTopUp(it) }
        }
    }

    init {
        scope.launch { connect() }
        scope.launch {
            remote.target.collectLatest { t ->
                if (t == null) { remoteView.value = null; return@collectLatest }
                while (isActive) {
                    remoteView.value = remoteViewOf(t, System.currentTimeMillis())
                    if (!t.device.state.isPlaying) break
                    delay(TICK)
                }
            }
        }
        scope.launch {
            while (isActive) {
                controller?.takeIf { it.isPlaying }?.let { c ->
                    _state.update { it.copy(positionMs = c.currentPosition, durationMs = durationOf(c)) }
                    maybeScrobble(c)
                    trackListening(c)
                }
                delay(TICK)
            }
        }
    }

    private fun connect() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            listenSongId = c.currentMediaItem?.mediaId
            pending.forEach { it(c) }
            pending.clear()
            refresh()
        }, ContextCompat.getMainExecutor(context))
    }

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    private fun durationOf(c: Player): Long =
        c.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: ((c.currentMediaItem?.mediaMetadata?.extras?.getInt("duration") ?: 0) * 1000L)

    private fun refresh() {
        val c = controller ?: return
        val upNext = buildList {
            val timeline = c.currentTimeline
            if (!timeline.isEmpty) {
                var i = c.currentMediaItemIndex
                repeat(c.mediaItemCount) {
                    i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
                    if (i == C.INDEX_UNSET) return@buildList
                    val song = c.getMediaItemAt(i).toSong()
                    add(QueueEntry(i, song, suggested[song.id]))
                }
            }
        }
        _state.update {
            it.copy(
                current = c.currentMediaItem?.toSong(),
                isPlaying = c.isPlaying,
                isBuffering = c.playbackState == Player.STATE_BUFFERING,
                positionMs = c.currentPosition,
                durationMs = durationOf(c),
                shuffle = c.shuffleModeEnabled,
                smart = smart && c.shuffleModeEnabled,
                repeatMode = c.repeatMode,
                upNext = upNext,
                contextName = contextName,
                contextId = contextId,
                sleepAt = sleepAt,
            )
        }
        if (!c.isPlaying) flushListen(keepSong = true)
    }

    private fun maybeScrobble(c: Player) {
        if (prefs.current.privateSession) return
        val id = c.currentMediaItem?.mediaId ?: return
        val duration = durationOf(c)
        if (id == scrobbledId || duration <= 0) return
        if (c.currentPosition >= duration / 2 || c.currentPosition >= 240_000) {
            scrobbledId = id
            scope.launch { runCatching { repo.scrobble(id, submission = true) } }
        }
    }

    private fun trackListening(c: Player) {
        if (prefs.current.privateSession) return
        val item = c.currentMediaItem ?: return
        if (listenSongId != item.mediaId) { flushListen(); listenSongId = item.mediaId; listenMs = 0; listenEventId = null }
        listenMs += TICK
        if (listenEventId == null && listenMs >= MIN_LISTEN_MS) {
            val song = item.toSong()
            val startMs = listenMs
            listenEventId = -1   // insertion in flight
            scope.launch {
                val id = runCatching {
                    history.insert(PlayEvent(songId = song.id, title = song.title, artist = song.artist, artistId = song.artistId,
                        album = song.album, albumId = song.albumId, coverArt = song.coverArt, genre = song.genre,
                        listenedMs = startMs, playedAt = System.currentTimeMillis()))
                }.getOrNull()
                if (listenSongId == song.id) listenEventId = id
            }
        }
    }

    /** Writes accumulated listening time for the current history row. */
    private fun flushListen(keepSong: Boolean = false) {
        val id = listenEventId
        val ms = listenMs
        if (id != null && id > 0) scope.launch { runCatching { history.updateListened(id, ms) }; listens.schedule() }
        if (!keepSong) { listenSongId = null; listenMs = 0; listenEventId = null }
    }

    // ---------- commands ----------
    // Each one acts on the device the phone controls when there is one (Tune Connect), else on this phone.

    fun play(all: List<Song>, at: Int = 0, shuffle: Boolean = false,
             contextName: String? = null, contextId: String? = null) {
        if (all.isEmpty()) return
        // hidden songs are skipped (the one you tapped still plays)
        val (songs, startIndex) = app.tune.music.data.library.withoutHidden(all, if (shuffle && at == 0) -1 else at, hidden.ids.value)
        val start = if (shuffle && startIndex == 0) songs.indices.random() else startIndex
        if (remote.send(Command("load", songs = songs, index = start.coerceIn(songs.indices), play = true, shuffle = shuffle,
                contextName = contextName, contextId = contextId))) return
        playLocal(songs, startIndex, shuffle, contextName, contextId)
    }

    /** Plays on this phone, from [startPositionMs] into the first song (used when playback moves here). */
    fun playLocal(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false,
                  contextName: String? = null, contextId: String? = null, startPositionMs: Long = 0, autoPlay: Boolean = true) {
        if (songs.isEmpty()) return
        this.contextName = contextName
        this.contextId = contextId
        suggested.clear(); smart = false; toppedUpFrom = null
        scope.launch {
            val items = songs.map { toMediaItem(it) }
            withController { c ->
                c.shuffleModeEnabled = shuffle
                val start = if (shuffle && startIndex == 0) songs.indices.random() else startIndex
                c.setMediaItems(items, start.coerceIn(songs.indices), startPositionMs)
                c.prepare()
                if (autoPlay) c.play() else c.pause()
            }
        }
    }

    /** Starts a radio station seeded with [song]. */
    fun startRadio(song: Song) {
        scope.launch {
            messages.tryEmit("Starting radio…")
            val songs = runCatching { repo.radioFor(song) }.getOrElse { messages.tryEmit("Couldn't start radio"); return@launch }
            play(songs, contextName = "${song.title} radio", contextId = "RADIO:${song.id}")
        }
    }

    fun togglePlay() {
        if (!remote.send(Command("toggle"))) localToggle()
    }

    private fun localToggle() = withController { c ->
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.isPlaying) c.pause() else c.play()
    }

    fun pauseLocal() = withController { it.pause() }

    fun next() {
        if (!remote.send(Command("next"))) withController { it.seekToNext() }
    }

    /** Restarts the song if more than 3 s in, like most players. */
    fun previous() {
        if (!remote.send(Command("previous"))) withController { it.seekToPrevious() }
    }

    fun seekTo(ms: Long) {
        if (remote.send(Command("seek", positionMs = ms))) {
            remoteView.update { it?.copy(positionMs = ms) }
            return
        }
        withController {
            it.seekTo(ms)
            _state.update { s -> s.copy(positionMs = ms) }
        }
    }

    /** The controlled device's volume (0..1); computers only. */
    fun setRemoteVolume(v: Double) {
        remote.send(Command("volume", volume = v.coerceIn(0.0, 1.0)))
        remoteView.update { it?.copy(remoteVolume = v) }
    }

    /** Off → shuffle → Smart Shuffle → off on this phone; on another device, shuffle on or off. */
    fun toggleShuffle() {
        val r = remoteView.value
        if (r != null && remote.send(Command("shuffle", on = !r.shuffle))) return
        withController { c ->
            when {
                !c.shuffleModeEnabled -> { smart = false; c.shuffleModeEnabled = true }
                !smart -> { smart = true; refresh(); addSuggestions(c); messages.tryEmit("Smart Shuffle: suggestions added") }
                else -> { smart = false; dropSuggestions(c, "smart"); c.shuffleModeEnabled = false }
            }
        }
    }

    /** Smart Shuffle: about one suggestion for every 3 songs still to come (the shuffle order spreads them out). */
    private fun addSuggestions(c: MediaController) = scope.launch {
        val upcoming = _state.value.upNext.map { it.song }
        val seeds = upcoming.filter { suggested[it.id] == null }.distinctBy { it.artistId ?: it.id }.take(5)
        if (seeds.isEmpty()) return@launch
        val inQueue = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toMutableSet()
        val want = (upcoming.size / 3).coerceIn(3, 15)
        val perSeed = (want + seeds.size - 1) / seeds.size
        val picks = mutableListOf<Song>()
        for (seed in seeds) {
            if (picks.size >= want) break
            picks += repo.similarSongs(seed.id, 12).shuffled().filter { it.id !in hidden.ids.value && inQueue.add(it.id) }.take(perSeed)
        }
        if (!smart || picks.isEmpty()) return@launch
        picks.forEach { suggested[it.id] = "smart" }
        val items = picks.map { toMediaItem(it) }
        withController { it.addMediaItems(items) }
    }

    private fun dropSuggestions(c: MediaController, kind: String) {
        val current = c.currentMediaItemIndex
        (0 until c.mediaItemCount).filter { it != current && suggested[c.getMediaItemAt(it).mediaId] == kind }
            .sortedDescending().forEach { c.removeMediaItem(it) }
        suggested.entries.removeIf { it.value == kind }
    }

    /** Autoplay: when the queue is about to run out (and repeat is off), add songs like the last one. */
    private fun autoplayTopUp(c: MediaController) {
        if (!prefs.current.autoplay || toppingUp || c.repeatMode != Player.REPEAT_MODE_OFF || c.mediaItemCount == 0) return
        if (c.currentMediaItemIndex < c.mediaItemCount - 2 && !c.shuffleModeEnabled) return
        if (c.shuffleModeEnabled && _state.value.upNext.size > 1) return
        val last = c.getMediaItemAt(c.mediaItemCount - 1).toSong()
        if (toppedUpFrom == last.id) return
        toppedUpFrom = last.id
        toppingUp = true
        scope.launch {
            try {
                val inQueue = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toSet()
                val more = runCatching { repo.radioFor(last) }.getOrDefault(emptyList()).filter { it.id !in inQueue && it.id !in hidden.ids.value }.take(25)
                if (more.isEmpty() || !prefs.current.autoplay) return@launch
                more.forEach { suggested[it.id] = "autoplay" }
                val items = more.map { toMediaItem(it) }
                withController { it.addMediaItems(items) }
            } finally { toppingUp = false }
        }
    }

    fun cycleRepeat() {
        val r = remoteView.value
        if (r != null) {
            val mode = when (r.repeatMode) { Player.REPEAT_MODE_OFF -> "all"; Player.REPEAT_MODE_ALL -> "one"; else -> "off" }
            if (remote.send(Command("repeat", mode = mode))) return
        }
        withController {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            if (it.repeatMode == Player.REPEAT_MODE_OFF) autoplayTopUp(it)
        }
    }

    fun playNext(song: Song) = scope.launch {
        if (remote.send(Command("playNext", songs = listOf(song)))) return@launch
        val item = toMediaItem(song)
        withController { c ->
            if (c.mediaItemCount == 0) { play(listOf(song)); return@withController }
            c.addMediaItem(c.currentMediaItemIndex + 1, item)
        }
    }

    fun addToQueue(songs: List<Song>) = scope.launch {
        if (remote.send(Command("addToQueue", songs = songs))) return@launch
        val items = songs.map { toMediaItem(it) }
        withController { c ->
            if (c.mediaItemCount == 0) { play(songs); return@withController }
            // before the songs Autoplay added, like Spotify
            val firstAuto = (c.currentMediaItemIndex + 1 until c.mediaItemCount).firstOrNull { suggested[c.getMediaItemAt(it).mediaId] == "autoplay" }
            if (firstAuto != null && !c.shuffleModeEnabled) c.addMediaItems(firstAuto, items) else c.addMediaItems(items)
        }
    }

    /** [index] is a [QueueEntry.index] of the shown state (for another device: its place in that queue). */
    fun skipTo(index: Int) {
        if (remote.send(Command("skipTo", index = index))) return
        withController { c ->
            c.seekToDefaultPosition(index)
            c.play()
        }
    }

    fun removeFromQueue(index: Int) {
        if (remote.send(Command("remove", index = index))) return
        withController { it.removeMediaItem(index) }
    }

    /** Moves a queue item (timeline indexes). Only meaningful with shuffle off, and only on this phone. */
    fun moveQueueItem(from: Int, to: Int) {
        if (remote.target.value != null) return
        withController { if (from != to) it.moveMediaItem(from, to) }
    }

    fun clearUpNext() {
        if (remote.send(Command("clearQueue"))) return
        toppedUpFrom = controller?.currentMediaItem?.mediaId
        withController { c ->
            _state.value.upNext.map { it.index }.sortedDescending().forEach { c.removeMediaItem(it) }
        }
    }

    // ---------- Tune Connect: another device controls this phone ----------

    /** Runs a command another device sent, on this phone. */
    fun execute(cmd: Command) {
        when (cmd.action) {
            "play" -> withController { c -> if (c.playbackState == Player.STATE_IDLE) c.prepare(); c.play() }
            "pause" -> pauseLocal()
            "toggle" -> localToggle()
            "next" -> withController { it.seekToNext() }
            "previous" -> withController { it.seekToPrevious() }
            "seek" -> cmd.positionMs?.let { ms -> withController { it.seekTo(ms); _state.update { s -> s.copy(positionMs = ms) } } }
            "shuffle" -> withController { c ->
                val on = cmd.on ?: !c.shuffleModeEnabled
                if (!on && smart) { smart = false; dropSuggestions(c, "smart") }
                c.shuffleModeEnabled = on
            }
            "repeat" -> withController {
                it.repeatMode = when (cmd.mode) { "all" -> Player.REPEAT_MODE_ALL; "one" -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
            }
            "skipTo" -> cmd.index?.let { i -> _state.value.upNext.getOrNull(i)?.index }?.let { idx ->
                withController { c -> c.seekToDefaultPosition(idx); c.play() }
            }
            "remove" -> cmd.index?.let { i -> _state.value.upNext.getOrNull(i)?.index }?.let { idx -> withController { it.removeMediaItem(idx) } }
            "clearQueue" -> withController { c -> _state.value.upNext.map { it.index }.sortedDescending().forEach { c.removeMediaItem(it) } }
            "load" -> cmd.songs?.takeIf { it.isNotEmpty() }?.let { songs ->
                playLocal(songs, cmd.index ?: 0, cmd.shuffle ?: false, cmd.contextName, cmd.contextId,
                    startPositionMs = cmd.positionMs ?: 0, autoPlay = cmd.play ?: true)
            }
            "playNext" -> cmd.songs?.let { songs -> scope.launch {
                val items = songs.map { toMediaItem(it) }
                withController { c -> if (c.mediaItemCount == 0) playLocal(songs) else c.addMediaItems(c.currentMediaItemIndex + 1, items) }
            } }
            "addToQueue" -> cmd.songs?.let { songs -> scope.launch {
                val items = songs.map { toMediaItem(it) }
                withController { c -> if (c.mediaItemCount == 0) playLocal(songs) else c.addMediaItems(items) }
            } }
        }
    }

    // ---------- sleep timer ----------

    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        effects.stopAtEndOfSong = minutes == 0
        if (minutes == 0) { sleepAt = END_OF_SONG; refresh(); return }
        val at = System.currentTimeMillis() + minutes * 60_000L
        sleepAt = at
        sleepJob = scope.launch {
            delay(at - System.currentTimeMillis())
            controller?.pause()
            cancelSleepTimer()
            messages.tryEmit("Sleep timer ended")
        }
        refresh()
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel(); sleepJob = null; sleepAt = null
        effects.stopAtEndOfSong = false
        _state.update { it.copy(sleepAt = null) }
    }

    private suspend fun toMediaItem(song: Song): MediaItem = items.song(song)

    private fun remoteViewOf(t: RemoteTarget, now: Long): PlayerState {
        val st = t.device.state
        val pos = if (st.isPlaying) st.positionMs + (now - t.receivedAt) else st.positionMs
        return PlayerState(
            current = st.song,
            isPlaying = st.isPlaying,
            positionMs = if (st.durationMs > 0) pos.coerceAtMost(st.durationMs) else pos,
            durationMs = st.durationMs.takeIf { it > 0 } ?: ((st.song?.duration ?: 0) * 1000L),
            shuffle = st.shuffle,
            repeatMode = when (st.repeat) { "all" -> Player.REPEAT_MODE_ALL; "one" -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF },
            upNext = st.queue.mapIndexed { i, s -> QueueEntry(i, s) },
            contextName = st.contextName,
            contextId = st.contextId,
            remoteDevice = t.device.name,
            remoteKind = t.device.kind,
            remoteVolume = st.volume,
        )
    }

    companion object {
        const val END_OF_SONG = -1L
        private const val TICK = 500L
        private const val MIN_LISTEN_MS = 30_000L
    }
}
