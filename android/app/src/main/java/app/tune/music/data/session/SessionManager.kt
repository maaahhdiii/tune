package app.tune.music.data.session

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

private val Context.sessionStore by preferencesDataStore("session")

/**
 * Subsonic token auth: token = md5(password + salt). Only salt + token are stored,
 * never the password itself.
 */
data class Session(val serverUrl: String, val username: String, val salt: String, val token: String) {
    fun authParams(): List<Pair<String, String>> = listOf(
        "u" to username, "t" to token, "s" to salt, "v" to "1.16.1", "c" to "Tune", "f" to "json",
    )
}

sealed interface AuthState {
    data object Loading : AuthState
    data object LoggedOut : AuthState
    data class LoggedIn(val session: Session) : AuthState
}

@Singleton
class SessionManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _maxBitRate = MutableStateFlow(0)
    /** 0 = original quality, otherwise kbps for server-side transcoding. */
    val maxBitRate: StateFlow<Int> = _maxBitRate.asStateFlow()

    private val _downloadBitRate = MutableStateFlow(320)
    /** 0 = original file, otherwise kbps (transcoded to MP3 by the server). */
    val downloadBitRate: StateFlow<Int> = _downloadBitRate.asStateFlow()

    private val _downloadOverCellular = MutableStateFlow(false)
    /** Off (like Spotify): downloads wait for Wi-Fi. */
    val downloadOverCellular: StateFlow<Boolean> = _downloadOverCellular.asStateFlow()

    @Volatile
    var active: Session? = null
        private set

    suspend fun restore() {
        val p = context.sessionStore.data.first()
        val s = run {
            val url = p[SERVER] ?: return@run null
            Session(url, p[USER] ?: return@run null, p[SALT] ?: return@run null, p[TOKEN] ?: return@run null)
        }
        _maxBitRate.value = p[BITRATE] ?: 0
        _downloadBitRate.value = p[DL_BITRATE] ?: 320
        _downloadOverCellular.value = p[DL_CELLULAR] ?: false
        active = s
        _state.value = s?.let { AuthState.LoggedIn(it) } ?: AuthState.LoggedOut
    }

    /** Used while testing credentials before they are saved. */
    fun useTemporarily(session: Session?) {
        active = session
    }

    suspend fun save(session: Session) {
        context.sessionStore.edit {
            it[SERVER] = session.serverUrl
            it[USER] = session.username
            it[SALT] = session.salt
            it[TOKEN] = session.token
        }
        active = session
        _state.value = AuthState.LoggedIn(session)
    }

    suspend fun logout() {
        context.sessionStore.edit {
            it.remove(SERVER); it.remove(USER); it.remove(SALT); it.remove(TOKEN)
        }
        active = null
        _state.value = AuthState.LoggedOut
    }

    suspend fun setMaxBitRate(kbps: Int) {
        context.sessionStore.edit { it[BITRATE] = kbps }
        _maxBitRate.value = kbps
    }

    suspend fun setDownloadBitRate(kbps: Int) {
        context.sessionStore.edit { it[DL_BITRATE] = kbps }
        _downloadBitRate.value = kbps
    }

    suspend fun setDownloadOverCellular(on: Boolean) {
        context.sessionStore.edit { it[DL_CELLULAR] = on }
        _downloadOverCellular.value = on
    }

    fun downloadUrl(songId: String): String? {
        val br = _downloadBitRate.value
        return if (br <= 0) buildUrl("download", listOf("id" to songId))
        else buildUrl("stream", listOf("id" to songId, "maxBitRate" to br.toString(), "format" to "mp3"))
    }

    fun streamUrl(songId: String): String {
        val extra = buildList {
            add("id" to songId)
            val br = _maxBitRate.value
            if (br > 0) { add("maxBitRate" to br.toString()); add("format" to "mp3") }
        }
        return buildUrl("stream", extra) ?: ""
    }

    /** Navidrome's ping, to test whether the server answers. */
    fun pingUrl(): String? = buildUrl("ping", emptyList())

    /** A cover's address: Navidrome's cover art, or a full address as is (a playlist picture you chose). */
    fun coverUrl(coverId: String?, size: Int = 600): String? = when {
        coverId == null -> null
        coverId.startsWith("https://") || coverId.startsWith("http://") -> coverId
        else -> buildUrl("getCoverArt", listOf("id" to coverId, "size" to size.toString()))
    }

    private fun buildUrl(endpoint: String, params: List<Pair<String, String>>): String? {
        val s = active ?: return null
        val b = s.serverUrl.toHttpUrlOrNull()?.newBuilder() ?: return null
        b.addPathSegment("rest").addPathSegment(endpoint)
        s.authParams().forEach { (k, v) -> b.addQueryParameter(k, v) }
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build().toString()
    }

    companion object {
        private val SERVER = stringPreferencesKey("server")
        private val USER = stringPreferencesKey("user")
        private val SALT = stringPreferencesKey("salt")
        private val TOKEN = stringPreferencesKey("token")
        private val BITRATE = intPreferencesKey("max_bitrate")
        private val DL_BITRATE = intPreferencesKey("download_bitrate")
        private val DL_CELLULAR = booleanPreferencesKey("download_over_cellular")

        /** Accepts "music.x.ts.net", "https://music.x.ts.net/" etc. Returns null if invalid. */
        fun normalizeServer(input: String): String? {
            var s = input.trim()
            if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) s = "https://$s"
            if (s.substringAfter("://").trimEnd('/').isBlank()) return null
            return s.trimEnd('/').toHttpUrlOrNull()?.toString()?.trimEnd('/')
        }

        fun createSession(serverUrl: String, username: String, password: String): Session {
            val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }.toHex()
            return Session(serverUrl, username.trim(), salt, token(password, salt))
        }

        /** Subsonic token: hex md5(password + salt). */
        fun token(password: String, salt: String): String =
            MessageDigest.getInstance("MD5").digest((password + salt).toByteArray()).toHex()

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
