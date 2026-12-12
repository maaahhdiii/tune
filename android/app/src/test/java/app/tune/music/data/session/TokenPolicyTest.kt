package app.tune.music.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenPolicyTest {
    private val session = Session("https://music.example.ts.net", "alice", "salt", "tok")
    private fun tokens(server: String = session.serverUrl, user: String = "alice", expiresAt: Long) =
        TuneTokens(server, user, "access", expiresAt, "refresh", admin = false)

    @Test fun noTokensMeansSignIn() {
        assertEquals(TokenStep.ISSUE, TokenPolicy.step(null, session, 0))
    }

    @Test fun tokensOfAnotherUserOrServerAreNeverReused() {
        assertEquals(TokenStep.ISSUE, TokenPolicy.step(tokens(user = "bob", expiresAt = Long.MAX_VALUE), session, 0))
        assertEquals(TokenStep.ISSUE, TokenPolicy.step(tokens(server = "https://other.ts.net", expiresAt = Long.MAX_VALUE), session, 0))
    }

    @Test fun validTokenIsUsedAndRefreshedBeforeItExpires() {
        val now = 1_000_000L
        assertEquals(TokenStep.USE, TokenPolicy.step(tokens(expiresAt = now + 10 * 60_000), session, now))
        assertEquals(TokenStep.REFRESH, TokenPolicy.step(tokens(expiresAt = now + TokenPolicy.EARLY_MS - 1), session, now))
        assertEquals(TokenStep.REFRESH, TokenPolicy.step(tokens(expiresAt = now - 1), session, now))
    }

    @Test fun tokenResponseExpiryIsRelativeToNow() {
        val t = TokenPolicy.tokensFrom(TokenResponse("a", 900, "r", "alice", admin = true), session, nowMs = 5_000)
        assertEquals(905_000L, t.accessExpiresAt)
        assertTrue(t.admin)
        assertEquals(session.serverUrl, t.server)
    }

    @Test fun onlySyncPathsGetBearerTokens() {
        assertTrue(TokenPolicy.isTuneServerPath(listOf("sync", "missing", "summary")))
        assertTrue(TokenPolicy.isTuneServerPath(listOf("", "sync", "status")))
        assertFalse(TokenPolicy.isTuneServerPath(listOf("rest", "getAlbum")))
        assertFalse(TokenPolicy.isTuneServerPath(listOf("rest", "sync")))
        assertFalse(TokenPolicy.isTuneServerPath(emptyList()))
    }
}
