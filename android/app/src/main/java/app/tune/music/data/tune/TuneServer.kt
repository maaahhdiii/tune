package app.tune.music.data.tune

import app.tune.music.data.api.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.SerialName
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import javax.inject.Inject
import javax.inject.Singleton

// ---------------------------------------------------------------- models (sync-api /library)

/** A song in the user's local library, as sync-api reports it for a matched Spotify track. */
@Serializable
data class LocalSong(
    val id: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val duration: Int? = null,
    val track: Int? = null,
    val year: Int? = null,
) {
    fun toSong() = Song(id = id, title = title.orEmpty(), artist = artist, artistId = artistId, album = album,
        albumId = albumId, coverArt = coverArt, duration = duration, track = track, year = year)
}

/** A track from the user's Spotify library and whether it exists locally. */
@Serializable
data class SpotifyTrack(
    val spotifyId: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val spotifyAlbumId: String? = null,
    val durationMs: Int? = null,
    val isrc: String? = null,
    val image: String? = null,
    val liked: Boolean = false,
    /** matched | ambiguous | missing | unmatched (not checked yet) */
    val status: String = "unmatched",
    /** True only when matched to a song that exists in Navidrome. */
    val playable: Boolean = false,
    val confidence: Double? = null,
    val method: String? = null,
    val duplicates: Int = 0,
    val local: LocalSong? = null,
    /**
     * Availability, the same everywhere: in_library (the only playable one) | needs_review | available |
     * queued | searching | downloading | awaiting_import | importing | imported | unavailable | failed | not_checked
     */
    val state: String? = null,
    val detail: String? = null,
    val albumKey: String? = null,
    /** The song's download job, if any (retry / cancel it from the Downloads screen). */
    val songJobId: Int? = null,
    val progress: Double? = null,
    val artistIds: List<String> = emptyList(),
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val candidates: List<MatchCandidate> = emptyList(),
) {
    val artistLine get() = artists.joinToString(", ")
}

@Serializable
data class SpotifyAlbum(
    val spotifyId: String,
    val name: String,
    val artists: List<String> = emptyList(),
    val image: String? = null,
    val saved: Boolean = false,
    val year: String? = null,
    val totalTracks: Int? = null,
    val local: LocalAlbumRef? = null,
    val releaseDate: String? = null,
    val albumType: String? = null,
    /** Tracks of this album Tune knows (all of them for saved albums) and how many can play. */
    val knownTracks: Int = 0,
    val playableTracks: Int = 0,
    val tracks: List<SpotifyTrack> = emptyList(),
)

@Serializable
data class LocalAlbumRef(val id: String? = null, val name: String? = null, val coverArt: String? = null, val tracks: Int = 0)

@Serializable
data class SpotifyArtist(
    val spotifyId: String,
    val name: String,
    val image: String? = null,
    val followed: Boolean = false,
    val genres: List<String> = emptyList(),
    val local: LocalArtistRef? = null,
    val tracks: List<SpotifyTrack> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
)

/** Volume normalisation: dB to apply per song id (only measured songs), from sync/library/loudness. */
@Serializable data class LoudnessDto(val gains: Map<String, Double> = emptyMap(), val target: Double = -14.0)
@Serializable data class FollowBody(val on: Boolean)
@Serializable data class HideBody(val title: String? = null, val artist: String? = null)
@Serializable data class HiddenSong(val id: String, val title: String? = null, val artist: String? = null)
@Serializable data class HiddenList(val songs: List<HiddenSong> = emptyList())
@Serializable data class LoudnessSummary(val total: Int = 0, val measured: Int = 0)

@Serializable data class LikedIds(val ids: List<String> = emptyList())
@Serializable data class LikedCounts(val total: Int = 0, val playable: Int = 0)
@Serializable data class LikedPage(val total: Int = 0, val playable: Int = 0, val items: List<SpotifyTrack> = emptyList())

