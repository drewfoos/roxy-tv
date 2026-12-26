package tv.roxy.tv.player

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * mpv is never left to rebuild its video chain for an output that is gone. Each change of
 * `vo` or of the window with a video track selected opens a new decoder and makes an exact
 * seek (mpv's command.c, UPDATE_VO); letting a surface go makes two. On the emulator's
 * hardware decoder that new decoder stalled both of its ports and the app froze for good
 * (7 of 7 pause-and-Home cycles, 2 of 3 changes of episode: Kodi audit, 2026-12-19); a TV
 * opened a copy-mode decoder twice before its player closed. Checked in the source here, as
 * ClosingPlayerTest does; SurfaceCallsTest runs the same over a stand-in for libmpv.
 */
class SurfaceLossTest {
    private val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
    private fun body(signature: String) = mpv.substring(mpv.indexOf(signature)).substringBefore("\n    }")

    @Test fun aSurfaceThatGoesTakesThePictureWithItFirst() {
        val f = body("    override fun surfaceDestroyed(holder: SurfaceHolder) {")
        val giveUp = f.indexOf("givePictureUp()")
        assertTrue("surfaceDestroyed gives the picture up", giveUp >= 0)
        assertTrue("before the surface is let go", giveUp < f.indexOf("releaseSurface()"))
        assertTrue("which is the video track given up", "mpv.setPropertyString(\"vid\", \"no\")" in body("    private fun givePictureUp() {"))
    }

    @Test fun theSurfaceThatComesBackBringsThePictureBack() {
        val f = body("    override fun surfaceCreated(holder: SurfaceHolder) {")
        val back = f.indexOf("mpv.setPropertyString(\"vid\", \"auto\")")
        assertTrue("surfaceCreated selects the video track again, as the option was (auto)", back >= 0)
        assertTrue("after the output is up", back > f.indexOf("mpv.setPropertyString(\"vo\", activeVo)"))
        assertTrue("and before a file waiting for the surface is loaded", back < f.indexOf("loadWhenFree()"))
        assertTrue("not for a player that is closing", "if (pictureAway && !closed)" in f)
    }

    @Test fun everyTeardownGivesThePictureUpBeforeTheSurface() {
        val f = body("    fun destroy() {")
        val giveUp = f.indexOf("\"vid\", \"no\"")
        assertTrue("destroy() gives the picture up (not only PlayerActivity.finish)", giveUp >= 0)
        assertTrue("before releaseSurface", giveUp < f.indexOf("releaseSurface()"))
    }
}
