package app.tune.music.data.api

import retrofit2.http.GET
import retrofit2.http.Query

/**
 * OpenSubsonic endpoints. Server address and auth params (u, t, s, v, c, f)
 * are added by [app.tune.music.data.session.SubsonicInterceptor].
 */
interface SubsonicApi {
    @GET("rest/ping")
    suspend fun ping(): Envelope

    @GET("rest/getAlbumList2")
    suspend fun albumList(
        @Query("type") type: String,
        @Query("size") size: Int = 20,
        @Query("offset") offset: Int = 0,
        @Query("genre") genre: String? = null,
    ): Envelope

    @GET("rest/getAlbum")
    suspend fun album(@Query("id") id: String): Envelope

    @GET("rest/getArtist")
    suspend fun artist(@Query("id") id: String): Envelope

    @GET("rest/getArtists")
    suspend fun artists(): Envelope

    @GET("rest/getPlaylists")
    suspend fun playlists(): Envelope

    @GET("rest/getPlaylist")
    suspend fun playlist(@Query("id") id: String): Envelope

    @GET("rest/search3")
    suspend fun search(
        @Query("query") query: String,
        @Query("artistCount") artistCount: Int = 6,
        @Query("albumCount") albumCount: Int = 10,
        @Query("songCount") songCount: Int = 25,
        @Query("songOffset") songOffset: Int = 0,
    ): Envelope

    @GET("rest/getStarred2")
    suspend fun starred(): Envelope

    @GET("rest/getRandomSongs")
    suspend fun randomSongs(@Query("size") size: Int = 50, @Query("genre") genre: String? = null): Envelope

    @GET("rest/getGenres")
    suspend fun genres(): Envelope

    @GET("rest/star")
    suspend fun star(@Query("id") id: String? = null, @Query("albumId") albumId: String? = null): Envelope

    @GET("rest/unstar")
    suspend fun unstar(@Query("id") id: String? = null, @Query("albumId") albumId: String? = null): Envelope

    @GET("rest/scrobble")
    suspend fun scrobble(@Query("id") id: String, @Query("submission") submission: Boolean): Envelope

    @GET("rest/getLyricsBySongId")
    suspend fun lyrics(@Query("id") id: String): Envelope

    @GET("rest/getSimilarSongs2")
    suspend fun similarSongs2(@Query("id") artistId: String, @Query("count") count: Int = 50): Envelope

    @GET("rest/getSimilarSongs")
    suspend fun similarSongs(@Query("id") id: String, @Query("count") count: Int = 50): Envelope

    @GET("rest/createPlaylist")
    suspend fun createPlaylist(
        @Query("name") name: String? = null,
        @Query("playlistId") playlistId: String? = null,
        @Query("songId") songIds: List<String> = emptyList(),
    ): Envelope

    @GET("rest/updatePlaylist")
    suspend fun updatePlaylist(
        @Query("playlistId") playlistId: String,
        @Query("name") name: String? = null,
        @Query("comment") comment: String? = null,
        @Query("songIdToAdd") add: List<String> = emptyList(),
        @Query("songIndexToRemove") removeIndexes: List<Int> = emptyList(),
        @Query("public") public: Boolean? = null,
    ): Envelope

    @GET("rest/deletePlaylist")
    suspend fun deletePlaylist(@Query("id") id: String): Envelope

    @GET("rest/createShare")
    suspend fun createShare(@Query("id") id: String, @Query("description") description: String? = null): Envelope

    @GET("rest/getUser")
    suspend fun user(@Query("username") username: String): Envelope

    @GET("rest/getSong")
    suspend fun song(@Query("id") id: String): Envelope
}
