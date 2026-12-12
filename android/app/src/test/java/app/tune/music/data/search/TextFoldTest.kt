package app.tune.music.data.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFoldTest {
    @Test fun foldsAccentsCaseAndPunctuation() {
        assertEquals("beyonce deja vu", TextFold.fold("Beyoncé — Déjà Vu!"))
        assertEquals("simon and garfunkel", TextFold.fold("Simon & Garfunkel"))
        assertEquals("", TextFold.fold(null))
        assertEquals("", TextFold.fold("  ...  "))
    }

    @Test fun partialWordsMatchInAnyOrder() {
        assertTrue(TextFold.matches("La Valise aux mille voyages", "valise"))
        assertTrue(TextFold.matches("La Valise aux mille voyages", "voy val"))
        assertTrue(TextFold.matches("Sigur Rós", "sigur ros"))
        assertFalse(TextFold.matches("La Valise", "valise rouge"))
        assertFalse("empty query never matches", TextFold.matches("anything", "  "))
    }

    @Test fun highlightsMapBackToOriginalCharacters() {
        // "é" is one char in the original; the highlight must cover original indexes, not folded ones
        val text = "Café Tacvba"
        val ranges = TextFold.highlights(text, "cafe")
        assertEquals(listOf(0..3), ranges)
        assertEquals("Café", text.substring(ranges[0]))
    }

    @Test fun overlappingHighlightsAreMerged() {
        val ranges = TextFold.highlights("Stargazing", "star gaz")
        assertEquals(listOf(0..6), ranges)
        assertEquals(listOf(0..1, 5..6), TextFold.highlights("Echo Echo", "ec").let { listOf(it[0], it[1]) })
    }

    @Test fun decomposedInputHighlightsWholeCharacter() {
        val text = "Cafe\u0301" // "e" + combining acute accent
        val r = TextFold.highlights(text, "cafe")
        assertEquals(0, r.single().first)
        assertTrue(r.single().last >= 3)
    }
}
