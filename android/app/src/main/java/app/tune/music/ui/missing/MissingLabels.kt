package app.tune.music.ui.missing

import androidx.compose.ui.graphics.Color
import app.tune.music.data.tune.MissingAlbum
import app.tune.music.data.tune.MissingSummary
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.ui.theme.TuneColors

private val Amber = Color(0xFFFFC862)
private val Red = Color(0xFFFF6B6B)

/** States a missing song moves through while it's being downloaded. */
val IN_PROGRESS_STATES = setOf("queued", "searching", "downloading", "scanning")

/** Label for a song's or album's state, as the server reports it. Only "in_library" is ever called playable. */
fun missingStateLabel(state: String): Pair<String, Color> = when (state) {
    "in_library" -> "In your library" to TuneColors.Accent
    "needs_review" -> "Needs your review" to Amber
    "searching" -> "Searching Soulseek / YouTube" to TuneColors.Text
    "downloading" -> "Downloading" to TuneColors.Text
    "imported" -> "Downloaded · not matched" to Amber
    "unavailable" -> "Not found" to TuneColors.TextMuted
    "failed" -> "Failed" to Red
    "missing", "not_checked" -> "Not downloaded" to TuneColors.TextFaint
    "queued" -> "Waiting to download" to TuneColors.TextMuted
    "scanning" -> "Downloaded · scanning" to TuneColors.Accent
    else -> state.replace('_', ' ') to TuneColors.TextMuted
}

/** Match confidence as shown next to a song: "99% · exact". Null when there is no match to describe. */
fun confidenceLabel(confidence: Double?, method: String?): String? {
    if (confidence == null || confidence <= 0.0) return null
    val how = when (method) {
        "isrc" -> "same ISRC"
        "musicbrainz" -> "same MusicBrainz recording"
        "exact" -> "exact title, artist and album"
        "normalized" -> "same title and artist"
        "fuzzy" -> "similar title"
        "user" -> "confirmed by you"
        null -> null
        else -> method
    }
    return listOfNotNull("${(confidence * 100).toInt()}%", how).joinToString(" · ")
}

/** Songs of the album that Download would get (missing ones not waiting for a match review), or 0. */
fun albumDownloadable(a: MissingAlbum): Int =
    if (a.album.isNullOrBlank()) 0
    else a.missing - (a.states["needs_review"] ?: 0) - IN_PROGRESS_STATES.sumOf { a.states[it] ?: 0 }

/** Summary line under the dashboard header. */
fun summaryLine(s: MissingSummary): String =
    "${s.matched} of ${s.tracks} songs are in your library · ${s.missing} missing"

fun inProgressCount(s: MissingSummary) = IN_PROGRESS_STATES.sumOf { s.states[it] ?: 0 }

/**
 * One line about a playlist's songs, with whether it describes a problem. Uses the server's exact reason
 * when Spotify refused the playlist; never claims songs the server doesn't have.
 */
fun playlistStatusLine(p: SpotifyPlaylist): Pair<String, Boolean> {
    val counts = "${p.matched}/${p.stored} in your library"
    return when (p.contentsStatus) {
        "forbidden", "not_found", "error" -> (p.contentsReason ?: "Spotify didn't share this playlist's songs") to true
        "unchecked" -> "Songs not read yet · run a sync" to true
        "empty" -> "No songs" to false
        "partial" -> "$counts · ${p.skipped} item(s) not importable" to false
        "file" -> "$counts · from a file" to false
        null -> if (p.contentsAvailable) counts to false else "Spotify didn't share this playlist's songs" to true
        else -> counts + when (p.source) { "file" -> " · from a file"; "link" -> " · added by link"; else -> "" } to false
    }
}

fun playlistSourceLabel(p: SpotifyPlaylist) = when (p.source) {
    "file" -> "Imported from a file"
    "link" -> "Added from a Spotify link"
    else -> "From Spotify"
}
