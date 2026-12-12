package app.tune.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tune.music.data.session.AuthState
import app.tune.music.data.session.SessionManager
import app.tune.music.ui.MainScreen
import app.tune.music.ui.common.LocalCoverUrl
import app.tune.music.ui.login.LoginScreen
import app.tune.music.ui.theme.AppearanceRepository
import app.tune.music.ui.theme.TuneColors
import app.tune.music.ui.theme.TuneTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var sessions: SessionManager
    @Inject lateinit var appearance: AppearanceRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        runBlocking { appearance.load() }   // a tiny file: the first frame is already in the chosen colours
        setContent {
            TuneTheme {
                CompositionLocalProvider(LocalCoverUrl provides { id, size -> sessions.coverUrl(id, size) }) {
                    val auth by sessions.state.collectAsStateWithLifecycle()
                    when (auth) {
                        AuthState.Loading -> Box(Modifier.fillMaxSize().background(TuneColors.Background))
                        AuthState.LoggedOut -> LoginScreen()
                        is AuthState.LoggedIn -> MainScreen()
                    }
                }
            }
        }
    }
}
