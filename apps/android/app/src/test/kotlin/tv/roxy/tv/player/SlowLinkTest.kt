package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No quality step-down on a slow link: a stream that kept stalling with the server answering
 * was reopened at the same quality, and stalled again, for the whole episode (a 5-20 Mb/s
 * original over a relayed Tailscale path or weak mobile data). Now the link is measured on
 * the stream itself, with what mpv reports, and one class is stepped down. Not tried on a
 * device on a slow link: the rule is tested, the session's side read in its source.
 */
class SlowLinkTest {
    private val mb = 1_000_000L / 8 // a megabit a second, in bytes a second

    /** Half-second looks from [fromMs] for [forMs], each with what mpv says. */
    private fun SlowLink.looks(fromMs: Long, forMs: Long, starved: Boolean = false, speed: Long? = 20 * mb, need: Long = 8 * mb, ahead: Double = 2.0, idle: Boolean = false): Boolean {
        var t = fromMs
        var said = false
        while (t < fromMs + forMs) { said = look(t, starved, speed, need, ahead, idle) || said; t += 500 }
        return said
    }

    @Test fun theSecondStallWithinFiveMinutesIsTooSlow() {
        val link = SlowLink()
        assertFalse(link.looks(0, 10_000))
        assertFalse("one stall happens (a blip)", link.looks(10_000, 2_000, starved = true))
        assertFalse(link.looks(12_000, 60_000))
        assertTrue("a second one, a minute later", link.looks(72_000, 1_000, starved = true))
    }

    @Test fun stallsFarApartAreNot() {
        val link = SlowLink()
        assertFalse(link.looks(0, 1_000, starved = true))
        assertFalse(link.looks(1_000, 6 * 60_000))
        assertFalse("six minutes later the first is forgotten", link.looks(6 * 60_000 + 1_000, 1_000, starved = true))
    }

    @Test fun oneLongStallIsOneStall() = assertFalse(SlowLink().looks(0, 40_000, starved = true))

    @Test fun aLinkSlowerThanTheStreamForTwentySecondsIsTooSlow() {
        val link = SlowLink()
        assertFalse(link.looks(0, 19_000, speed = 5 * mb, need = 8 * mb))
        assertTrue(link.looks(19_000, 2_000, speed = 5 * mb, need = 8 * mb))
    }

    @Test fun aFullCacheOrRoomAheadSaysNothingOfTheLink() {
        assertFalse("the reader stopped: nothing is read, so the speed is 0", SlowLink().looks(0, 60_000, speed = 0, idle = true))
        assertFalse("a minute read ahead: room enough", SlowLink().looks(0, 60_000, speed = 2 * mb, ahead = 60.0))
        assertFalse("what the stream needs is not known", SlowLink().looks(0, 60_000, speed = 2 * mb, need = 0))
        assertFalse("nor what the link brings", SlowLink().looks(0, 60_000, speed = null))
        assertFalse("fast enough", SlowLink().looks(0, 60_000, speed = 9 * mb, need = 8 * mb))
    }

    @Test fun aSlowStretchThatEndsStartsOver() {
        val link = SlowLink()
        assertFalse(link.looks(0, 15_000, speed = 5 * mb))
        assertFalse(link.looks(15_000, 1_000, speed = 20 * mb))
        assertFalse(link.looks(16_000, 15_000, speed = 5 * mb))
        link.notLooking() // paused: the timing starts again
        assertFalse(link.looks(31_000, 15_000, speed = 5 * mb))
    }

    @Test fun aResetForgetsTheStalls() {
        val link = SlowLink()
        assertFalse(link.looks(0, 1_000, starved = true))
        assertFalse(link.looks(1_000, 1_000))
        link.reset()
        assertFalse(link.looks(2_000, 1_000, starved = true))
    }

    @Test fun oneClassDownNeverBelowTheLowest() {
        fun key(q: QualityOption?) = q?.key
        assertEquals("a 1080p file steps to 720p", "720", key(SlowLink.stepDown(QualityOption.Original, 1080)))
        assertEquals("a 4K file to 1440p", "1440", key(SlowLink.stepDown(QualityOption.Original, 2160)))
        assertEquals("a 1080p conversion to 720p", "720", key(SlowLink.stepDown(QualityOption.byKey("1080"), 2160)))
        assertEquals("480", key(SlowLink.stepDown(QualityOption.byKey("720"), 1080)))
        assertNull("the lowest: nothing below", SlowLink.stepDown(QualityOption.byKey("480"), 1080))
        assertNull("a file no larger than the lowest", SlowLink.stepDown(QualityOption.Original, 480))
        assertNull("a file of unknown size", SlowLink.stepDown(QualityOption.Original, 0))
    }

    @Test fun theSessionStepsDownSaysSoAndRespectsAPick() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        fun body(name: String): String {
            val at = src.indexOf(name); assertTrue("$name found", at >= 0)
            val open = src.indexOf('{', at); var depth = 0
            for (i in open until src.length) when (src[i]) { '{' -> depth++; '}' -> if (--depth == 0) return src.substring(open, i + 1) }
            error("unbalanced $name")
        }
        assertTrue("looked at with every tick", "watchStall()\n                watchLink()" in src)
        val watch = body("private fun watchLink()")
        assertTrue("on what mpv reports", "slowLink.look(now, player.starved(), player.cacheSpeed(), need, player.readAhead(), player.readerIdle())" in watch)
        assertTrue("one class down", "SlowLink.stepDown(if (transcoding) quality else QualityOption.Original, sourceHeight)" in watch)
        assertTrue("where it is", "restartTranscode(at)" in watch)
        assertTrue("said in the player", "flashOsd(\"Slow connection: playing at \${to.label}\"" in watch)
        assertTrue("only while it plays, settled, from the server that answers", "!player.isPaused() && now >= settlingUntil" in watch && "!serverAway" in watch && "autoQuality" in watch)
        assertTrue("a pick in the menu is played as picked", "autoQuality = false // picked by the viewer" in body("private fun changeQuality("))
        assertTrue("a new item measures afresh", "slowLink.reset()" in body("private fun prepareAndPlay("))
    }
}