@Serializable
data class Acquisition(val id: Int, val artist: String, val album: String, val status: String, val progress: Double? = null,
                       val message: String? = null, val spotifyAlbumId: String? = null, val image: String? = null)

/** Everything on the home screen, in one request. */
@Serializable
data class HomeFeed(
    val recentlyPlayed: List<SpotifyTrack> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList(),
    val liked: LikedCounts = LikedCounts(),
    val acquisitions: List<Acquisition> = emptyList(),
)

@Serializable
data class ServerSettings(val syncIntervalHours: Double = 6.0, val nextSync: String? = null, val source: String? = null,
                          /** Downloads (Soulseek, then YouTube): automatic mode, pace, order. */
                          val songsAuto: Boolean = false, val songsPerHour: Int = 40,
                          val songSources: List<String> = emptyList(), val songSourcesEnabled: List<String> = emptyList(),
                          val soulseekPrefer: String = "mp3")

@Serializable
data class SettingsBody(val syncIntervalHours: Double? = null,
                        val songsAuto: Boolean? = null, val songsPerHour: Int? = null,
                        val songSources: List<String>? = null, val soulseekPrefer: String? = null)

// ---------------------------------------------------------------- downloads (sync-api /songs)

@Serializable data class SoulseekStatus(val configured: Boolean = false, val connected: Boolean = false,
                                        val loggedIn: Boolean = false, val username: String? = null)

@Serializable
data class SongsSummary(val counts: Map<String, Int> = emptyMap(), val auto: Boolean = false, val perHour: Int = 0,
                        val startedLastHour: Int = 0, val order: List<String> = emptyList(),
                        val enabled: List<String> = emptyList(), val soulseekPrefer: String = "mp3",
                        val soulseek: SoulseekStatus = SoulseekStatus(), val freeGb: Double? = null,
                        /** YouTube asked to confirm the server isn't a bot: YouTube downloads wait an hour. */
                        val youtubePaused: Boolean = false)

@Serializable
data class SongJobTry(val source: String = "", val result: String = "", val message: String? = null)

@Serializable
data class SongJob(
    val id: Int,
    val spotifyId: String? = null,
    val title: String = "",
    val artists: List<String> = emptyList(),
    val album: String? = null,
    /** queued | searching | downloading | done | not_found | failed | cancelled */
    val status: String = "queued",
    /** soulseek | youtube: the source being tried now (or the last one) */
    val source: String = "",
    val sources: List<String> = emptyList(),
    val message: String? = null,
    val progress: Double? = null,
    val tried: List<SongJobTry> = emptyList(),
    val format: String? = null,
    val origin: String? = null,
    val updatedAt: String? = null,
) {
    val artistLine: String get() = artists.joinToString(", ")
}

@Serializable data class SongRequestBody(val kind: String, val id: String? = null, val sources: List<String>? = null)
@Serializable data class SongRequestResult(val queued: Int = 0, val alreadyQueued: Int = 0, val note: String? = null)
@Serializable data class SongLinkBody(val url: String, val spotifyId: String? = null)
@Serializable data class SongRetryBody(val sources: List<String>? = null)
@Serializable data class SongCancelResult(val cancelled: Boolean = false, val fileDeleted: Boolean = false)

@Serializable
data class LocalArtistRef(val id: String? = null, val name: String? = null, val tracks: Int = 0)

@Serializable
data class SpotifyPlaylist(
    val spotifyId: String,
    val name: String,
    val description: String? = null,
    val owner: String? = null,
    val image: String? = null,
    val total: Int? = null,
    val contentsAvailable: Boolean = false,
    val stored: Int = 0,
    val matched: Int = 0,
    /** Songs that are really on the server now (matched to a song Navidrome still has). */
    val playable: Int = 0,
    val ambiguous: Int = 0,
    val missing: Int = 0,
    val importedPlaylistId: String? = null,
    val importedAt: String? = null,
    /** library (your Spotify playlists) | link (added from a Spotify link) | file (imported from a file) |
     *  catalog (someone else's public playlist, found with search; not in your library) */
    val source: String = "library",
    /** unchecked | ok | partial | empty | forbidden | not_found | error | file */
    val contentsStatus: String? = null,
    /** Why the songs couldn't be read, or which items were skipped (exact reason from the server). */
    val contentsReason: String? = null,
    val skipped: Int = 0,
    val checkedAt: String? = null,
    val tracks: List<SpotifyTrack> = emptyList(),
)

