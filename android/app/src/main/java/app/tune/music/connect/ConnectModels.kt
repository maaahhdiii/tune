package app.tune.music.connect

import app.tune.music.data.api.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

/*
 * Tune Connect (see sync-api/app/connect.py): every Tune app reports what it plays and can control the
 * others. These shapes are shared with the desktop app, so field names are part of the protocol.
 */

/** What a device is playing. An empty object (song == null) means nothing is loaded. */
@Serializable
data class DeviceState(
    val song: Song? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    /** "off" | "all" | "one" */
    val repeat: String = "off",
    /** 0..1 on devices whose volume can be set from elsewhere (computers); null on phones */
    val volume: Double? = null,
    val contextName: String? = null,
    val contextId: String? = null,
    /** what plays after [song], in order */
    val queue: List<Song> = emptyList(),
)

@Serializable
data class Device(
    val id: String,
    val name: String = "",
    /** "phone" | "computer" | "tablet" | "web" */
    val kind: String = "computer",
    val state: DeviceState = DeviceState(),
)

/** A command to another device. [action] says which fields matter. */
@Serializable
data class Command(
    /** play, pause, toggle, next, previous, seek, volume, shuffle, repeat, skipTo, load, playNext, addToQueue, remove, clearQueue */
    val action: String,
    val positionMs: Long? = null,
    val volume: Double? = null,
    val on: Boolean? = null,
    val mode: String? = null,
    /** skipTo/remove: position in the device's queue (0 = the song after the current one) */
    val index: Int? = null,
    /** load: the songs to play, starting at [index]; playNext/addToQueue: the songs to add */
    val songs: List<Song>? = null,
    val play: Boolean? = null,
    val shuffle: Boolean? = null,
    val contextName: String? = null,
    val contextId: String? = null,
)

/** A device we control, with when its state arrived (to move its progress bar forward between updates). */
data class RemoteTarget(val device: Device, val receivedAt: Long)

/**
 * The link between the player and Tune Connect, without depending on either: [PlayerController] sends its
 * commands to [target] when one is set, and [ConnectClient] fills [target] and does the sending.
 */
@Singleton
class RemoteControl @Inject constructor() {
    private val _target = MutableStateFlow<RemoteTarget?>(null)
    /** The device the phone's controls act on; null = this phone. */
    val target: StateFlow<RemoteTarget?> = _target.asStateFlow()

    @Volatile var sender: ((deviceId: String, cmd: Command) -> Boolean)? = null

    fun setTarget(t: RemoteTarget?) { _target.value = t }

    /** Sends [cmd] to the controlled device; false when there is none (the caller plays locally). */
    fun send(cmd: Command): Boolean {
        val t = _target.value ?: return false
        return sender?.invoke(t.device.id, cmd) ?: false
    }
}
