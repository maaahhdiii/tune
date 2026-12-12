package app.tune.music.data.library

import app.tune.music.data.api.Song
import app.tune.music.data.tune.HideBody
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Songs you hid ("Hide song"), kept on the server per user (sync/library/hidden) so the PC hides them too.
 * Lists dim them, and playing a list, a radio, Autoplay or Smart Shuffle skips them; tapping one still plays it.
 */
@Singleton
class HiddenSongs @Inject constructor(
    private val server: TuneServerRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _ids = MutableStateFlow<Set<String>>(emptySet())
    val ids: StateFlow<Set<String>> = _ids.asStateFlow()

    fun refresh() = scope.launch {
        runCatching { server.api.hiddenSongs() }.onSuccess { r -> _ids.value = r.songs.map { it.id }.toSet() }
    }

    /** Hides or unhides [song]; false (and nothing changed) when the server refused. */
    suspend fun set(song: Song, hide: Boolean): Boolean {
        val before = _ids.value
        _ids.update { if (hide) it + song.id else it - song.id }
        return runCatching {
            if (hide) server.api.hide(song.id, HideBody(song.title, song.artist)) else server.api.unhide(song.id)
        }.isSuccess.also { ok -> if (!ok) _ids.value = before }
    }
}

/** [songs] without the hidden ones, except the one at [index] (you chose it), and where that one ends up. */
fun withoutHidden(songs: List<Song>, index: Int, hidden: Set<String>): Pair<List<Song>, Int> {
    if (hidden.isEmpty()) return songs to index.coerceAtLeast(0)
    val keep = songs.mapIndexed { i, s -> i == index || s.id !in hidden }
    val out = songs.filterIndexed { i, _ -> keep[i] }
    if (out.isEmpty()) return songs to index.coerceAtLeast(0)
    return out to if (index < 0) 0 else keep.take(index).count { it }
}
