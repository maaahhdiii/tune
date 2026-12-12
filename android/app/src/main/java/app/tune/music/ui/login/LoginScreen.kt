package app.tune.music.ui.login

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.R
import app.tune.music.data.MusicRepository
import app.tune.music.data.session.SessionManager
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LoginUi(val busy: Boolean = false, val error: String? = null)

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val sessions: SessionManager,
    private val repo: MusicRepository,
) : ViewModel() {
    private val _ui = MutableStateFlow(LoginUi())
    val ui = _ui.asStateFlow()

    fun signIn(server: String, username: String, password: String) {
        val url = SessionManager.normalizeServer(server)
        when {
            url == null -> { _ui.value = LoginUi(error = "Enter your server address."); return }
            username.isBlank() || password.isEmpty() -> { _ui.value = LoginUi(error = "Enter your username and password."); return }
        }
        _ui.value = LoginUi(busy = true)
        viewModelScope.launch {
            val candidate = SessionManager.createSession(url!!, username, password)
            sessions.useTemporarily(candidate)
            try {
                repo.ping()
                sessions.save(candidate)
            } catch (e: Exception) {
                sessions.useTemporarily(null)
                _ui.value = LoginUi(error = e.userMessage())
            }
        }
    }
}

@Composable
fun LoginScreen(vm: LoginViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var server by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    val submit = { vm.signIn(server, user, password) }

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(TuneColors.AccentDim.copy(alpha = 0.45f), TuneColors.Background), endY = 1400f))
            .systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(48.dp))
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(120.dp))
        Text("Tune", style = MaterialTheme.typography.displaySmall)
        Text("Your music, from your own server.", style = MaterialTheme.typography.bodyLarge, color = TuneColors.TextMuted)
        Spacer(Modifier.height(36.dp))

        val fieldShape = RoundedCornerShape(10.dp)
        OutlinedTextField(server, { server = it }, label = { Text("Server address") },
            placeholder = { Text("https://music.your-tailnet.ts.net") }, singleLine = true, shape = fieldShape,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, shape = fieldShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, shape = fieldShape,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }), modifier = Modifier.fillMaxWidth())

        ui.error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = TuneColors.Error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = submit, enabled = !ui.busy, shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (ui.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = TuneColors.Background)
            else Text("Sign in", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(16.dp))
        Text("Use your Navidrome username and password. Connect Tailscale first when you're away from home.",
            style = MaterialTheme.typography.bodySmall, color = TuneColors.TextFaint)
    }
}
