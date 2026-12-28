package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The phone's seek bar runs edge to edge. Its dot stood at the very edge at 0:00, half off
 * the screen, and a drag that began there was Android's Back (Drew 2026-12-21: "the dot
 * goes off the screen so its hard to slide at the start"). The track now starts and ends a
 * dot's radius in, a finger's slide is measured on that track, and the bar keeps the system's
 * edge gesture off it.
 */
class SeekBarEdgeTest {
    // A 1000 px bar on a phone of three pixels a dp: the larger dot's radius, 9 dp, is 27 px.
    private val width = 1000f
    private val radius = 27f

    @Test fun theDotIsWholeOnTheScreenAtEitherEnd() {
        assertTrue("at 0:00 the dot's left edge is on the screen", seekDotX(0f, width, radius) - radius >= 0f)
        assertTrue("at the end its right edge is", seekDotX(1f, width, radius) + radius <= width)
        assertEquals("half way is the middle", width / 2, seekDotX(0.5f, width, radius), 0.01f)
    }

    @Test fun theDotGoesAsFarAsTheFinger() {
        val track = width - 2 * radius
        for (from in listOf(0f, 0.2f, 0.63f)) for (by in listOf(-90f, 40f, 200f)) {
            val to = slidTo(from, by, width, radius)
            if (to > 0f && to < 1f) assertEquals("the dot moves by the finger's way", by, seekDotX(to, width, radius) - seekDotX(from, width, radius), 0.05f)
        }
        assertEquals("not past the beginning", 0f, slidTo(0.1f, -track, width, radius), 0f)
        assertEquals("nor the end", 1f, slidTo(0.9f, track, width, radius), 0f)
    }

    @Test fun thePhonesBarIsInsetAndKeepsBackOffIt() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/PlayerControls.kt").readText()
        assertTrue("the phone's bar is inset by the dot", "inset = SeekDotBig" in src)
        assertTrue("a drag from the edge is the bar's", ".systemGestureExclusion()" in src)
        assertTrue("the dot is drawn by the inset rule", "center = Offset(seekDotX(shownFraction, size.width, x0), y)" in src)
    }
}
