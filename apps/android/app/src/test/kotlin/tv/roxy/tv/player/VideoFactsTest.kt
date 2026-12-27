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
    private fun video(codec: String = "h264", profile: String? = null, bitDepth: Int = 8, fieldOrder: String? = null) =
        MediaStream(type = "video", codec = codec, profile = profile, bitDepth = bitDepth, fieldOrder = fieldOrder)

    // Kodi audit L5 (player 3, android 10): mpv's deinterlacer is off, it cannot filter
    // frames decoded into the surface, and the player's library has no FFmpeg deinterlacer:
    // an interlaced file played combed (24 of 24 frames). The web and the server have sent
    // one to a conversion since this morning; the app now does too.
    @Test fun anInterlacedFileOpensAsAConversion() {
        for (f in listOf("tt", "bb", "tb", "bt", "TT")) {
            assertTrue(f, interlaced(video(fieldOrder = f)))
            assertEquals(f, "1080", interlacedStandIn(video(fieldOrder = f), QualityOption.Original, 1080)?.key)
        }
        assertEquals("a DVD's 480i, at the rate of a picture and not of a slow line", "480-full", interlacedStandIn(video(fieldOrder = "tt"), QualityOption.Original, 480)?.key)
        assertEquals("576i too", "480-full", interlacedStandIn(video(fieldOrder = "bb"), QualityOption.Original, 576)?.key)
        assertEquals("4K at most 1440p", "1440", interlacedStandIn(video(fieldOrder = "tt"), QualityOption.Original, 2160)?.key)
        assertEquals("size not known", "1080", interlacedStandIn(video(fieldOrder = "tt"), QualityOption.Original, 0)?.key)
        for (f in listOf("progressive", "", null)) assertNull("$f", interlacedStandIn(video(fieldOrder = f), QualityOption.Original, 1080))
        assertNull("a conversion asked for already", interlacedStandIn(video(fieldOrder = "tt"), QualityOption.byKey("720"), 1080))
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("the session asks", "interlacedStandIn(streams?.firstOrNull { it.type == \"video\" }, QualityOption.Original, QualityOption.classHeight(streams))" in session)
        assertTrue("and converts", "val use = standIn != null || !asItIs" in session)
        assertTrue("the next file plays as chosen", "if (interlacedStandInUsed) { interlacedStandInUsed = false; quality = QualityOption.Original }" in session)
    }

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
        assertEquals("hwdec=no", loadfileOptions(software = true, bytesPerSec = 0, http = false, conversion = false))
        assertTrue("never natively (the device's decoder draws there)", "nativeFromStart = !software && startNative(pendingPicture, url)" in mpv)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertEquals("every load of the item's own file says so (the first open's two ways, and playFile, which every later one goes through)", 3, Regex("""softwareVideo = itemSoftware""").findAll(session).count())
    }
}