@Serializable
data class LibrarySearch(
    val query: String = "",
    val tracks: List<SpotifyTrack> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList(),
    /** True when the whole Spotify catalog was searched (not only your library). */
    val catalog: Boolean = false,
    val catalogError: String? = null,
    /** Spotify's best song for the query (one of [tracks]). */
    val topTrackId: String? = null,
    /** Offset for the next page of songs (pass it back as offset), null at the end. */
    val next: Int? = null,
)

@Serializable
data class MatchCounts(
    val spotify_tracks: Int = 0, val matched: Int = 0, val ambiguous: Int = 0, val missing: Int = 0,
    val with_duplicates: Int = 0, val library_songs: Int = 0, val liked: Int = 0, val liked_matched: Int = 0,
)

@Serializable
data class MatchRun(val id: Long = 0, val trigger: String? = null, val started_at: String? = null,
                    val finished_at: String? = null, val status: String? = null, val error: String? = null)

@Serializable
data class LibrarySummary(val counts: MatchCounts = MatchCounts(), val lastRun: MatchRun? = null,
                          val running: Boolean = false, val serviceAccount: Boolean = false)

@Serializable
data class SyncStatus(
    val connected: Boolean = false,
    val account: SyncAccount? = null,
    val running: Boolean = false,
    val next_run: String? = null,
    val last_run: SyncRun? = null,
    val counts: SyncCounts = SyncCounts(),
)

@Serializable
data class SyncCounts(
    val playlists: Int = 0, val playlists_with_songs: Int = 0, val playlists_unreadable: Int = 0,
    val playlists_from_files: Int = 0, val tracks: Int = 0, val liked: Int = 0,
)

@Serializable
data class SyncAccount(val id: String? = null, val name: String? = null)

@Serializable
data class SyncRun(val status: String? = null, val started_at: String? = null, val finished_at: String? = null,
                   val error: String? = null)

@Serializable
data class StartResult(val started: Boolean = false, val reason: String? = null)

@Serializable
data class ImportResult(val playlistId: String? = null, val matched: Int = 0, val total: Int = 0, val starred: Int = 0)

// ---------------------------------------------------------------- missing music (sync-api /missing)

@Serializable
data class MatchCandidate(@SerialName("song_id") val songId: String, val title: String? = null, val artist: String? = null,
                          val album: String? = null, val score: Double = 0.0)

/**
 * A song from Spotify or an imported playlist and what Tune knows about getting it.
 * [state]: in_library | needs_review | available | searching | downloading | awaiting_import | importing |
 * imported | unavailable | failed | not_checked. Only in_library is playable.
 */
@Serializable
data class MissingTrack(
    val spotifyId: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val image: String? = null,
    val durationMs: Int? = null,
    val isrc: String? = null,
    val liked: Boolean = false,
    val origin: String? = null,
    val state: String = "missing",
    val detail: String? = null,
    val playable: Boolean = false,
    val confidence: Double? = null,
    val method: String? = null,
    val duplicates: Int = 0,
    val candidates: List<MatchCandidate> = emptyList(),
    val songId: String? = null,
    val albumKey: String? = null,
) {
    val artistLine get() = artists.joinToString(", ")
}

@Serializable
data class MissingAlbum(
    val key: String,
    val artist: String,
    val album: String? = null,
    val image: String? = null,
    val tracks: Int = 0,
    val missing: Int = 0,
    val liked: Int = 0,
    val states: Map<String, Int> = emptyMap(),
    val state: String = "missing",
    val spotifyAlbumId: String? = null,
)

