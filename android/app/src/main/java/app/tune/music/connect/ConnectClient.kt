package app.tune.music.connect

import android.content.Context
import android.os.Build
import androidx.media3.common.Player
import app.tune.music.data.session.AuthState
import app.tune.music.data.session.SessionManager
import app.tune.music.data.session.TuneAuth
import app.tune.music.di.ApplicationScope
import app.tune.music.player.PlayerController
import app.tune.music.player.PlayerState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * This phone's side of Tune Connect: keeps a WebSocket to the server while signed in, reports what the phone
 * plays, runs commands other devices send, and lets the phone take over or control the others.
 */
@Singleton
class ConnectClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SessionManager,
    private val auth: TuneAuth,
    private val player: PlayerController,
    private val remote: RemoteControl,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false; coerceInputValues = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    val deviceId: String = context.getSharedPreferences("connect", Context.MODE_PRIVATE).let { p ->
        p.getString("id", null) ?: ("android-" + ByteArray(9).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }).also { p.edit().putString("id", it).apply() }
    }
    val deviceName: String = run {
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
    }.ifBlank { "Phone" }

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    /** The other connected Tune apps of this user. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile private var socket: WebSocket? = null
    private var job: Job? = null

    /** Devices that were playing at the last update, to notice one starting. */
    private var playingBefore = emptySet<String>()

    fun start() {
        if (job != null) return
        remote.sender = { id, cmd -> sendCommand(id, cmd) }
        job = scope.launch {
            launch { publishLocalState() }
            sessions.state.collectLatest { st ->
                if (st !is AuthState.LoggedIn) { disconnect(); return@collectLatest }
                var backoff = 2_000L
                while (isActive) {
                    val closed = Channel<Unit>(1)
                    val ok = runCatching { open(closed) }.isSuccess
                    if (ok) {
                        closed.receive()          // until the socket ends
                        if (_connected.value.not()) backoff = (backoff * 2).coerceAtMost(30_000) else backoff = 2_000
                    } else {
                        backoff = (backoff * 2).coerceAtMost(30_000)
                    }
                    _connected.value = false
                    _devices.value = emptyList()
                    dropTargetIfGone()
                    delay(backoff)
                }
            }
        }
    }

    private suspend fun open(closed: Channel<Unit>) {
        val session = sessions.active ?: error("not signed in")
        val token = withContext(Dispatchers.IO) { auth.accessToken(session) }
        val url = session.serverUrl.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("sync").addPathSegment("connect").addPathSegment("ws")
            .addQueryParameter("id", deviceId).addQueryParameter("name", deviceName).addQueryParameter("kind", "phone")
            .build().toString().replaceFirst("http", "ws")
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _connected.value = true
                sendState(player.localState.value)
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = ended(webSocket, code)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // a refused sign-in: get a new token before the next try
                if (response?.code == 403 || response?.code == 401) runCatching { auth.afterUnauthorized(session, token) }
                ended(webSocket, response?.code ?: 0)
            }

            private fun ended(webSocket: WebSocket, code: Int) {
                if (socket === webSocket) socket = null
                if (code == 4401) runCatching { auth.afterUnauthorized(session, token) }
                closed.trySend(Unit)
            }
        })
    }

    private fun disconnect() {
        socket?.close(1000, "Signed out")
        socket = null
        _connected.value = false
        _devices.value = emptyList()
        remote.setTarget(null)
    }

    private fun handle(text: String) {
        val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (msg["t"]?.jsonPrimitive?.contentOrNull) {
            "devices" -> {
                val all = runCatching { json.decodeFromJsonElement(DevicesMessage.serializer(), msg) }.getOrNull() ?: return
                val others = all.devices.filter { it.id != deviceId }
                _devices.value = others
                onDevices(others)
            }
            "cmd" -> {
                val cmd = msg["cmd"] as? JsonObject ?: return
                runCatching { json.decodeFromJsonElement(Command.serializer(), cmd) }.getOrNull()?.let { c ->
                    scope.launch(Dispatchers.Main) {
                        // another device took over or controls this phone: the phone's controls act here again
                        if (c.action == "load") remote.setTarget(null)
                        player.execute(c)
                    }
                }
            }
            "error" -> msg["message"]?.jsonPrimitive?.contentOrNull?.let { player.messages.tryEmit(it) }
        }
    }

    /** Keeps the controlled device's state current, and follows a device that starts playing. */
    private fun onDevices(others: List<Device>) {
        val now = System.currentTimeMillis()
        val target = remote.target.value
        val playing = others.filter { it.state.isPlaying && it.state.song != null }.map { it.id }.toSet()
        if (target != null) {
            val fresh = others.firstOrNull { it.id == target.device.id }
            remote.setTarget(fresh?.let { RemoteTarget(it, now) })
        } else if (!player.localState.value.isPlaying) {
            // like Spotify: when another of your devices starts playing, the phone shows it and controls it
            val started = others.firstOrNull { it.id in playing && it.id !in playingBefore }
            if (started != null) remote.setTarget(RemoteTarget(started, now))
        }
        playingBefore = playing
    }

    private fun dropTargetIfGone() {
        if (remote.target.value != null) remote.setTarget(null)
        playingBefore = emptySet()
    }

    // ---------- reporting this phone's playback ----------

    private suspend fun publishLocalState() {
        // send when something other than the progress changes, and every 15 s while playing (to resync position)
        player.localState
            .map { it.copy(positionMs = 0, isBuffering = false, sleepAt = null) to it }
            .distinctUntilChanged { a, b -> a.first == b.first }
            .collectLatest { (_, st) ->
                sendState(st)
                while (st.isPlaying) {
                    delay(15_000)
                    sendState(player.localState.value)
                }
            }
    }

    private fun sendState(st: PlayerState) {
        val ws = socket ?: return
        val state = if (st.current == null) DeviceState() else DeviceState(
            song = st.current, isPlaying = st.isPlaying, positionMs = st.positionMs, durationMs = st.durationMs,
            shuffle = st.shuffle, repeat = repeatName(st.repeatMode), contextName = st.contextName, contextId = st.contextId,
            queue = st.upNext.take(MAX_QUEUE).map { it.song },
        )
        val body = buildJsonObject {
            put("t", "state")
            put("state", json.encodeToJsonElement(DeviceState.serializer(), state))
        }
        ws.send(body.toString())
    }

    private fun sendCommand(to: String, cmd: Command): Boolean {
        val ws = socket ?: return false
        val body = buildJsonObject {
            put("t", "cmd"); put("to", to)
            put("cmd", json.encodeToJsonElement(Command.serializer(), cmd))
        }
        return ws.send(body.toString())
    }

    // ---------- moving playback between devices ----------

    /**
     * Moves playback to [deviceId] (null = this phone), like picking a device in Spotify's Connect menu: what plays
     * now, wherever it is, continues there from the same moment, and the device it left pauses.
     */
    fun transferTo(deviceId: String?) {
        val target = remote.target.value
        val now = System.currentTimeMillis()
        // what plays now, and where
        val sourceId = target?.device?.id
        val source: DeviceState? = if (target != null) {
            val st = target.device.state
            st.copy(positionMs = if (st.isPlaying) st.positionMs + (now - target.receivedAt) else st.positionMs)
        } else player.localState.value.let { s ->
            s.current?.let {
                DeviceState(song = it, isPlaying = s.isPlaying, positionMs = s.positionMs, durationMs = s.durationMs,
                    contextName = s.contextName, contextId = s.contextId, queue = s.upNext.take(MAX_QUEUE).map { e -> e.song })
            }
        }
        if (deviceId == sourceId) return
        val songs = source?.song?.let { listOf(it) + source.queue }

        if (deviceId == null) {
            // to this phone
            remote.setTarget(null)
            if (songs != null && sourceId != null) {
                player.playLocal(songs, 0, contextName = source.contextName, contextId = source.contextId,
                    startPositionMs = source.positionMs, autoPlay = true)
                sendCommand(sourceId, Command("pause"))
            }
            return
        }
        val dest = _devices.value.firstOrNull { it.id == deviceId } ?: return
        if (songs != null) {
            sendCommand(deviceId, Command("load", songs = songs, index = 0, positionMs = source.positionMs, play = true,
                contextName = source.contextName, contextId = source.contextId))
            if (sourceId == null) player.pauseLocal() else sendCommand(sourceId, Command("pause"))
        }
        remote.setTarget(RemoteTarget(dest, now))
    }

    private fun repeatName(mode: Int) = when (mode) { Player.REPEAT_MODE_ALL -> "all"; Player.REPEAT_MODE_ONE -> "one"; else -> "off" }

    @kotlinx.serialization.Serializable
    private data class DevicesMessage(val you: String = "", val devices: List<Device> = emptyList())

    companion object {
        private const val MAX_QUEUE = 99
    }
}
