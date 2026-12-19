package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MediaStream
import java.io.File

/** What the server's facts about a file's picture decide before it opens (VideoFacts.kt). */
class VideoFactsTest {
    private fun video(codec: String = "h264", profile: String? = null, bitDepth: Int = 8) =
        MediaStream(type = "video", codec = codec, profile = profile, bitDepth = bitDepth)

    // Kodi audit L7 (android 8): FFmpeg names Android's decoders only HEVC Main, Main Still
    // and Main 10, and H.264 up to High 10; for any other profile it takes the first hardware
    // decoder of the format, which shows garbage or fails. Kodi sends those to software.
    @Test fun aProfileNoHardwareDecoderCanBeNamedForIsDecodedInSoftware() {
        assertTrue("HEVC Rext", needsSoftwareDecoding(video("hevc", "Rext", 10)))
        assertTrue("12-bit", needsSoftwareDecoding(video("hevc", "Main 10", 12)))
        assertTrue("SCC", needsSoftwareDecoding(video("hevc", "Screen Content Coding Extensions")))
        for (p in listOf("High 4:4:4 Predictive", "High 4:4:4 Intra", "CAVLC 4:4:4", "High 4:2:2", "High 4:2:2 Intra"))
            assertTrue(p, needsSoftwareDecoding(video("h264", p)))
        for (p in listOf("Main", "Main 10", "Main Still Picture")) assertFalse(p, needsSoftwareDecoding(video("hevc", p, 10)))
        for (p in listOf("High", "Main", "Constrained Baseline", "High 10", "High 10 Intra")) assertFalse(p, needsSoftwareDecoding(video("h264", p)))
        assertFalse("not said: as before", needsSoftwareDecoding(video("hevc", null)))
        assertFalse(needsSoftwareDecoding(video("av1", "Main", 10)))
        assertFalse(needsSoftwareDecoding(null))
    }

    @Test fun softwareDecodingHoldsForThatFileOnly() {
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        assertTrue("a per-file option of mpv's loadfile", "arrayOf(\"loadfile\", loadUrl, \"replace\", \"-1\", perFile)" in mpv)
        assertTrue("private fun perFileOptions(software: Boolean): String? = if (software) \"hwdec=no\" else null" in mpv)
        assertTrue("never natively (the device's decoder draws there)", "nativeFromStart = !software && startNative(pendingPicture, url)" in mpv)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertEquals("every load of the item's own file says so", 4, Regex("""softwareVideo = itemSoftware""").findAll(session).count())
    }
}
