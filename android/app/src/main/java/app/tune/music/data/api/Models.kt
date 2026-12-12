package app.tune.music.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** OpenSubsonic JSON envelope: {"subsonic-response": {...}} */
@Serializable
data class Envelope(@SerialName("subsonic-response") val response: SubsonicResponse)

@Serializable
data class SubsonicResponse(
    val status: String,
    val version: String? = null,
    val error: ApiError? = null,
    val albumList2: AlbumList? = null,
    val album: Album? = null,
    val artist: Artist? = null,
    val artists: ArtistsIndex? = null,
    val playlists: Playlists? = null,
    val playlist: Playlist? = null,
    val searchResult3: SearchResult? = null,
    val starred2: Starred? = null,
    val randomSongs: SongList? = null,
    val genres: Genres? = null,
    val lyricsList: LyricsList? = null,
    val similarSongs2: SongList? = null,
    val similarSongs: SongList? = null,
    val shares: Shares? = null,
    val user: User? = null,
    val song: Song? = null,
)

@Serializable
data class ApiError(val code: Int = 0, val message: String? = null)

class SubsonicException(message: String, val code: Int) : Exception(message)

fun Envelope.unwrap(): SubsonicResponse {
    if (response.status != "ok") {
        val e = response.error
        throw SubsonicException(e?.message ?: "Server error", e?.code ?: 0)
    }
    return response
}

@Serializable
data class Song(
    val id: String,
    val title: String = "",
    val artist: String? = null,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val coverArt: String? = null,
    val duration: Int? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val suffix: String? = null,
    val bitRate: Int? = null,
    val starred: String? = null,
    val genre: String? = null,
    val playCount: Int? = null,
)

@Serializable
data class Album(
    val id: String,
    val name: String = "",
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val starred: String? = null,
    /** When the album was added to the server (ISO time). */
    val created: String? = null,
    val song: List<Song> = emptyList(),
)

@Serializable
data class Artist(
    val id: String,
    val name: String = "",
    val coverArt: String? = null,
    val albumCount: Int? = null,
    val artistImageUrl: String? = null,
    val starred: String? = null,
    val album: List<Album> = emptyList(),
)

@Serializable
data class AlbumList(val album: List<Album> = emptyList())

@Serializable
data class ArtistsIndex(val index: List<ArtistIndexEntry> = emptyList())

@Serializable
data class ArtistIndexEntry(val name: String = "", val artist: List<Artist> = emptyList())

@Serializable
data class Playlists(val playlist: List<Playlist> = emptyList())

@Serializable
data class Playlist(
    val id: String,
    val name: String = "",
    val comment: String? = null,
    val owner: String? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val coverArt: String? = null,
    val changed: String? = null,
    val public: Boolean? = null,
    val entry: List<Song> = emptyList(),
)

@Serializable
data class SearchResult(
    val artist: List<Artist> = emptyList(),
    val album: List<Album> = emptyList(),
    val song: List<Song> = emptyList(),
)

@Serializable
data class Starred(
    val artist: List<Artist> = emptyList(),
    val album: List<Album> = emptyList(),
    val song: List<Song> = emptyList(),
)

@Serializable
data class SongList(val song: List<Song> = emptyList())

@Serializable
data class Genres(val genre: List<Genre> = emptyList())

@Serializable
data class Genre(val value: String = "", val songCount: Int = 0, val albumCount: Int = 0)

@Serializable
data class LyricsList(val structuredLyrics: List<StructuredLyrics> = emptyList())

@Serializable
data class StructuredLyrics(
    val lang: String? = null,
    val synced: Boolean = false,
    val line: List<LyricLine> = emptyList(),
    /** From sync-api's lyrics endpoint: "embedded", "lrclib" or "none". */
    val source: String? = null,
    val instrumental: Boolean = false,
)

@Serializable
data class LyricLine(val start: Long? = null, val value: String = "")

@Serializable
data class Shares(val share: List<Share> = emptyList())

@Serializable
data class Share(val id: String = "", val url: String = "", val description: String? = null)

@Serializable
data class User(
    val username: String = "",
    val email: String? = null,
    val adminRole: Boolean = false,
    val downloadRole: Boolean = false,
    val shareRole: Boolean = false,
)
