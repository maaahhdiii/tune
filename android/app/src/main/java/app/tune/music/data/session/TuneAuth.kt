package app.tune.music.data.session

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** POST /sync/auth/token and /sync/auth/refresh answer with this. */
@Serializable
data class TokenResponse(
    val accessToken: String,
    val expiresIn: Long = 900,
    val refreshToken: String,
    val username: String = "",
    val admin: Boolean = false,
)

/** The Tune server session of one Navidrome user on one server. */
data class TuneTokens(
    val server: String,
    val username: String,
    val access: String,
    val accessExpiresAt: Long,
    val refresh: String,
    val admin: Boolean,
)

/** What to do before a request, given the stored tokens (pure, so it can be unit tested). */
enum class TokenStep { USE, REFRESH, ISSUE }

object TokenPolicy {
    /** Refresh this long before the access token expires, so a request never races its expiry. */
    const val EARLY_MS = 60_000L

    fun step(tokens: TuneTokens?, session: Session, nowMs: Long): TokenStep = when {
        tokens == null || tokens.server != session.serverUrl || tokens.username != session.username -> TokenStep.ISSUE
        nowMs >= tokens.accessExpiresAt - EARLY_MS -> TokenStep.REFRESH
        else -> TokenStep.USE
    }

    fun tokensFrom(r: TokenResponse, session: Session, nowMs: Long) = TuneTokens(
        server = session.serverUrl, username = session.username, access = r.accessToken,
        accessExpiresAt = nowMs + r.expiresIn * 1000, refresh = r.refreshToken, admin = r.admin,
    )

    /** Requests to the Tune server (sync-api) use bearer tokens; everything else is Navidrome's Subsonic API. */
    fun isTuneServerPath(segments: List<String>) = segments.firstOrNull { it.isNotEmpty() } == "sync"
}

class TuneAuthException(message: String, val code: Int = 0) : IOException(message)

/**
 * Bearer-token sign-in to the Tune server.
 *
 * The Subsonic token (md5 of password + salt, never the password) is exchanged once for a 15-minute access
 * token and a rotating refresh token; Subsonic credentials then stay out of every sync-api URL. Tokens live
 * in app-private storage. All methods block and must run off the main thread (OkHttp interceptors do).
 */
@Singleton
class TuneAuth @Inject constructor(@ApplicationContext context: Context, private val json: Json) {
    private val prefs = context.getSharedPreferences("tune_auth", Context.MODE_PRIVATE)
    private val lock = Any()
    // Its own client: no interceptors, so token calls never recurse into the auth interceptor.
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    @Volatile private var tokens: TuneTokens? = load()

    private val _admin = MutableStateFlow(tokens?.admin)
    /** Whether the signed-in user is a Navidrome administrator (null until the server has said so). */
    val admin: StateFlow<Boolean?> = _admin.asStateFlow()

    /** A valid access token for [session]: the stored one, refreshed or newly issued. */
    fun accessToken(session: Session): String = synchronized(lock) {
        val now = System.currentTimeMillis()
        when (TokenPolicy.step(tokens, session, now)) {
            TokenStep.USE -> tokens!!.access
            TokenStep.REFRESH -> (runCatching { refresh(session) }.getOrNull() ?: issue(session)).access
            TokenStep.ISSUE -> issue(session).access
        }
    }

    /** Called after a 401 for [rejected]: get a new token unless another request already did. */
    fun afterUnauthorized(session: Session, rejected: String): String = synchronized(lock) {
        val current = tokens
        if (current != null && current.access != rejected && TokenPolicy.step(current, session, System.currentTimeMillis()) == TokenStep.USE) {
            return current.access
        }
        (runCatching { refresh(session) }.getOrNull() ?: issue(session)).access
    }

    /** Ends the server session (best effort) and forgets the tokens. */
    fun signOut(serverUrl: String?) {
        val t = synchronized(lock) { tokens.also { save(null) } } ?: return
        if (serverUrl == null || t.server != serverUrl) return
        runCatching {
            http.newCall(Request.Builder().url("${t.server}/sync/auth/logout").header("Authorization", "Bearer ${t.access}")
                .post(ByteArray(0).toRequestBody()).build()).execute().close()
        }
    }

    private fun issue(session: Session): TuneTokens {
        val body = buildJsonObject {
            put("username", session.username); put("token", session.token); put("salt", session.salt)
        }
        return exchange(session, "auth/token", body.toString())
    }

    private fun refresh(session: Session): TuneTokens {
        val t = tokens ?: throw TuneAuthException("No session to refresh")
        val body = buildJsonObject { put("refreshToken", t.refresh) }
        return exchange(session, "auth/refresh", body.toString())
    }

    private fun exchange(session: Session, path: String, body: String): TuneTokens {
        val req = Request.Builder().url("${session.serverUrl}/sync/$path")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (path == "auth/refresh") save(null)          // rotated away or revoked: sign in again
                throw TuneAuthException(
                    when (resp.code) {
                        401 -> "The Tune server did not accept your sign-in"
                        429 -> "Too many sign-in attempts. Try again in a few minutes"
                        else -> "Tune server sign-in failed (${resp.code})"
                    }, resp.code)
            }
            val r = json.decodeFromString(TokenResponse.serializer(), resp.body!!.string())
            return TokenPolicy.tokensFrom(r, session, System.currentTimeMillis()).also { save(it) }
        }
    }

    private fun save(t: TuneTokens?) {
        tokens = t
        _admin.value = t?.admin
        prefs.edit().apply {
            if (t == null) clear()
            else putString("server", t.server).putString("user", t.username).putString("access", t.access)
                .putLong("expires", t.accessExpiresAt).putString("refresh", t.refresh).putBoolean("admin", t.admin)
        }.apply()
    }

    private fun load(): TuneTokens? {
        return TuneTokens(
            server = prefs.getString("server", null) ?: return null,
            username = prefs.getString("user", null) ?: return null,
            access = prefs.getString("access", null) ?: return null,
            accessExpiresAt = prefs.getLong("expires", 0),
            refresh = prefs.getString("refresh", null) ?: return null,
            admin = prefs.getBoolean("admin", false),
        )
    }
}
