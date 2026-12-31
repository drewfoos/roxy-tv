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
 * the stream itself, with what mpv reports, and it steps down to one the link carries. Not tried on a
 * device on a slow link: the rule is tested, the session's side read in its source.
 */
class SlowLinkTest {
    private val mb = 1_000_000L / 8 // a megabit a second, in bytes a second

    /** Half-second looks from [fromMs] for [forMs], each with what mpv says. */
    private fun SlowLink.looks(fromMs: Long, forMs: Long, starved: Boolean = false, speed: Long? = 20 * mb, need: Long = 8 * mb, ahead: Double = 2.0, idle: Boolean = false, line: Int? = null): Boolean {
        var t = fromMs
        var said = false
        while (t < fromMs + forMs) { said = look(t, starved, speed, need, ahead, idle, line) || said; t += 500 }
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

    // After a seek or a change of the subtitles mpv waits for what it reads anew: longer than the quiet after it on some lines.
    @Test fun aWaitThatBeganInAQuietMomentIsNoStall() {
        val link = SlowLink()
        for (n in 0L..4L) {
            for (ms in 0L until 5_000 step 500) link.notLooking(starved = ms >= 500)
            assertFalse("the $n. time", link.looks(n * 20_000 + 5_000, 2_000, starved = true))
            assertFalse(link.looks(n * 20_000 + 7_000, 8_000))
        }
        // One that begins while the film plays is.
        assertFalse(link.looks(100_000, 2_000, starved = true))
        assertFalse(link.looks(102_000, 8_000))
        assertTrue(link.looks(110_000, 500, starved = true))
    }

    @Test fun aLinkSlowerThanTheStreamForTwentySecondsIsTooSlow() {
        val link = SlowLink()
        assertFalse(link.looks(0, 19_000, speed = 5 * mb, need = 8 * mb))
        assertTrue(link.looks(19_000, 2_000, speed = 5 * mb, need = 8 * mb))
    }

    // 8.6 Mb/s on a line of 1.7: 27 s of a spinner before anything was done about it (2026-12-26).
    @Test fun aLinkThatCarriesNotEvenHalfIsTooSlowAfterFive() {
        val link = SlowLink()
        assertFalse(link.looks(0, 5_000, speed = 2 * mb, need = 8 * mb, line = 2_000))
        assertTrue(link.looks(5_000, 1_000, speed = 2 * mb, need = 8 * mb, line = 2_000))
        assertFalse("more than half: it may come right", SlowLink().looks(0, 19_000, speed = 5 * mb, need = 8 * mb, line = 5_000))
        assertFalse("not measured yet", SlowLink().looks(0, 19_000, speed = 2 * mb, need = 8 * mb))
        assertFalse("read ahead enough", SlowLink().looks(0, 60_000, speed = 2 * mb, ahead = 30.0, line = 2_000))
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
        link.notLooking(starved = false) // paused: the timing starts again
        assertFalse(link.looks(31_000, 15_000, speed = 5 * mb))
    }

    @Test fun aResetForgetsTheStalls() {
        val link = SlowLink()
        assertFalse(link.looks(0, 1_000, starved = true))
        assertFalse(link.looks(1_000, 1_000))
        link.reset()
        assertFalse(link.looks(2_000, 1_000, starved = true))
    }

    // Another quality is opened beside the one that plays, which goes on meanwhile: on what is left of it.
    @Test fun oneWhoseLastIsGoneInThreeSecondsIsTooSlow() {
        val link = SlowLink()
        fun look(ms: Long, ahead: Double, late: Int?, idle: Boolean = false) = link.look(ms, false, 8 * mb, 8 * mb, ahead, idle, null, late)
        assertFalse(look(0, 2.4, 8_000))
        assertFalse("seven seconds", look(500, 2.1, 5_600))
        assertFalse("nearly enough comes", look(1_000, 1.4, 7_600))
        assertFalse("an outage", look(1_500, 0.4, null))
        assertFalse("read to its end", look(2_000, 0.4, 4_000, idle = true))
        assertFalse("there is enough of it here", look(2_500, 5.5, 100))
        assertTrue(look(3_000, 1.4, 4_000))
    }

    private fun key(q: QualityOption?) = q?.let { "${it.key} ${it.streamKbps}" }

    @Test fun aLineNotMeasuredGoesOneDownNeverBelowTheLowest() {
        assertEquals("a 1080p file to its light picture", "1080-light 2000", key(SlowLink.stepDown(QualityOption.Original, 1080)))
        assertEquals("a 4K file to 1440p", "1440 16256", key(SlowLink.stepDown(QualityOption.Original, 2160)))
        assertEquals("a 1080p conversion to the light one", "1080-light 2000", key(SlowLink.stepDown(QualityOption.byKey("1080"), 2160)))
        assertEquals("480 600", key(SlowLink.stepDown(QualityOption.byKey("720"), 1080)))
        assertNull("the lowest: nothing below", SlowLink.stepDown(QualityOption.byKey("480"), 1080))
        assertNull("a file of unknown size", SlowLink.stepDown(QualityOption.Original, 0))
    }

    // 2026-12-26: at 3 Mb/s a 6.5 Mb/s file went to 720p, which took 4.3, and twenty seconds later to 480p.
    @Test fun aMeasuredLineGoesStraightToTheBestItHasRoomFor() {
        fun from(playing: QualityOption, line: Int, file: Int = 6500, height: Int = 1080) = key(SlowLink.stepDown(playing, height, file, line))
        assertEquals("1080-light 2000", from(QualityOption.Original, 3000))
        assertEquals("a light one gives way a little first", "1080-light 1530", from(QualityOption.Original, 1700))
        assertEquals("720 1080", from(QualityOption.Original, 1200))
        assertEquals("480 600", from(QualityOption.Original, 800))
        assertEquals("nothing fits: the lightest", "480 600", from(QualityOption.Original, 200))
        assertEquals("a 4K film, 60 Mb/s, on 25", "1440 16256", from(QualityOption.Original, 25_000, file = 60_000, height = 2160))
        assertEquals("on 12", "1080 8256", from(QualityOption.Original, 12_000, file = 60_000, height = 2160))
        assertEquals("on 6", "1080-light 2000", from(QualityOption.Original, 6_000, file = 60_000, height = 2160))
        assertEquals("the light one itself at less", "1080-light 1530", from(QualityOption.byKey("1080-light"), 1700))
        assertEquals("a file already light", "1080-light 1440", from(QualityOption.Original, 1700, file = 1800))
        assertNull("nothing lighter than the lowest", from(QualityOption.byKey("480"), 300))
        assertNull("nor than such a file", from(QualityOption.Original, 300, file = 500))
    }

    @Test fun whatTheLineCarriedIsReadFromTheBytesThatCame() {
        fun carried(vararg perLook: Long, stepMs: Long = 500, rounds: Int = 40): Int? {
            val line = LineRate(); var t = 0L; var total = 1_000_000L
            repeat(rounds) { i -> line.look(t, total); t += stepMs; total += perLook[i % perLook.size] }
            return line.kbps()
        }
        assertEquals("3 Mb/s, evenly", 3000, carried(187_500L))
        assertEquals("a count that Android keeps for a second", 3000, carried(0L, 375_000L)!!.also { assertTrue("$it", it in 2990..3010) }.let { 3000 })
        assertNull("too little of it seen", carried(187_500L, rounds = 8))
        assertNull("nothing came at all", carried(0L))
        assertNull("no count to be had (TrafficStats answers -1)", LineRate().run { repeat(40) { look(it * 500L, -1L) }; kbps() })
    }

    @Test fun anOutageAndARestAreNotTheLine() {
        val line = LineRate(); var t = 0L; var total = 0L
        fun go(ms: Long, perLook: Long) { repeat((ms / 500).toInt()) { line.look(t, total); t += 500; total += perLook } }
        go(10_000, 187_500); go(8_000, 0); go(5_000, 187_500)
        assertTrue("the tunnel is left out: ${line.kbps()}", line.kbps()!! in 2900..3010)
        line.rest(); t += 60_000; total += 500 // (paused for a minute)
        go(6_000, 125_000)
        assertTrue("what was measured a minute ago is forgotten: ${line.kbps()}", line.kbps()!! in 1990..2010)
        line.rest(); t += 2_000; total += 500 // (the cache was full for two seconds)
        go(3_000, 125_000)
        assertTrue("a rest is not a slow line: ${line.kbps()}", line.kbps()!! in 1990..2010)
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
        assertTrue("on what mpv reports", "slowLink.look(now, player.starved(), player.cacheSpeed(), (takes * 1000L / 8 * speed).toLong(), player.readAhead(), player.readerIdle(), line, lately)" in watch)
        assertTrue("to what the line has room for", "SlowLink.stepDown(if (transcoding) asked else QualityOption.Original, sourceHeight, fileKbps, line?.let { (it / speed).toInt() })" in watch)
        assertTrue("without a break where the film has something left to play (PlayerChangeOverTest), else where it is", "if (!goesOver(Coming(to, words, down = true))) {" in watch && "restartTranscode(at)" in watch)
        assertTrue("said in the player", "val words = \"Slow connection: playing at \${to.label}\"" in watch && "flashOsd(words, 6000)" in watch)
        assertTrue("only while it plays, settled, from the server that answers", "!player.isPaused()\n" in watch && "now < settlingUntil) { slowLink.notLooking(player.starved()); return }" in watch && "!serverAway" in watch && "autoQuality" in watch)
        assertTrue("a pick in the menu is played as picked", "autoQuality = auto // picked by the viewer" in body("private fun changeQuality("))
        assertTrue("a new item measures afresh", "slowLink.reset()" in body("private fun prepareAndPlay("))
    }
}