@Serializable
data class MissingArtist(
    val key: String,
    val artist: String,
    val image: String? = null,
    val tracks: Int = 0,
    val missing: Int = 0,
    val liked: Int = 0,
    val albumCount: Int = 0,
    val states: Map<String, Int> = emptyMap(),
    val state: String = "missing",
)

@Serializable data class MissingTrackPage(val total: Int = 0, val items: List<MissingTrack> = emptyList())
@Serializable data class MissingAlbumPage(val total: Int = 0, val items: List<MissingAlbum> = emptyList())
@Serializable data class MissingArtistPage(val total: Int = 0, val items: List<MissingArtist> = emptyList())

@Serializable
data class MissingSummary(
    val tracks: Int = 0,
    val states: Map<String, Int> = emptyMap(),
    val matched: Int = 0,
    /** Songs that are really on the server now (matched to a song Navidrome still has). */
    val playable: Int = 0,
    val missing: Int = 0,
    val duplicates: Int = 0,
    val librarySongs: Int = 0,
    val missingAlbums: Int = 0,
    val source: String? = null,
)

@Serializable data class DecisionBody(val songId: String, val decision: String)
@Serializable data class DecisionResult(val saved: Boolean = false, val rematching: Boolean = false)
// ---------------------------------------------------------------- playlist imports (sync-api /library/imports)

@Serializable
data class ImportedPlaylist(val name: String, val playlistId: String? = null, val action: String, val tracks: Int = 0,
                            val newTracks: Int = 0, val duplicatesRemoved: Int = 0, val skipped: Int = 0,
                            val reason: String? = null)

@Serializable data class FileImportResult(val format: String? = null, val playlists: List<ImportedPlaylist> = emptyList())
@Serializable data class LinkBody(val url: String)
@Serializable data class LinkResult(val status: String? = null, val reason: String? = null, val playlistId: String? = null,
                                    val name: String? = null)

@Serializable data class Me(val username: String = "", val admin: Boolean = false, val via: String? = null)

// ---------------------------------------------------------------- listening (Your stats, playlists from a prompt)

@Serializable data class ListenDto(
    val songId: String, val title: String? = null, val artist: String? = null, val artistId: String? = null,
    val album: String? = null, val albumId: String? = null, val genre: String? = null, val coverArt: String? = null,
    val listenedMs: Long, val playedAt: String,
)
@Serializable data class ListenBatch(val listens: List<ListenDto>, val device: String)

@Serializable data class StatSong(
    val id: String, val title: String? = null, val artist: String? = null, val artistId: String? = null, val album: String? = null,
    val albumId: String? = null, val coverArt: String? = null, val genre: String? = null, val plays: Int = 0, val minutes: Int = 0,
)
@Serializable data class StatArtist(val name: String? = null, val artistId: String? = null, val coverArt: String? = null, val plays: Int = 0, val minutes: Int = 0)
@Serializable data class StatGenre(val name: String = "", val plays: Int = 0, val minutes: Int = 0)
@Serializable data class StatsDto(
    val range: String = "month", val minutes: Int = 0, val plays: Int = 0, val songs: Int = 0, val artists: Int = 0, val days: Int = 0,
    val since: String? = null, val topSongs: List<StatSong> = emptyList(), val topArtists: List<StatArtist> = emptyList(),
    val topGenres: List<StatGenre> = emptyList(), val byHour: List<Int> = emptyList(),
)

@Serializable data class PromptBody(val prompt: String)
@Serializable data class PromptResult(val title: String = "", val understood: List<String> = emptyList(), val songs: List<app.tune.music.data.api.Song> = emptyList())

// ---------------------------------------------------------------- API (auth added by SubsonicInterceptor)

