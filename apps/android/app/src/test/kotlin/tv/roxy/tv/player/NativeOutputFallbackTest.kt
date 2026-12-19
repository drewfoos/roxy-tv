package tv.roxy.tv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kodi audit K14 (android 4): a file the server calls HDR starts on the native output
 * (the device's decoder drawing into the surface). When that decoder does not open there,
 * mpv decodes in software, the output cannot show such frames, mpv gives the video up, and
 * the sound played on over a black picture with nothing said (reproduced on the emulator).
 * Kodi's software path takes over by design. The file is opened again on the normal output,
 * where it is, and the viewer is told.
 */
class NativeOutputFallbackTest {
    private val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()

    private fun body(name: String): String {
        val at = src.indexOf(name)
        assertTrue("$name found", at >= 0)
        val open = src.indexOf('{', at)
        var depth = 0
        for (i in open until src.length) when (src[i]) { '{' -> depth++; '}' -> if (--depth == 0) return src.substring(open, i + 1) }
        error("unbalanced $name")
    }

    // The emulator's log, in order (0.8.15, `debug.roxy.hdr native`, a PQ HEVC Main 10 clip).
    @Test fun mpvsWordThatThePictureCannotOpenIsKnown() {
        assertFalse(nativeChainFailed("hevc_mediacodec: MediaCodec 0x0 failed to start"))
        assertFalse(nativeChainFailed("Using software decoding."))
        assertTrue(nativeChainFailed("Could not initialize video chain."))
        assertFalse(nativeChainFailed("VO: [gpu] 1280x720 yuv420p10"))
    }

    @Test fun theFileIsOpenedAgainOnTheNormalOutput() {
        assertTrue("seen in mpv's log while native", "if (hdrActive && nativeChainFailed(line)) post { nativeOutputFailed() }" in body("override fun logMessage("))
        val failed = body("private fun nativeOutputFailed()")
        assertTrue("once a file", "if (!nativeRefused.add(url.substringBefore('?'))) return" in failed)
        assertTrue("the native output left", failed.indexOf("leaveNativeHdr()") in 0 until failed.indexOf("listener?.onNativeHdrFailed(at)"))
        assertTrue("a load does not start natively again", "url.substringBefore('?') in nativeRefused" in body("private fun startNative("))
        assertTrue("nor does the picture's light switch it back", "lastUrl?.substringBefore('?') in nativeRefused" in body("private fun maybeNativeHdr("))
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val told = session.substring(session.indexOf("override fun onNativeHdrFailed(")).substringBefore("\n            }\n")
        assertTrue("the viewer is told", "flashOsd(" in told)
        assertTrue("reopened as one of the session's reloads", "reopenSameItem(atSec)" in told)
    }
}
