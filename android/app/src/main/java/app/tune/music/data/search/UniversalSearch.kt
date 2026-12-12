package app.tune.music.data.search

import app.tune.music.data.api.Song
import app.tune.music.data.tune.LibrarySearch
import app.tune.music.data.tune.SpotifyAlbum
import app.tune.music.data.tune.SpotifyArtist
import app.tune.music.data.tune.SpotifyPlaylist
import app.tune.music.data.tune.SpotifyTrack
import java.text.Normalizer

/** Accent-, case- and punctuation-insensitive text, the same folding the server uses. */
object TextFold {
    private val marks = Regex("\\p{M}+")

    fun fold(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val stripped = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
        val sb = StringBuilder(stripped.length)
        var space = true
        for (ch in stripped.lowercase().replace("&", " and ")) {
            if (ch.isLetterOrDigit()) { sb.append(ch); space = false }
            else if (!space) { sb.append(' '); space = true }
        }
        return sb.toString().trim()
    }

    fun words(query: String): List<String> = fold(query).split(' ').filter { it.isNotEmpty() }

    /** True when every word of [query] appears in [text] (in any order, as a substring). */
    fun matches(text: String?, query: String): Boolean {
        val f = fold(text)
        val w = words(query)
        return w.isNotEmpty() && w.all { it in f }
    }

    /**
     * Ranges of [text] (original indexes) that match a word of [query], ignoring accents and case,
     * for highlighting. Overlapping ranges are merged.
     */
    fun highlights(text: String, query: String): List<IntRange> {
        val w = words(query)
        if (w.isEmpty() || text.isEmpty()) return emptyList()
        // fold char by char, remembering which original index each folded char came from
        val folded = StringBuilder()
        val origin = ArrayList<Int>()
        text.forEachIndexed { i, ch ->
            val base = marks.replace(Normalizer.normalize(ch.toString(), Normalizer.Form.NFD), "").lowercase()
            for (c in base) {
                folded.append(if (c.isLetterOrDigit()) c else ' ')
                origin.add(i)
            }
        }
        val f = folded.toString()
        val ranges = mutableListOf<IntRange>()
        for (word in w) {
            var from = 0
            while (true) {
                val at = f.indexOf(word, from)
                if (at < 0) break
                ranges += origin[at]..origin[at + word.length - 1]
                from = at + word.length
            }
        }
        return ranges.sortedBy { it.first }.fold(mutableListOf()) { acc, r ->
            val last = acc.lastOrNull()
            if (last != null && r.first <= last.last + 1) acc[acc.size - 1] = last.first..maxOf(last.last, r.last) else acc += r
            acc
        }
    }
}

/**
 * Search results the Spotify way: the whole Spotify catalog in Spotify's order, each song once.
 * Songs you have play right away; the others can be downloaded.
 */
data class MergedSearch(
    val query: String,
    val tracks: List<SpotifyTrack> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    /** People's public playlists named like the query (open with nav.spotifyPlaylist). */
    val playlists: List<SpotifyPlaylist> = emptyList(),
    /** Spotify's best match: an artist named like the query, else the first song. */
    val topArtist: SpotifyArtist? = null,
    val topTrack: SpotifyTrack? = null,
    /** False when Spotify couldn't be searched and these are only songs you have. */
    val catalog: Boolean = false,
    /** Offset of the next page of songs, null at the end. */
    val next: Int? = null,
) {
    val isEmpty get() = tracks.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty()

    /** The songs that play now, in list order (what playing a search result queues). */
    val playable: List<Pair<SpotifyTrack, Song>> get() = tracks.mapNotNull { t -> t.local?.takeIf { t.playable }?.let { t to it.toSong() } }
}

object SearchMerger {
    private val feat = Regex("""\s*[(\[][^)\]]*\b(feat|ft|featuring|with)\b\.?[^)\]]*[)\]]|\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val remaster = Regex("""\s*[(\[][^)\]]*\b(remaster(ed)?|\d{4}\s+mix)\b[^)\]]*[)\]]|\s+-\s+[^-]*\b(remaster(ed)?|\d{4}\s+mix)\b.*$""", RegexOption.IGNORE_CASE)

    /** The same song on another release ("X - Remastered 2011", "X (feat. Y)") has the same key. */
    fun songKey(t: SpotifyTrack): String {
        val title = TextFold.fold(remaster.replace(feat.replace(t.title, ""), "")).ifEmpty { TextFold.fold(t.title) }
        return title + "|" + TextFold.fold(t.artists.firstOrNull()).removePrefix("the ")
    }

    /** One song per key, where it first appears; a playable copy replaces a non-playable one. */
    fun distinctSongs(tracks: List<SpotifyTrack>): List<SpotifyTrack> {
        val at = HashMap<String, Int>()
        val out = ArrayList<SpotifyTrack>()
        for (t in tracks) {
            val k = songKey(t)
            val i = at[k]
            if (i == null) { at[k] = out.size; out += t }
            else if (t.playable && !out[i].playable) out[i] = t
        }
        return out
    }

    fun merge(query: String, r: LibrarySearch): MergedSearch {
        val tracks = distinctSongs(r.tracks)
        val artists = r.artists.distinctBy { TextFold.fold(it.name) }
        val albums = r.albums.distinctBy { it.spotifyId }
        val q = TextFold.fold(query)
        val topArtist = artists.firstOrNull { TextFold.fold(it.name) == q }
        val topTrack = (tracks.firstOrNull { it.spotifyId == r.topTrackId } ?: tracks.firstOrNull()).takeIf { topArtist == null }
        return MergedSearch(query, tracks, artists, albums, r.playlists.distinctBy { it.spotifyId }, topArtist, topTrack, r.catalog, r.next)
    }

    /** Adds the next page of songs, without repeating any already shown. */
    fun append(current: MergedSearch, page: LibrarySearch): MergedSearch =
        current.copy(tracks = distinctSongs(current.tracks + page.tracks), next = page.next)
}