interface TuneServerApi {
    @GET("sync/status") suspend fun syncStatus(): SyncStatus
    @POST("sync/now") suspend fun syncNow(): StartResult
    @POST("sync/auth/disconnect") suspend fun disconnect(): JsonElement?

    @GET("sync/library/search")
    suspend fun search(@Query("q") q: String, @Query("limit") limit: Int = 20, @Query("offset") offset: Int = 0): LibrarySearch

    @GET("sync/library/summary") suspend fun summary(): LibrarySummary
    @POST("sync/library/match") suspend fun matchNow(): StartResult

    @GET("sync/library/tracks")
    suspend fun tracks(@Query("status") status: String, @Query("liked") liked: Boolean = false,
                       @Query("q") q: String? = null, @Query("limit") limit: Int = 50,
                       @Query("offset") offset: Int = 0): List<SpotifyTrack>

    // following artists and hiding songs (follows.py)
    @retrofit2.http.PUT("sync/library/artists/{id}/follow") suspend fun follow(@Path("id") id: String, @Body body: FollowBody): JsonElement
    @GET("sync/library/hidden") suspend fun hiddenSongs(): HiddenList
    @retrofit2.http.PUT("sync/library/hidden/{id}") suspend fun hide(@Path("id") id: String, @Body body: HideBody): JsonElement
    @DELETE("sync/library/hidden/{id}") suspend fun unhide(@Path("id") id: String): JsonElement

    /** The file's lyrics, else LRCLIB's (lyrics.py); same shape as OpenSubsonic's structuredLyrics. */
    @GET("sync/library/lyrics/{id}") suspend fun lyrics(@Path("id") id: String): app.tune.music.data.api.StructuredLyrics

    @GET("sync/library/loudness") suspend fun loudness(@Query("ids") ids: String): LoudnessDto
    @GET("sync/library/loudness/summary") suspend fun loudnessSummary(): LoudnessSummary

    @POST("sync/library/listens") suspend fun listens(@Body body: ListenBatch): JsonElement
    @GET("sync/library/stats") suspend fun stats(@Query("range") range: String, @Query("tz") tz: String): StatsDto
    @POST("sync/library/prompt-playlist") suspend fun promptPlaylist(@Body body: PromptBody): PromptResult

    // playlist extras (covers, collaborative) and Your Library's pins and folders: app.tune.music.data.playlists
    @GET("sync/library/playlists/extras") suspend fun playlistExtras(): app.tune.music.data.playlists.ExtrasDto
    @retrofit2.http.PUT("sync/library/playlists/{id}/cover")
    suspend fun setCover(@Path("id") id: String, @Body body: RequestBody, @Query("copy_from") copyFrom: String? = null): JsonElement
    @DELETE("sync/library/playlists/{id}/cover") suspend fun removeCover(@Path("id") id: String): JsonElement
    @retrofit2.http.PUT("sync/library/playlists/{id}/collaborative")
    suspend fun setCollaborative(@Path("id") id: String, @Body body: app.tune.music.data.playlists.CollabBody): JsonElement
    @POST("sync/library/playlists/{id}/songs")
    suspend fun changeSongs(@Path("id") id: String, @Body body: app.tune.music.data.playlists.SongsBody): JsonElement
    @GET("sync/library/layout") suspend fun layout(): app.tune.music.data.playlists.LibraryLayout
    @retrofit2.http.PUT("sync/library/layout") suspend fun putLayout(@Body body: app.tune.music.data.playlists.LibraryLayout): app.tune.music.data.playlists.LibraryLayout

    @GET("sync/library/spotify/playlists") suspend fun playlists(): List<SpotifyPlaylist>
    @GET("sync/library/spotify/playlists/{id}") suspend fun playlist(@Path("id") id: String): SpotifyPlaylist
    @POST("sync/library/spotify/playlists/{id}/import") suspend fun importPlaylist(@Path("id") id: String): ImportResult
    @POST("sync/library/spotify/playlists/resync") suspend fun resyncImports(): JsonElement
    @POST("sync/library/spotify/liked/import") suspend fun importLiked(): ImportResult
    @GET("sync/library/spotify/albums") suspend fun savedAlbums(): List<SpotifyAlbum>
    @GET("sync/library/spotify/artists") suspend fun followedArtists(): List<SpotifyArtist>

