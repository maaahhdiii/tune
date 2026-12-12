package app.tune.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlaylistOrderTest {
    private val ids = listOf("a", "b", "c", "d")

    @Test fun moveDownAndUp() {
        assertEquals(listOf("b", "a", "c", "d"), PlaylistOrder.move(ids, 0, 1))
        assertEquals(listOf("a", "b", "d", "c"), PlaylistOrder.move(ids, 3, 2))
        assertEquals(listOf("b", "c", "d", "a"), PlaylistOrder.move(ids, 0, 3))
        assertEquals(listOf("d", "a", "b", "c"), PlaylistOrder.move(ids, 3, 0))
    }

    @Test fun keepsDuplicatesAndSize() {
        val dup = listOf("a", "b", "a")
        assertEquals(listOf("b", "a", "a"), PlaylistOrder.move(dup, 0, 1))
    }

    @Test fun invalidMovesChangeNothing() {
        assertSame(ids, PlaylistOrder.move(ids, 1, 1))
        assertSame(ids, PlaylistOrder.move(ids, -1, 2))
        assertSame(ids, PlaylistOrder.move(ids, 0, 4))
        assertEquals(emptyList<String>(), PlaylistOrder.move(emptyList<String>(), 0, 0))
    }
}
