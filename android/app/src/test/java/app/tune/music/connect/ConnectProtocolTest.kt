package app.tune.music.connect

import app.tune.music.data.api.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The JSON the desktop app sends and expects: field names are the protocol. */
class ConnectProtocolTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    @Test fun readsADesktopDevice() {
        val text = """{"id":"desktop-abc123","name":"My PC","kind":"computer","state":{"song":{"id":"s1","title":"Song","artist":"A",
            "coverArt":"al-1","duration":200},"isPlaying":true,"positionMs":1500,"durationMs":200000,"shuffle":false,
            "repeat":"all","volume":0.6,"contextName":"Liked Songs","queue":[{"id":"s2","title":"Next"}],"extra":1}}"""
        val d = json.decodeFromString(Device.serializer(), text)
        assertEquals("My PC", d.name)
        assertTrue(d.state.isPlaying)
        assertEquals("s1", d.state.song?.id)
        assertEquals(0.6, d.state.volume!!, 0.0001)
        assertEquals("all", d.state.repeat)
        assertEquals(listOf("s2"), d.state.queue.map { it.id })
    }

    @Test fun anEmptyStateMeansNothingPlays() {
        val d = json.decodeFromString(Device.serializer(), """{"id":"android-1","name":"Phone","kind":"phone","state":{}}""")
        assertNull(d.state.song)
        assertFalse(d.state.isPlaying)
    }

    @Test fun commandsLeaveOutUnusedFields() {
        val o = json.encodeToJsonElement(Command.serializer(), Command("seek", positionMs = 42_000)).jsonObject
        assertEquals(setOf("action", "positionMs"), o.keys)
        assertEquals("42000", o["positionMs"]!!.jsonPrimitive.content)
        val load = json.encodeToJsonElement(Command.serializer(),
            Command("load", songs = listOf(Song("s1", "T")), index = 0, positionMs = 5, play = true)).jsonObject
        assertTrue(load["songs"].toString().contains("\"id\":\"s1\""))
    }
}
