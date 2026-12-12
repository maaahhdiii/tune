package app.tune.music.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.tune.music.player.PlaybackPrefs
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import app.tune.music.ui.theme.TuneColors

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PlaybackPrefsEntryPoint {
    fun playbackPrefs(): PlaybackPrefs
    fun hiddenSongs(): app.tune.music.data.library.HiddenSongs
}

/** The ids of the songs you hid, for dimming rows anywhere. */
@Composable
fun rememberHiddenSongs(): Set<String> {
    val context = LocalContext.current.applicationContext
    val store = remember { EntryPointAccessors.fromApplication(context, PlaybackPrefsEntryPoint::class.java).hiddenSongs() }
    val ids by store.ids.collectAsState()
    return ids
}

/** The round picture at the top left of Home, Search and Your Library: opens profile and settings.
 *  A private session shows as a small lock on it, like Spotify. */
@Composable
fun ProfileAvatar(username: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { EntryPointAccessors.fromApplication(context, PlaybackPrefsEntryPoint::class.java).playbackPrefs() }
    val settings by prefs.state.collectAsState()
    Box(modifier.size(32.dp)) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(TuneColors.Accent)
            .clickable(onClickLabel = "Profile and settings", role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Text(username.take(1).uppercase().ifEmpty { "♪" }, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Black)
        }
        if (settings.privateSession) {
            Box(Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp).size(15.dp).clip(CircleShape)
                .background(Color(0xFF1E3264)).semantics { contentDescription = "Private session" },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Lock, null, tint = Color.White, modifier = Modifier.size(9.dp))
            }
        }
    }
}

/** A page's big title next to the avatar ("Search", "Your Library"). */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TuneColors.Text, modifier = modifier)
}

/** Spotify's filter pill: grey, or accent with black text when on. */
@Composable
fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.height(32.dp).clip(RoundedCornerShape(50))
        .background(if (selected) TuneColors.Accent else TuneColors.SurfaceHighest)
        .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(label, fontSize = 13.sp, color = if (selected) Color.Black else TuneColors.Text)
    }
}
