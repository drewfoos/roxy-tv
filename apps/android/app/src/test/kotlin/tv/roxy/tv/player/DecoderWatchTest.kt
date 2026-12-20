package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A hardware decoder that fails in the middle of a file is said (Kodi audit 2026-12-19: mpv
 * went on in copy mode or software for the rest of the file, and nothing showed why a 4K
 * film had become a slide show).
 */
class DecoderWatchTest {
    private val warning = 30
    private val verbose = 50
    private val failed = "Attempting next decoding method after failure of mediacodec."

    @Test fun aDecoderThatWorkedAndFailedIsSaidWithItsPlace() {
        val w = DecoderWatch()
        assertNull(w.note)
        assertNull("a decoder that simply opens says nothing", w.decoderIs("mediacodec"))
        assertEquals("hardware decoding (mediacodec) gave up at 0:12:34", w.logLine(failed, warning, 754.6))
        assertEquals("where it landed", "hardware decoding (mediacodec) gave up at 0:12:34: now mediacodec-copy", w.decoderIs("mediacodec-copy"))
        assertEquals("hardware decoding (mediacodec) gave up at 0:12:34: now mediacodec-copy", w.note)
        assertNull("said once", w.decoderIs("mediacodec-copy"))
    }

    @Test fun softwareIsNamedAsSuch() {
        val w = DecoderWatch()
        w.logLine("Attempting next decoding method after failure of mediacodec-copy.\n", warning, 3601.0)
        assertEquals("hardware decoding (mediacodec-copy) gave up at 1:00:01: now software", w.decoderIs("no"))
    }

    // While mpv tries its ways at a file's start (a profile the hardware does not take) it
    // says the same line at its verbose level: that is every such file's start, not a failure.
    @Test fun tryingTheWaysAtAFilesStartIsNotAFailure() {
        val w = DecoderWatch()
        assertNull(w.logLine(failed, verbose, 0.0))
        assertNull(w.decoderIs("no"))
        assertNull(w.note)
    }

    @Test fun otherLinesAndNoDecoderSayNothing() {
        val w = DecoderWatch()
        assertNull(w.logLine("Using hardware decoding (mediacodec).", 40, 1.0))
        assertNull(w.logLine("Could not open codec.", warning, 1.0))
        w.logLine(failed, warning, null)
        assertNull("the picture given up (no decoder) is not where it landed", w.decoderIs(null))
        assertEquals("hardware decoding (mediacodec) gave up at an unknown place", w.note)
    }

    @Test fun theNextFileStartsClean() {
        val w = DecoderWatch()
        w.logLine(failed, warning, 10.0)
        w.newFile()
        assertNull(w.note)
        assertNull(w.decoderIs("no"))
    }

    @Test fun thePlayerTellsItAndTheOverlayShowsIt() {
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        assertTrue("mpv's log", "decoder.logLine(line, level, dbl(\"time-pos\"))?.let { Timber.w(\"video decoder: %s\", it) }" in mpv)
        assertTrue("mpv's report of its decoder", "if (property == \"hwdec-current\") decoder.decoderIs(value)?.let { Timber.w(\"video decoder: %s\", it) }" in mpv)
        assertTrue("which mpv is asked to report", "\"hwdec-current\" to TEXT" in mpv)
        assertTrue("a new file", mpv.indexOf("decoder.newFile()") in mpv.indexOf("MPVLib.MpvEvent.MPV_EVENT_START_FILE ->") until mpv.indexOf("MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART ->"))
        assertTrue("decoderNote = decoder.note," in mpv)
        val stats = MpvStats(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            fontLog = emptyList(), decoderNote = "hardware decoding (mediacodec) gave up at 0:12:34: now software")
        assertEquals("under the picture's line", "  hardware decoding (mediacodec) gave up at 0:12:34: now software", stats.lines(0.0, 4)[1])
        assertTrue("and nothing when nothing happened", stats.copy(decoderNote = null).lines(0.0, 4)[1].startsWith("fps:"))
    }
}
