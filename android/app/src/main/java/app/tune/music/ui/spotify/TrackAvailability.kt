package app.tune.music.ui.spotify

import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tune.music.data.session.TuneAuth
import app.tune.music.data.tune.MatchCandidate
import app.tune.music.data.tune.SpotifyTrack
import app.tune.music.data.tune.TuneServerRepository
import app.tune.music.player.PlayerController
import app.tune.music.ui.common.CoverImage
import app.tune.music.ui.common.RemoteImage
import app.tune.music.ui.common.formatDuration
import app.tune.music.ui.common.userMessage
import app.tune.music.ui.theme.TuneColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private val Amber = Color(0xFFFFC862)
private val Red = Color(0xFFFF6B6B)

/** True only when the song's audio exists on the server (matched to a Navidrome song). */
val SpotifyTrack.canPlay: Boolean get() = playable && local != null

/** The track's state, from the server's `state`, falling back to the match status of older servers. */
fun SpotifyTrack.availabilityState(): String = state ?: when {
    canPlay -> "in_library"
    status == "ambiguous" -> "needs_review"
    else -> "missing"
}

data class Availability(val label: String, val color: Color, val icon: ImageVector?)

/** How a track's availability is shown. Nothing but "in_library" is ever presented as playable. */
fun availability(t: SpotifyTrack): Availability = when (t.availabilityState()) {
    "in_library" -> if (t.canPlay) Availability("", TuneColors.TextMuted, null)
                    else Availability("Not on the server", TuneColors.TextFaint, Icons.Rounded.Block)
    "needs_review" -> Availability("Review", Amber, Icons.Rounded.HelpOutline)
    "queued" -> Availability("Queued", TuneColors.TextMuted, Icons.Rounded.HourglassTop)
    "searching" -> Availability("Searching", TuneColors.TextMuted, Icons.Rounded.Search)
    "downloading" -> Availability("Downloading" + (t.progress?.let { " ${(it * 100).toInt()}%" } ?: ""), TuneColors.Accent, Icons.Rounded.CloudDownload)
    "scanning" -> Availability("Scanning", TuneColors.Accent, Icons.Rounded.HourglassTop)
    "imported" -> Availability("Downloaded, not matched", Amber, Icons.Rounded.HelpOutline)
    "unavailable" -> Availability("Not found", TuneColors.TextFaint, Icons.Rounded.Block)
    "failed" -> Availability("Failed", Red, Icons.Rounded.ErrorOutline)
    else -> Availability("Not downloaded", TuneColors.TextFaint, Icons.Rounded.CloudDownload)
}

/** What the status sheet explains when the server gave no detail. */
fun availabilityExplanation(t: SpotifyTrack): String = t.detail ?: when (t.availabilityState()) {
    "in_library" -> "This song is on your server."
    "needs_review" -> "A similar song is on your server. Confirm whether it's the same recording."
    "missing", "not_checked" -> "Not on your server yet. Download gets it from Soulseek, or YouTube if Soulseek doesn't have it."
    "scanning" -> "Downloaded. Waiting for the server to scan the file; it plays as soon as it's found."
    "unavailable" -> "Neither Soulseek nor YouTube had this song. Try again later, or paste a YouTube link from Downloads."
    else -> "Tune is downloading this song."
}

/** States where Download starts (or restarts) getting the song. */
private val DOWNLOADABLE = setOf("missing", "not_checked", "unavailable", "failed", "imported")

fun canDownload(t: SpotifyTrack): Boolean = t.availabilityState() in DOWNLOADABLE

/** A finished download that didn't work out: retry the same job (all sources again). */
fun canRetry(t: SpotifyTrack): Boolean = t.songJobId != null && t.availabilityState() in setOf("failed", "unavailable", "imported")

