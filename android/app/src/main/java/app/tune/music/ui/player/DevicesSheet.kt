package app.tune.music.ui.player

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Tablet
import androidx.compose.material.icons.rounded.Web
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.mediarouter.app.SystemOutputSwitcherDialogController
import app.tune.music.connect.ConnectClient
import app.tune.music.connect.Device
import app.tune.music.connect.RemoteControl
import app.tune.music.player.PlayerController
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class DevicesViewModel @Inject constructor(
    private val connect: ConnectClient,
    remote: RemoteControl,
    val player: PlayerController,
) : ViewModel() {
    val devices = connect.devices
    val connected = connect.connected
    val target = remote.target
    val phoneName get() = connect.deviceName
    fun transferTo(id: String?) = connect.transferTo(id)
}

fun deviceIcon(kind: String?): ImageVector = when (kind) {
    "phone" -> Icons.Rounded.PhoneAndroid
    "tablet" -> Icons.Rounded.Tablet
    "web" -> Icons.Rounded.Web
    else -> Icons.Rounded.Computer
}

/** Spotify's Connect menu: where music plays now, and the other devices it can move to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet(onDismiss: () -> Unit, vm: DevicesViewModel = hiltViewModel()) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    val connected by vm.connected.collectAsStateWithLifecycle()
    val target by vm.target.collectAsStateWithLifecycle()
    val state by vm.player.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val current = target?.device

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            // where it plays now
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(TuneColors.Accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center) {
                    Icon(if (current == null) Icons.Rounded.PhoneAndroid else deviceIcon(current.kind), null,
                        tint = TuneColors.Accent, modifier = Modifier.size(26.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Current device", fontSize = 12.sp, color = TuneColors.TextMuted)
                    Text(current?.name ?: "This phone", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TuneColors.Accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            state.remoteVolume?.let { v -> RemoteVolume(v) { vm.player.setRemoteVolume(it) } }

            Text("Select a device", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 6.dp))
            if (current != null) DeviceRow(Icons.Rounded.PhoneAndroid, "This phone", vm.phoneName) { vm.transferTo(null); onDismiss() }
            devices.filter { it.id != current?.id }.forEach { d ->
                DeviceRow(deviceIcon(d.kind), d.name, deviceLine(d)) { vm.transferTo(d.id); onDismiss() }
            }
            if (devices.isEmpty()) {
                Text(
                    if (connected) "No other devices. Open Tune on your computer, signed in as you, and it appears here."
                    else "Connecting to your server…",
                    fontSize = 14.sp, color = TuneColors.TextMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            }
            if (current == null) {
                DeviceRow(Icons.Rounded.Bluetooth, "Bluetooth and speakers", "Play this phone's sound elsewhere") {
                    if (!SystemOutputSwitcherDialogController.showDialog(context)) {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                }
            }
        }
    }
}

private fun deviceLine(d: Device): String {
    val s = d.state
    val song = s.song ?: return "Tune " + if (d.kind == "phone") "on a phone" else "on a computer"
    return (if (s.isPlaying) "Playing " else "Paused · ") + song.title + (song.artist?.let { " · $it" } ?: "")
}

@Composable
private fun DeviceRow(icon: ImageVector, name: String, line: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TuneColors.Text, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 16.sp, color = TuneColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) Text(line, fontSize = 13.sp, color = TuneColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The volume of the computer the phone controls. */
@Composable
fun RemoteVolume(volume: Double, modifier: Modifier = Modifier, onChange: (Double) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var value by remember { mutableFloatStateOf(volume.toFloat()) }
    if (!dragging) value = volume.toFloat()
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.VolumeDown, null, tint = TuneColors.TextMuted)
        Slider(value, { dragging = true; value = it }, onValueChangeFinished = { dragging = false; onChange(value.toDouble()) },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = TuneColors.Text.copy(alpha = 0.25f)))
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = TuneColors.TextMuted)
    }
}

/** The Connect button: green while the phone controls another device. */
@Composable
fun DevicesButton(remoteKind: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onClick, modifier = modifier) {
        Icon(if (remoteKind == null) Icons.Rounded.Devices else deviceIcon(remoteKind), "Connect to a device",
            tint = if (remoteKind == null) TuneColors.Text.copy(alpha = 0.8f) else TuneColors.Accent)
    }
}

/** Spotify's green line on the player while music plays on another device. */
@Composable
fun PlayingOnLine(name: String, kind: String?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(deviceIcon(kind), null, tint = TuneColors.Accent, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TuneColors.Accent, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}
