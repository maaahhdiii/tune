package app.tune.music.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionTest {
    @Test fun tokenIsMd5OfPasswordPlusSalt() {
        // Subsonic API docs example: password "sesame", salt "c19b2d" -> 26719a1196d2a940705a59634eb18eab
        assertEquals("26719a1196d2a940705a59634eb18eab", SessionManager.token("sesame", "c19b2d"))
    }

    @Test fun sessionNeverStoresThePassword() {
        val s = SessionManager.createSession("https://music.example.ts.net", " alice ", "secret-pw")
        assertEquals("alice", s.username)
        assertEquals(16, s.salt.length)
        assertEquals(SessionManager.token("secret-pw", s.salt), s.token)
        val params = s.authParams().toMap()
        assertEquals(setOf("u", "t", "s", "v", "c", "f"), params.keys)
        params.values.forEach { assertNotEquals("secret-pw", it) }
        assertNotEquals(s.salt, SessionManager.createSession("https://x", "a", "secret-pw").salt)
    }

    @Test fun serverAddressIsNormalized() {
        assertEquals("https://music.example.ts.net", SessionManager.normalizeServer(" music.example.ts.net/ "))
        assertEquals("http://10.0.0.5:4533", SessionManager.normalizeServer("http://10.0.0.5:4533/"))
        assertNull(SessionManager.normalizeServer("   "))
        assertNull(SessionManager.normalizeServer("https://"))
    }
}
