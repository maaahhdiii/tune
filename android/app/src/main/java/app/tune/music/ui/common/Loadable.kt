package app.tune.music.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tune.music.data.api.SubsonicException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.SocketTimeoutException
import java.net.UnknownHostException

sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Error(val message: String) : Loadable<Nothing>
    data class Ready<T>(val data: T) : Loadable<T>
}

fun Throwable.userMessage(): String = when (this) {
    is UnknownHostException -> "Can't reach your server. Is Tailscale connected?"
    is SocketTimeoutException -> "Your server took too long to answer."
    is SubsonicException -> if (code == 40) "Wrong username or password." else message ?: "Server error"
    is javax.net.ssl.SSLException -> "Secure connection failed: ${message ?: "certificate problem"}"
    is retrofit2.HttpException -> serverDetail()?.takeIf { code() in DETAIL_CODES } ?: when (code()) {
        401 -> "Your sign-in was rejected. Sign in again."
        403 -> "Only an administrator of your server can do this."
        404 -> "Not found on your server."
        409 -> "That's already running."
        502 -> "A service behind your server failed (${message()})."
        429 -> "Too many requests. Wait a few minutes and try again."
        503 -> "This service isn't set up on your server yet."
        else -> "Server error ${code()}"
    }
    else -> message ?: "Something went wrong"
}

/** Codes whose server-written explanation is shown as is (it says what to fix, e.g. "That isn't a playlist link"). */
private val DETAIL_CODES = setOf(400, 404, 409, 413, 422, 503)

/** FastAPI's {"detail": "…"} text. Retrofit buffers error bodies, so peeking leaves it readable. */
private fun retrofit2.HttpException.serverDetail(): String? = runCatching {
    val text = response()?.errorBody()?.source()?.peek()?.readUtf8() ?: return null
    val detail = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject["detail"] as? JsonPrimitive
    detail?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 300 }
}.getOrNull()

/** ViewModel that loads one value and exposes it as [Loadable]. Call [load] from init. */
abstract class LoadViewModel<T> : ViewModel() {
    private val _state = MutableStateFlow<Loadable<T>>(Loadable.Loading)
    val state: StateFlow<Loadable<T>> = _state.asStateFlow()

    protected abstract suspend fun fetch(): T

    /** Replaces the loaded value in place (live updates), without showing a loading state. */
    protected fun updateReady(transform: (T) -> T) {
        val cur = _state.value
        if (cur is Loadable.Ready) _state.value = Loadable.Ready(transform(cur.data))
    }

    fun load() {
        viewModelScope.launch {
            if (_state.value !is Loadable.Ready) _state.value = Loadable.Loading
            _state.value = try {
                Loadable.Ready(fetch())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Error(e.userMessage())
            }
        }
    }
}