/** One song of a Spotify playlist, album or list, with its availability. Unplayable songs are dimmed. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TrackRow(t: SpotifyTrack, number: Int?, isCurrent: Boolean, showCover: Boolean = true, downloaded: Boolean = false,
             onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val a = availability(t)
    val playable = t.canPlay
    val isHidden = t.local?.id?.let { it in app.tune.music.ui.common.rememberHiddenSongs() } == true
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .padding(horizontal = 16.dp, vertical = 6.dp).then(if (isHidden) Modifier.alpha(0.45f) else Modifier)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (number != null && isCurrent) androidx.compose.foundation.layout.Box(Modifier.width(30.dp)) { app.tune.music.ui.common.PlayingBars() }
            else if (number != null) Text("$number", style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextFaint,
                modifier = Modifier.width(30.dp))
            if (showCover) {
                if (playable && t.local?.coverArt != null) CoverImage(t.local.coverArt, Modifier.size(48.dp), sizePx = 120)
                else RemoteImage(t.image, Modifier.size(48.dp))
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when { isCurrent -> TuneColors.Accent; playable -> TuneColors.Text; else -> TuneColors.TextFaint })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isCurrent && number == null) { app.tune.music.ui.common.PlayingBars(size = 12.dp); Spacer(Modifier.width(6.dp)) }
                    if (downloaded) { Icon(Icons.Rounded.DownloadForOffline, "Downloaded", tint = TuneColors.Accent, modifier = Modifier.size(13.dp)); Spacer(Modifier.width(4.dp)) }
                    if (t.liked) { Icon(Icons.Rounded.Favorite, "Liked", tint = TuneColors.Accent, modifier = Modifier.size(12.dp)); Spacer(Modifier.width(4.dp)) }
                    a.icon?.let { Icon(it, null, tint = a.color, modifier = Modifier.size(13.dp)); Spacer(Modifier.width(4.dp)) }
                    Text((if (a.label.isEmpty()) t.artistLine else "${a.label} · ${t.artistLine}") + if (isHidden) " · Hidden" else "", style = MaterialTheme.typography.bodySmall,
                        color = if (a.label.isEmpty()) TuneColors.TextMuted else a.color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(formatDuration(t.local?.duration ?: t.durationMs?.let { it / 1000 }), style = MaterialTheme.typography.bodySmall,
                color = if (playable) TuneColors.TextMuted else TuneColors.TextFaint)
        }
        t.progress?.takeIf { t.availabilityState() == "downloading" }?.let { p ->
            LinearProgressIndicator(progress = { p.toFloat() }, color = TuneColors.Accent, trackColor = TuneColors.SurfaceHighest,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp))
        }
    }
}

/** Downloads, retries and match decisions from any screen. Results are announced as player messages. */
@HiltViewModel
class TrackActionsViewModel @Inject constructor(
    private val server: TuneServerRepository,
    private val player: PlayerController,
    tuneAuth: TuneAuth,
) : ViewModel() {
    val admin: StateFlow<Boolean?> = tuneAuth.admin
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun run(onDone: () -> Unit, block: suspend () -> String) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try { player.messages.tryEmit(block()) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { player.messages.tryEmit(e.userMessage()) }
            _busy.value = false
            onDone()
        }
    }

    /** kind: track | album | artist | playlist | liked, with a Spotify id (anything on Spotify). */
    fun download(kind: String, id: String?, onDone: () -> Unit = {}) = run(onDone) {
        val r = server.requestSongs(kind, id)
        when {
            r.queued == 1 && kind == "track" -> "Downloading. It plays here as soon as it's saved."
            r.queued > 0 -> "Downloading ${r.queued} song${if (r.queued == 1) "" else "s"}"
            r.alreadyQueued > 0 -> "Already downloading"
            else -> r.note ?: "Nothing to download: those songs are playable already"
        }
    }

    fun retry(songJobId: Int, onDone: () -> Unit = {}) = run(onDone) { server.retrySong(songJobId); "Trying again" }
    fun approve(t: SpotifyTrack, c: MatchCandidate, onDone: () -> Unit = {}) =
        run(onDone) { server.approve(t.spotifyId, c.songId); "Marked as the same song. Updating…" }
    fun reject(t: SpotifyTrack, c: MatchCandidate, onDone: () -> Unit = {}) =
        run(onDone) { server.reject(t.spotifyId, c.songId); "Got it: not the same song" }
}

/** Explains why a song can't play and offers what can actually be done about it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackStatusSheet(
    t: SpotifyTrack, actions: TrackActionsViewModel, onDismiss: () -> Unit, onChanged: () -> Unit,
    onAlbum: ((String) -> Unit)?, onArtist: ((String) -> Unit)?,
) {
    val admin by actions.admin.collectAsStateWithLifecycle()
    val busy by actions.busy.collectAsStateWithLifecycle()
    val a = availability(t)
    val done = { onDismiss(); onChanged() }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = TuneColors.SurfaceHigh) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(t.image, Modifier.size(56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(t.artistLine, t.album).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = TuneColors.TextMuted, maxLines = 2)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                a.icon?.let { Icon(it, null, tint = a.color, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                Text(a.label.ifEmpty { "On your server" }, style = MaterialTheme.typography.titleSmall, color = a.color)
            }
            Text(availabilityExplanation(t), style = MaterialTheme.typography.bodyMedium, color = TuneColors.TextMuted,
                modifier = Modifier.padding(top = 4.dp))
            t.progress?.takeIf { t.availabilityState() == "downloading" }?.let { p ->
                LinearProgressIndicator(progress = { p.toFloat() }, color = TuneColors.Accent, trackColor = TuneColors.SurfaceHighest,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            if (t.availabilityState() == "needs_review") t.candidates.forEach { c ->
                Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(TuneColors.SurfaceHighest).padding(12.dp)) {
                    Text("On your server: ${c.title ?: "?"}", style = MaterialTheme.typography.bodyMedium)
                    Text(listOfNotNull(c.artist, c.album, "${(c.score * 100).toInt()}% similar").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = TuneColors.TextMuted)
                    if (admin == true) Row {
                        TextButton(onClick = { actions.reject(t, c, done) }, enabled = !busy) { Text("Different song", color = TuneColors.TextMuted) }
                        TextButton(onClick = { actions.approve(t, c, done) }, enabled = !busy) { Text("Same song") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (admin == true && canRetry(t)) {
                OutlinedButton(onClick = { actions.retry(t.songJobId!!, done) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Try again")
                }
            } else if (admin == true && canDownload(t)) {
                Button(onClick = { actions.download("track", t.spotifyId, done) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = TuneColors.Accent, contentColor = TuneColors.Background)) {
                    Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Download")
                }
            }
            if (admin == true && t.spotifyAlbumId != null && t.availabilityState() != "in_library") {
                OutlinedButton(onClick = { actions.download("album", t.spotifyAlbumId, done) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Album, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text("Download the whole album", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onAlbum != null && t.spotifyAlbumId != null) SheetLink(Icons.Rounded.Album, "Go to album") { onDismiss(); onAlbum(t.spotifyAlbumId) }
            if (onArtist != null && t.artistIds.isNotEmpty()) SheetLink(Icons.Rounded.Person, "Go to artist") { onDismiss(); onArtist(t.artistIds.first()) }
        }
    }
}

@Composable
private fun SheetLink(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TuneColors.TextMuted); Spacer(Modifier.width(16.dp)); Text(label)
    }
}
