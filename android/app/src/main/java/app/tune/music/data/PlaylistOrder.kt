package app.tune.music.data

/** Pure helpers for playlist ordering (kept free of Android types so they can be unit tested). */
object PlaylistOrder {
    /** Returns [items] with the element at [from] moved to [to]; out-of-range moves return the list unchanged. */
    fun <T> move(items: List<T>, from: Int, to: Int): List<T> {
        if (from == to || from !in items.indices || to !in items.indices) return items
        return items.toMutableList().apply { add(to, removeAt(from)) }
    }

}
