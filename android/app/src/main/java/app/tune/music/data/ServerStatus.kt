package app.tune.music.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.tune.music.data.session.SessionManager
import app.tune.music.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the server can be reached. */
enum class Reach { OK, NO_INTERNET, SERVER_DOWN }

/**
 * Decides when the connection is slow, like Spotify's "Slow connection": the server takes long to answer
 * (the median of the last few answers over [SLOW_MS]), or the music has been stuck loading for [STALL_MS].
 * It clears after two quick answers in a row, or once nothing slow has happened for a minute. Times in ms.
 */
class SlowDetector {
    private val samples = ArrayDeque<Pair<Long, Long>>()     // (when, how long)
    private var quickInARow = 0
    private var stalledSince: Long? = null

    @Synchronized fun answer(now: Long, tookMs: Long) {
        samples.addLast(now to tookMs)
        while (samples.size > 6) samples.removeFirst()
        quickInARow = if (tookMs < QUICK_MS) quickInARow + 1 else 0
    }

    @Synchronized fun buffering(now: Long, on: Boolean) { stalledSince = if (on) stalledSince ?: now else null }

    @Synchronized fun isSlow(now: Long): Boolean {
        samples.removeAll { now - it.first > WINDOW_MS }
        val stalled = stalledSince?.let { now - it >= STALL_MS } ?: false
        val laggy = samples.size >= 3 && samples.map { it.second }.sorted()[samples.size / 2] >= SLOW_MS && quickInARow < 2
        return stalled || laggy
    }

    companion object {
        const val SLOW_MS = 2_500L
        const val QUICK_MS = 1_000L
        const val STALL_MS = 5_000L
        const val WINDOW_MS = 60_000L
    }
}

/**
 * Tracks whether the server can be reached. One failed request is not enough to say so (it may have been
 * slow, or the app stopped waiting for it): the server is asked directly, twice, before the app says it's
 * offline, and again every few seconds until it answers.
 */
@Singleton
class ServerStatus @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SessionManager,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _reach = MutableStateFlow(Reach.OK)
    val reach: StateFlow<Reach> = _reach.asStateFlow()
    val offline: StateFlow<Boolean> = reach.map { it != Reach.OK }.stateIn(scope, SharingStarted.Eagerly, false)

    private val detector = SlowDetector()
    private val _slow = MutableStateFlow(false)
    /** The connection works but is slow (shown as "Slow connection" under the tabs). */
    val slow: StateFlow<Boolean> = _slow.asStateFlow()

    init {
        scope.launch {
            while (true) { evaluate(); delay(2_000) }
        }
    }

    private fun evaluate() { _slow.value = detector.isSlow(System.currentTimeMillis()) }

    /** How long the server took to start answering an API request. */
    internal fun answered(tookMs: Long) { detector.answer(System.currentTimeMillis(), tookMs); evaluate() }

    /** Whether the music is waiting for data (while it should be playing). */
    fun buffering(on: Boolean) { detector.buffering(System.currentTimeMillis(), on) }

    private val probe = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    @Volatile private var checking: Job? = null

    /** The server answered a request. */
    internal fun reached() {
        if (_reach.value != Reach.OK) _reach.value = Reach.OK
    }

    /** A request failed: find out whether the server is really unreachable. */
    internal fun failed() {
        if (checking?.isActive == true) return
        checking = scope.launch { confirm() }
    }

    private suspend fun confirm() {
        repeat(2) {
            if (answers()) { reached(); return }
            delay(3_000)
        }
        while (true) {
            if (answers()) { reached(); return }
            _reach.value = if (deviceOnline()) Reach.SERVER_DOWN else Reach.NO_INTERNET
            delay(10_000)
        }
    }

    /** Any HTTP answer from the server (even an error) means it can be reached. */
    private suspend fun answers(): Boolean = withContext(Dispatchers.IO) {
        val url = sessions.pingUrl() ?: return@withContext true
        try {
            probe.newCall(Request.Builder().url(url).cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { true }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            true   // not a URL we can test: don't claim to be offline
        }
    }

    private fun deviceOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

private val READ_ONLY = setOf(
    "ping", "getAlbumList2", "getAlbum", "getArtist", "getArtists", "getPlaylists", "getPlaylist",
    "search3", "getStarred2", "getGenres", "getLyricsBySongId", "getUser",
)

private val MEDIA = setOf("stream", "download", "getCoverArt")

/** On network failure, read-only requests are answered from the HTTP cache. */
class OfflineFallbackInterceptor(private val status: ServerStatus) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val endpoint = request.url.pathSegments.lastOrNull().orEmpty()
        val started = System.nanoTime()
        return try {
            chain.proceed(request).also {
                status.reached()
                // only Navidrome's small API answers say how quick the connection is: songs and covers take long
                // anyway, and the Tune server sometimes waits for Spotify
                if (endpoint !in MEDIA && request.url.pathSegments.firstOrNull() == "rest") {
                    status.answered((System.nanoTime() - started) / 1_000_000)
                }
            }
        } catch (e: IOException) {
            // The app stopped waiting (left the screen, typed on in search): not a network problem.
            if (chain.call().isCanceled()) throw e
            status.failed()
            if (endpoint !in READ_ONLY) throw e
            val cached = chain.proceed(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build())
            if (cached.code == 504) { cached.close(); throw e }
            cached
        }
    }
}

/** Navidrome sends no-cache headers; store read-only answers anyway so they can be used offline. */
class CacheableResponseInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val endpoint = chain.request().url.pathSegments.lastOrNull().orEmpty()
        if (endpoint !in READ_ONLY) return response
        return response.newBuilder()
            .removeHeader("Pragma")
            .header("Cache-Control", "public, max-age=0")
            .build()
    }
}
