package app.tune.music.data.playlists

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.tune.music.data.MusicRepository
import app.tune.music.data.api.Playlist
import app.tune.music.data.session.SessionManager
import app.tune.music.data.tune.TuneServerApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

// Spotify's playlist extras that Navidrome doesn't keep, stored by sync-api and shared with the PC app:
// cover pictures, collaborative playlists, and how Your Library is arranged (pins and folders).

@Serializable data class ExtrasDto(val covers: Map<String, String> = emptyMap(), val collaborative: Map<String, String> = emptyMap())
@Serializable data class CollabBody(val on: Boolean)
@Serializable data class SongRemoval(val index: Int, val id: String)
@Serializable data class SongsBody(val add: List<String> = emptyList(), val remove: List<SongRemoval> = emptyList())
@Serializable data class LibraryFolder(val id: String, val name: String, val items: List<String> = emptyList())
@Serializable data class LibraryLayout(val pins: List<String> = emptyList(), val folders: List<LibraryFolder> = emptyList())

/** Your Library keys, the same as the PC app's. */
object LibraryKeys {
    fun serverPlaylist(id: String) = "srv:playlist:$id"
    fun serverAlbum(id: String) = "srv:album:$id"
    fun serverArtist(id: String) = "srv:artist:$id"
    fun spotify(kind: String, id: String) = "sp:$kind:$id"
    fun folder(id: String) = "folder:$id"
}

class LayoutException(message: String) : Exception(message)

@Singleton
class PlaylistExtras @Inject constructor(
    private val api: TuneServerApi,
    private val repo: MusicRepository,
    private val sessions: SessionManager,
    @ApplicationContext private val context: Context,
) {
    private val _extras = MutableStateFlow(ExtrasDto())
    val extras: StateFlow<ExtrasDto> = _extras.asStateFlow()
    private val _layout = MutableStateFlow(LibraryLayout())
    val layout: StateFlow<LibraryLayout> = _layout.asStateFlow()
    private val saving = Mutex()

    val me: String get() = sessions.active?.username.orEmpty()

    suspend fun refresh() {
        runCatching { api.playlistExtras() }.onSuccess { _extras.value = it }
        runCatching { api.layout() }.onSuccess { _layout.value = it }
    }

    // ------------------------------------------------------------ covers and collaborative playlists

    /** The playlist's picture for CoverImage: the one you chose (a full address), else Navidrome's. */
    fun cover(p: Playlist): String? = cover(p.id) ?: p.coverArt
    fun cover(playlistId: String): String? = _extras.value.covers[playlistId]?.let { path ->
        sessions.active?.serverUrl?.toHttpUrlOrNull()?.newBuilder()?.addPathSegments("sync/$path")?.build()?.toString()
    }
    fun hasOwnCover(playlistId: String) = playlistId in _extras.value.covers

    fun isOwner(p: Playlist) = p.owner == null || p.owner == me
    fun isCollaborative(playlistId: String) = playlistId in _extras.value.collaborative
    /** You can add and remove songs: your own, or a collaborative one. */
    fun canEdit(p: Playlist) = isOwner(p) || isCollaborative(p.id)

    suspend fun addSongs(p: Playlist, songIds: List<String>) {
        if (isOwner(p)) repo.addToPlaylist(p.id, songIds) else api.changeSongs(p.id, SongsBody(add = songIds))
    }

    /** Removes songs by position; [ids] are the songs expected there (a collaborative list may have changed). */
    suspend fun removeSongs(p: Playlist, rows: List<Pair<Int, String>>) {
        if (rows.isEmpty()) return
        if (isOwner(p)) repo.removeFromPlaylist(p.id, rows.map { it.first })
        else api.changeSongs(p.id, SongsBody(remove = rows.map { SongRemoval(it.first, it.second) }))
    }

    suspend fun setCollaborative(playlistId: String, on: Boolean) {
        api.setCollaborative(playlistId, CollabBody(on))
        refresh()
    }

    suspend fun setCover(playlistId: String, jpeg: ByteArray) {
        api.setCover(playlistId, jpeg.toRequestBody("image/jpeg".toMediaType()))
        refresh()
    }

    suspend fun removeCover(playlistId: String) {
        api.removeCover(playlistId)
        refresh()
    }

    /** Spotify's Duplicate: a copy you own with the same songs, description and picture. Returns its id. */
    suspend fun duplicate(playlistId: String): String? {
        val p = repo.playlist(playlistId)
        val name = "${p.name} (copy)"
        val made = repo.createPlaylist(name, p.entry.map { it.id })
        val id = made?.id ?: repo.playlists().firstOrNull { it.name == name && isOwner(it) }?.id ?: return null
        p.comment?.takeIf { it.isNotBlank() }?.let { runCatching { repo.editPlaylist(id, name, it) } }
        if (hasOwnCover(playlistId)) runCatching {
            api.setCover(id, ByteArray(0).toRequestBody("image/jpeg".toMediaType()), copyFrom = playlistId)
            refresh()
        }
        return id
    }

    /** A picked image as a square JPEG of at most 640 px (center crop), like Spotify's. */
    suspend fun squareJpeg(uri: Uri, size: Int = 640): ByteArray = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IllegalArgumentException("Couldn't read that picture")
        val side = min(bmp.width, bmp.height)
        val square = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
        val out = if (side > size) Bitmap.createScaledBitmap(square, size, size, true) else square
        ByteArrayOutputStream().use { s -> out.compress(Bitmap.CompressFormat.JPEG, 86, s); s.toByteArray() }
    }

    // ------------------------------------------------------------ Your Library: pins and folders

    fun isPinned(key: String) = key in _layout.value.pins
    fun folderOf(key: String) = _layout.value.folders.firstOrNull { key in it.items }

    private suspend fun save(next: LibraryLayout) = saving.withLock {
        val before = _layout.value
        _layout.value = next
        try { _layout.value = api.putLayout(next) } catch (e: Exception) { _layout.value = before; throw e }
    }

    /** Pins or unpins [key]; returns what happened, for a message. */
    suspend fun togglePin(key: String): String {
        val l = _layout.value
        if (key in l.pins) { save(l.copy(pins = l.pins - key)); return "Unpinned" }
        if (l.pins.size >= MAX_PINS) return "You can pin up to $MAX_PINS things"
        save(l.copy(pins = l.pins + key))
        return "Pinned"
    }

    suspend fun createFolder(name: String, withKey: String? = null): String {
        val id = java.util.UUID.randomUUID().toString().take(8)
        val l = _layout.value
        val folders = l.folders.map { f -> f.copy(items = f.items.filter { it != withKey }) }
        save(l.copy(folders = folders + LibraryFolder(id, name.trim().ifBlank { "New Folder" }, listOfNotNull(withKey))))
        return id
    }

    suspend fun renameFolder(id: String, name: String) {
        val l = _layout.value
        save(l.copy(folders = l.folders.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it }))
    }

    /** Deletes the folder; what was in it goes back to the top of Your Library. */
    suspend fun deleteFolder(id: String) {
        val l = _layout.value
        save(LibraryLayout(pins = l.pins - LibraryKeys.folder(id), folders = l.folders.filter { it.id != id }))
    }

    /** Moves [key] into folder [id], or out of every folder when [id] is null. */
    suspend fun moveToFolder(key: String, id: String?) {
        val l = _layout.value
        save(l.copy(folders = l.folders.map { f ->
            val rest = f.items.filter { it != key }
            f.copy(items = if (f.id == id) rest + key else rest)
        }))
    }

    companion object { const val MAX_PINS = 4 }
}
