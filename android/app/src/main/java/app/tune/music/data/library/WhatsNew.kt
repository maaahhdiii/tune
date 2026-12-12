package app.tune.music.data.library

import android.content.Context
import app.tune.music.data.api.Album
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton

/** When What's New was last opened: albums added to the server after that are new (Home's bell shows a dot). */
@Singleton
class WhatsNew @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("whats_new", Context.MODE_PRIVATE)
    private val _seenAt = MutableStateFlow(
        prefs.getLong(KEY, 0).takeIf { it > 0 }
            // the first time, the last week counts as new
            ?: (System.currentTimeMillis() - WEEK_MS).also { prefs.edit().putLong(KEY, it).apply() })
    val seenAt: StateFlow<Long> = _seenAt.asStateFlow()

    fun markSeen(now: Long = System.currentTimeMillis()) {
        _seenAt.value = now
        prefs.edit().putLong(KEY, now).apply()
    }

    companion object {
        private const val KEY = "seenAt"
        const val WEEK_MS = 7 * 24 * 3600_000L

        /** When the album was added to the server, or null if the server didn't say. */
        fun addedAt(a: Album): Long? = a.created?.let { c ->
            runCatching { Instant.parse(c).toEpochMilli() }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(c).toInstant().toEpochMilli() }.getOrNull()
        }

        fun isNew(a: Album, seenAt: Long) = (addedAt(a) ?: 0) > seenAt
    }
}