    @GET("sync/auth/me") suspend fun me(): Me

    @GET("sync/library/home") suspend fun home(): HomeFeed
    @GET("sync/library/spotify/liked/ids") suspend fun likedIds(): LikedIds
    @GET("sync/library/spotify/liked")
    suspend fun liked(@Query("limit") limit: Int = 500, @Query("offset") offset: Int = 0): LikedPage
    @GET("sync/library/spotify/albums/{id}") suspend fun album(@Path("id") id: String): SpotifyAlbum
    @GET("sync/library/spotify/artists/{id}") suspend fun artist(@Path("id") id: String): SpotifyArtist
    @GET("sync/settings") suspend fun settings(): ServerSettings
    @retrofit2.http.PUT("sync/settings") suspend fun putSettings(@Body body: SettingsBody): ServerSettings

    @GET("sync/missing/summary") suspend fun missingSummary(): MissingSummary
    @GET("sync/missing/tracks")
    suspend fun missingTracks(@Query("state") state: String? = null, @Query("q") q: String? = null,
                              @Query("liked") liked: Boolean = false, @Query("playlist") playlist: String? = null,
                              @Query("album") album: String? = null, @Query("only_missing") onlyMissing: Boolean = false,
                              @Query("limit") limit: Int = 100,
                              @Query("offset") offset: Int = 0): MissingTrackPage
    @GET("sync/missing/albums")
    suspend fun missingAlbums(@Query("state") state: String? = null, @Query("q") q: String? = null,
                              @Query("limit") limit: Int = 100, @Query("offset") offset: Int = 0): MissingAlbumPage
    @GET("sync/missing/artists")
    suspend fun missingArtists(@Query("q") q: String? = null, @Query("limit") limit: Int = 100,
                               @Query("offset") offset: Int = 0): MissingArtistPage
    @POST("sync/missing/tracks/{id}/decision")
    suspend fun decide(@Path("id") spotifyId: String, @Body body: DecisionBody): DecisionResult

    @GET("sync/songs/summary") suspend fun songsSummary(): SongsSummary
    @GET("sync/songs/jobs") suspend fun songJobs(@Query("status") status: String? = null, @Query("limit") limit: Int = 100): List<SongJob>
    @POST("sync/songs/requests") suspend fun requestSongs(@Body body: SongRequestBody): SongRequestResult
    @POST("sync/songs/links") suspend fun songLink(@Body body: SongLinkBody): SongJob
    @POST("sync/songs/jobs/{id}/retry") suspend fun retrySong(@Path("id") id: Int, @Body body: SongRetryBody): SongJob
    @DELETE("sync/songs/jobs/{id}")
    suspend fun cancelSong(@Path("id") id: Int, @Query("deleteFile") deleteFile: Boolean = false): SongCancelResult

    @Multipart
    @POST("sync/library/imports")
    suspend fun importFile(@Part file: MultipartBody.Part, @Part("name") name: RequestBody? = null): FileImportResult
    @POST("sync/library/playlists/link") suspend fun importLink(@Body body: LinkBody): LinkResult
    @DELETE("sync/library/playlists/{id}") suspend fun deleteFilePlaylist(@Path("id") id: String): JsonElement
}

