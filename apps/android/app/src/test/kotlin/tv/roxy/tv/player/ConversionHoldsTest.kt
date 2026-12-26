package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How far back in a conversion a seek can be made without asking for another one (PlayerSession.buffered). */
class ConversionHoldsTest {
    // As mpv 0.41 prints it (player/command.c, mp_property_demuxer_cache_state).
    private fun state(vararg ranges: Pair<Double, Double>) =
        """{"cache-end":655.021000,"reader-pts":625.001000,"cache-duration":30.020000,"eof":false,"underrun":false,"idle":true,"total-bytes":9437184,"fw-bytes":5242880,"debug-low-level-seeks":0,"debug-byte-level-seeks":0,"ts-per-stream":[{"type":"video","cache-duration":30.0,"reader-pts":625.0,"cache-end":655.0}],"bof-cached":true,"eof-cached":false,"seekable-ranges":[${ranges.joinToString(",") { """{"start":${it.first},"end":${it.second}}""" }}]}"""

    @Test fun whatIsHeldIsReadFromMpvsOwnWords() {
        assertEquals(600.042, heldFrom(state(600.042 to 655.021), 625.0)!!, 0.0)
        assertEquals("the range the picture stands in", 600.0, heldFrom(state(100.0 to 200.0, 600.0 to 655.0), 625.0)!!, 0.0)
        assertNull(heldFrom(state(100.0 to 200.0), 625.0))
        assertNull(heldFrom(state(), 625.0))
        for (odd in listOf(null, "", "no", "{}", "[]", """{"seekable-ranges":[{"start":"x"}]}""", """{"seekable-ranges":3}""")) assertNull(odd, heldFrom(odd, 625.0))
    }

    @Test fun neverBeforeItsBeginning() {
        assertFalse(conversionHolds(8.1, begins = 18.143, heldFrom = 18.143))
        assertFalse("not even where mpv has not said (15 s behind the picture)", conversionHolds(10.0, begins = 18.143, heldFrom = 5.0))
        assertTrue(conversionHolds(18.143, begins = 18.143, heldFrom = 18.143))
        assertTrue("its first picture, all but", conversionHolds(18.0, begins = 18.143, heldFrom = 18.143))
        assertFalse(conversionHolds(17.8, begins = 18.143, heldFrom = 18.143))
    }

    @Test fun notBeforeWhatIsStillHeld() {
        assertTrue(conversionHolds(615.0, begins = 600.0, heldFrom = 600.0))
        assertFalse("dropped behind the picture", conversionHolds(615.0, begins = 600.0, heldFrom = 620.0))
        assertFalse("nor its beginning", conversionHolds(599.9, begins = 600.0, heldFrom = 620.0))
        assertTrue(conversionHolds(620.0, begins = 600.0, heldFrom = 620.0))
    }
}
