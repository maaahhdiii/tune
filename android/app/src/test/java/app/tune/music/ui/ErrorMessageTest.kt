package app.tune.music.ui

import app.tune.music.data.api.SubsonicException
import app.tune.music.ui.common.userMessage
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorMessageTest {
    private fun http(code: Int, body: String = "") = HttpException(Response.error<Any>(code, body.toResponseBody()))
    private fun detail(code: Int, text: String) = http(code, "{\"detail\":\"$text\"}")

    @Test fun networkErrors() {
        assertTrue(UnknownHostException("music").userMessage().contains("Tailscale"))
        assertEquals("Your server took too long to answer.", SocketTimeoutException().userMessage())
    }

    @Test fun subsonicErrors() {
        assertEquals("Wrong username or password.", SubsonicException("Wrong username or password", 40).userMessage())
        assertEquals("Song not found", SubsonicException("Song not found", 70).userMessage())
    }

    @Test fun httpErrorsFromTheSyncService() {
        assertEquals("Your sign-in was rejected. Sign in again.", http(401).userMessage())
        assertEquals("Not found on your server.", http(404).userMessage())
        assertEquals("That's already running.", http(409).userMessage())
        assertTrue(http(502).userMessage().startsWith("A service behind your server failed"))
        assertEquals("This service isn't set up on your server yet.", http(503).userMessage())
        assertEquals("Server error 500", http(500).userMessage())
        assertEquals("Only an administrator of your server can do this.", http(403).userMessage())
        assertTrue(http(429).userMessage().startsWith("Too many requests"))
    }

    @Test fun serverExplanationIsShownWhereItHelps() {
        val msg = "That isn't a Spotify playlist link (open.spotify.com/playlist/…)."
        assertEquals(msg, detail(422, msg).userMessage())
        assertEquals("Only failed requests can be retried", detail(409, "Only failed requests can be retried").userMessage())
        // the text survives being read twice (error shown, then logged)
        val e = detail(404, "Playlist not found"); e.userMessage()
        assertEquals("Playlist not found", e.userMessage())
        // auth and internal errors keep the app's own wording; validation lists aren't shown raw
        assertEquals("Your sign-in was rejected. Sign in again.", detail(401, "Not signed in").userMessage())
        assertEquals("Server error 500", detail(500, "Internal server error").userMessage())
        assertEquals("Not found on your server.", http(404, "{\"detail\":[{\"loc\":[\"body\"]}]}").userMessage())
    }

    @Test fun unknownErrorsFallBack() {
        assertEquals("boom", IllegalStateException("boom").userMessage())
        assertEquals("Something went wrong", RuntimeException().userMessage())
    }
}
