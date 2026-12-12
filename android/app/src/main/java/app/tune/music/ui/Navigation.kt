package app.tune.music.ui

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavHostController

object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val LIBRARY = "library"
    const val PROFILE = "profile"
    const val MIX = "mix/{mixId}"
    const val DOWNLOADS = "downloads"
    const val ALBUM = "album/{albumId}"
    const val PLAYLIST = "playlist/{playlistId}"
    const val LIKED = "liked"
    const val ARTIST = "artist/{id}"
    const val GENRE = "genre/{name}"
    const val SPOTIFY = "spotify"
    /** Spotify playlist, album, artist or liked songs: kind = playlist | album | artist | liked. */
    const val SPOTIFY_PAGE = "sp/{kind}/{spotifyId}"
    const val SPOTIFY_TRACKS = "spotify/tracks/{filter}"
    const val ACQUISITION = "acquisition"
    const val MISSING = "missing"
    const val PLAYLIST_IMPORT = "playlist-import"
    const val STATS = "stats"
    const val PROMPT = "prompt"
    const val WHATS_NEW = "whats-new"
}

/** Navigation actions available to every screen. */
class AppNav(private val nav: NavHostController) {
    fun album(id: String) = nav.navigate("album/${Uri.encode(id)}")
    fun playlist(id: String) = nav.navigate("playlist/${Uri.encode(id)}")
    fun artist(id: String) = nav.navigate("artist/${Uri.encode(id)}")
    fun genre(name: String) = nav.navigate("genre/${Uri.encode(name)}")
    fun liked() = nav.navigate(Routes.LIKED)
    fun mix(id: String) = nav.navigate("mix/${Uri.encode(id)}")
    fun downloads() = nav.navigate(Routes.DOWNLOADS)
    fun spotify() = nav.navigate(Routes.SPOTIFY)
    fun spotifyPlaylist(id: String) = nav.navigate("sp/playlist/${Uri.encode(id)}")
    fun spotifyAlbum(id: String) = nav.navigate("sp/album/${Uri.encode(id)}")
    fun spotifyArtist(id: String) = nav.navigate("sp/artist/${Uri.encode(id)}")
    fun spotifyLiked() = nav.navigate("sp/liked/me")
    /** filter: missing | ambiguous | matched | liked */
    fun spotifyTracks(filter: String) = nav.navigate("spotify/tracks/${Uri.encode(filter)}")
    fun acquisition() = nav.navigate(Routes.ACQUISITION)
    fun missing() = nav.navigate(Routes.MISSING) { launchSingleTop = true }
    fun playlistImport() = nav.navigate(Routes.PLAYLIST_IMPORT) { launchSingleTop = true }
    fun profile() = nav.navigate(Routes.PROFILE) { launchSingleTop = true }
    fun stats() = nav.navigate(Routes.STATS) { launchSingleTop = true }
    fun prompt() = nav.navigate(Routes.PROMPT) { launchSingleTop = true }
    fun whatsNew() = nav.navigate(Routes.WHATS_NEW) { launchSingleTop = true }
    fun back() = nav.popBackStack()
}

val LocalAppNav = staticCompositionLocalOf<AppNav> { error("AppNav not provided") }
