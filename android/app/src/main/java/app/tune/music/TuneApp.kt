package app.tune.music

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.tune.music.data.downloads.DownloadRepository
import app.tune.music.data.session.AuthState
import app.tune.music.data.session.SessionManager
import app.tune.music.di.ApplicationScope
import app.tune.music.player.PlayerController
import app.tune.music.widget.PlayerWidget
import coil.ImageLoader
import coil.ImageLoaderFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class TuneApp : Application(), ImageLoaderFactory, Configuration.Provider {
    @Inject lateinit var sessions: SessionManager
    @Inject lateinit var player: Lazy<PlayerController>
    @Inject lateinit var connect: Lazy<app.tune.music.connect.ConnectClient>
    @Inject lateinit var repo: Lazy<app.tune.music.data.MusicRepository>
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            sessions.restore()
            // Tune Connect: see and control your other Tune apps (it follows sign-in and sign-out itself)
            connect.get().start()
            if (sessions.state.first() is AuthState.LoggedIn) {
                // which songs are liked: starred on the server, or in Spotify Liked Songs
                launch { runCatching { repo.get().starred() } }
                launch { repo.get().refreshSpotifyLiked() }
                // resume unfinished downloads, and keep downloaded playlists in step with their source
                DownloadRepository.startWorker(this@TuneApp, sessions.downloadOverCellular.value)
                DownloadRepository.scheduleSync(this@TuneApp)
                // Keep the home-screen widget in step with playback.
                player.get().state
                    .map { Triple(it.current?.id, it.isPlaying, it.current?.coverArt) }
                    .distinctUntilChanged()
                    .collect { runCatching { PlayerWidget.refresh(this@TuneApp) } }
            }
        }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .crossfade(true)
        .respectCacheHeaders(false)   // cover art rarely changes; cache it even without headers
        .build()
}
