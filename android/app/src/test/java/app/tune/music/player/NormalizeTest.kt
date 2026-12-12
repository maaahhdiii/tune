package app.tune.music.player

import org.junit.Assert.assertEquals
import org.junit.Test

class NormalizeTest {
    @Test fun loudSongsAreTurnedDown() {
        assertEquals(0.5f, normalizedVolume(-6.02), 0.01f)
        assertEquals(0.1f, normalizedVolume(-20.0), 0.01f)
    }

    @Test fun quietSongsKeepFullVolume() {
        // boosts go through the LoudnessEnhancer, not the volume (which can't go above 1)
        assertEquals(1f, normalizedVolume(0.0), 0f)
        assertEquals(1f, normalizedVolume(4.5), 0f)
    }
}
