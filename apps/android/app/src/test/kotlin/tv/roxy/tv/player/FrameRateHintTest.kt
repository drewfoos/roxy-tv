package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kodi audit L7 (player 2): the display-mode hint was mpv's container rate, 23.81 for the
 * 15 MKVs whose frame length mkvmerge wrote as a whole 42 ms (11 Gachiakuta episodes, which
 * are 23.976 by their own statistics), 26.12 for a mixed-rate One Pace file.
 */
class FrameRateHintTest {
    @Test fun theServersRateIsAskedFor() {
        assertEquals(23.976f, frameRateHint(23.976, false, 23.8095)!!, 1e-3f)
        assertEquals("the server's word over mpv's", 23.976f, frameRateHint(23.976, false, 26.118)!!, 1e-3f)
        assertEquals(25f, frameRateHint(25.0, false, 1000.0 / 42)!!, 1e-4f)
        assertNull("a file of no one rate asks for nothing", frameRateHint(null, true, 26.118))
        assertNull(frameRateHint(23.976, true, 23.976))
    }

    @Test fun withoutItAWholeMillisecondIsSnapped() {
        assertEquals(24000f / 1001, frameRateHint(null, false, 1000.0 / 42)!!, 1e-3f)
        assertEquals(30000f / 1001, frameRateHint(null, false, 1000.0 / 33)!!, 1e-3f)
        assertEquals(60000f / 1001, frameRateHint(null, false, 1000.0 / 17)!!, 1e-3f)
        assertEquals("25 is 40 ms exactly", 25f, frameRateHint(null, false, 25.0)!!, 1e-4f)
        assertEquals(24f, frameRateHint(null, false, 24.0)!!, 1e-4f)
        assertEquals(24000f / 1001, frameRateHint(null, false, 23.976023)!!, 1e-4f)
        assertEquals("not a whole millisecond: as mpv says", 23.835f, frameRateHint(null, false, 23.835)!!, 1e-4f)
        assertNull(frameRateHint(null, false, null))
    }

    @Test fun theSessionHintsIt() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("frameRateHint(if (transcoding) null else itemDisplayRate, itemVariableRate, player.containerFps())?.let { player.hintFrameRate(it) }" in session)
    }
}