@Singleton
class TuneServerRepository @Inject constructor(val api: TuneServerApi) {
    suspend fun search(q: String, offset: Int = 0) = api.search(q, offset = offset)
    suspend fun summary() = api.summary()
    suspend fun syncStatus() = api.syncStatus()
    suspend fun syncNow() = api.syncNow()
    suspend fun matchNow() = api.matchNow()
    suspend fun disconnect() { api.disconnect() }
    suspend fun tracks(status: String, liked: Boolean = false, q: String? = null, offset: Int = 0) =
        api.tracks(status, liked, q, offset = offset)
    suspend fun playlists() = api.playlists()
    suspend fun playlist(id: String) = api.playlist(id)
    suspend fun importPlaylist(id: String) = api.importPlaylist(id)
    suspend fun resyncImports() { api.resyncImports() }
    suspend fun importLiked() = api.importLiked()
    suspend fun savedAlbums() = api.savedAlbums()
    suspend fun followedArtists() = api.followedArtists()

    suspend fun me() = api.me()
    suspend fun home() = api.home()
    /** All liked songs (Spotify's order), every page. */
    suspend fun liked(): LikedPage {
        val first = api.liked(offset = 0)
        val items = first.items.toMutableList()
        while (items.size < first.total) {
            val next = api.liked(offset = items.size).items
            if (next.isEmpty()) break
            items += next
        }
        return first.copy(items = items)
    }
    suspend fun album(id: String) = api.album(id)
    suspend fun artist(id: String) = api.artist(id)
    suspend fun settings() = api.settings()
    suspend fun putSettings(syncIntervalHours: Double? = null, songsAuto: Boolean? = null, songsPerHour: Int? = null,
                            songSources: List<String>? = null, soulseekPrefer: String? = null) =
        api.putSettings(SettingsBody(syncIntervalHours, songsAuto, songsPerHour, songSources, soulseekPrefer))
    suspend fun missingSummary() = api.missingSummary()
    suspend fun missingTracks(state: String? = null, q: String? = null, liked: Boolean = false, playlist: String? = null,
                              album: String? = null, onlyMissing: Boolean = true, offset: Int = 0) =
        api.missingTracks(state, q?.takeIf { it.isNotBlank() }, liked, playlist, album, onlyMissing, offset = offset)
    suspend fun missingAlbums(state: String? = null, q: String? = null, offset: Int = 0) =
        api.missingAlbums(state, q?.takeIf { it.isNotBlank() }, offset = offset)
    suspend fun missingArtists(q: String? = null, offset: Int = 0) = api.missingArtists(q?.takeIf { it.isNotBlank() }, offset = offset)
    suspend fun approve(spotifyId: String, songId: String) = api.decide(spotifyId, DecisionBody(songId, "approve"))
    suspend fun reject(spotifyId: String, songId: String) = api.decide(spotifyId, DecisionBody(songId, "reject"))

    suspend fun songsSummary() = api.songsSummary()
    suspend fun songJobs(status: String? = null) = api.songJobs(status)
    /**
     * kind: track | playlist | album | artist | liked | all, with a Spotify id (any song or album on Spotify, not
     * only imported ones). sources: null = the server's order (Soulseek, then YouTube).
     */
    suspend fun requestSongs(kind: String, id: String? = null, sources: List<String>? = null) =
        api.requestSongs(SongRequestBody(kind, id, sources))
    /** Download this YouTube video for the song (replaces a wrong pick). */
    suspend fun songLink(url: String, spotifyId: String?) = api.songLink(SongLinkBody(url.trim(), spotifyId))
    suspend fun retrySong(id: Int, sources: List<String>? = null) = api.retrySong(id, SongRetryBody(sources))
    suspend fun cancelSong(id: Int, deleteFile: Boolean = false) = api.cancelSong(id, deleteFile)
    suspend fun importFile(fileName: String, bytes: ByteArray, mime: String?): FileImportResult {
        val body = bytes.toRequestBody((mime ?: "application/octet-stream").toMediaTypeOrNull())
        return api.importFile(MultipartBody.Part.createFormData("file", fileName, body))
    }
    suspend fun importLink(url: String) = api.importLink(LinkBody(url.trim()))
    suspend fun deleteFilePlaylist(id: String) { api.deleteFilePlaylist(id) }
}
