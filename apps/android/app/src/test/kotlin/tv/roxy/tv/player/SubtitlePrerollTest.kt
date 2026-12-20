package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How far a seek reads back before its keyframe for the subtitles is held to a few
 * megabytes of the file (Kodi audit 2026-12-19, demux 3: mpv reads up to 10 s back at every
 * exact seek with subtitles on; for a 44 Mbit/s remux that was 17 MB before the keyframe, a
 * far seek on Wi-Fi 3.6 s where 1.8 s would do).
 */
class SubtitlePrerollTest {
    private fun mbit(n: Double) = (n * 1_000_000 / 8).toLong()

    @Test fun aHighBitrateFileRollsBackLittleForItsSubtitles() {
        val remux = SubtitlePreroll.secs(mbit(44.0))!!
        assertTrue("a 44 Mbit/s remux: $remux s", remux < 1.0)
        assertEquals(listOf("demuxer-mkv-subtitle-preroll-secs-index=0.76", "demuxer-mkv-subtitle-preroll-secs=0.76"), SubtitlePreroll.options(mbit(44.0), streamed = true))
        // The window without lines' lengths in the index is mpv's 1 s at most.
        assertEquals(listOf("demuxer-mkv-subtitle-preroll-secs-index=4.19", "demuxer-mkv-subtitle-preroll-secs=1.00"), SubtitlePreroll.options(mbit(8.0), streamed = true))
        assertTrue("never more than the bytes it is held to", remux * mbit(44.0) <= SubtitlePreroll.BYTES + 1)
    }

    @Test fun anEpisodeKeepsAllOfMpvsWindow() {
        // 3 Mbit/s: mpv's ten seconds are 3.75 MB of it. A line that began before the seek still shows.
        assertNull(SubtitlePreroll.secs(mbit(3.0)))
        assertEquals(emptyList<String>(), SubtitlePreroll.options(mbit(3.0), streamed = true))
        assertEquals("the library's median, 2.1 Mbit/s", emptyList<String>(), SubtitlePreroll.options(mbit(2.1), streamed = true))
    }

    @Test fun onlyAStreamWhoseSizeIsKnown() {
        assertEquals("not known", emptyList<String>(), SubtitlePreroll.options(0, streamed = true))
        assertEquals("a file on the device (or a conversion) reads back for nothing", emptyList<String>(), SubtitlePreroll.options(mbit(44.0), streamed = false))
    }

    @Test fun thePlayerOpensTheFileWithIt() {
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        assertTrue("an option of that one load", loadfileOptions(software = false, bytesPerSec = mbit(44.0), http = true, conversion = false).orEmpty().startsWith("demuxer-mkv-subtitle-preroll-secs-index="))
        assertTrue("not a conversion's", "preroll" !in loadfileOptions(software = false, bytesPerSec = mbit(44.0), http = true, conversion = true).orEmpty())
        val load = mpv.substring(mpv.indexOf("    private fun loadPending() {")).substringBefore("\n    }\n")
        assertTrue("a stream from the server as the file it is", "loadfileOptions(software, bytesPerSec, http = loadUrl.startsWith(\"http\"), conversion = pendingTranscode)" in load)
        assertTrue("arrayOf(\"loadfile\", loadUrl, \"replace\", \"-1\", perFile)" in load)
        assertTrue("a retry of the load is made the same way", "pendingBytesPerSec = lastBytesPerSec" in mpv)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("what the file takes of the link is known before it is opened",
            session.indexOf("if (src != null) fileBytesPerSec = (sourceKbps(src) * 1000 / 8).toLong()") in 0 until session.indexOf("apart = itemApart, bytesPerSec = fileBytesPerSec)"))
    }
}
