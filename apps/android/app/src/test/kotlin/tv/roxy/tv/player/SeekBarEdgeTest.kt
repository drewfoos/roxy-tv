package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The phone's seek bar runs edge to edge. Its dot stood at the very edge at 0:00, half off
 * the screen, and a drag that began there was Android's Back (Drew 2026-12-21: "the dot
 * goes off the screen so its hard to slide at the start"). The track now starts and ends a
 * dot's radius in, a press maps onto that track, and the bar keeps the system's edge
 * gesture off it.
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

    @Test fun aPressMapsOntoTheInsetTrack() {
        assertEquals("on the dot at 0:00", 0f, seekFraction(radius, width, radius), 0.0001f)
        assertEquals("at the screen's very edge", 0f, seekFraction(0f, width, radius), 0.0001f)
        assertEquals("on the dot at the end", 1f, seekFraction(width - radius, width, radius), 0.0001f)
        assertEquals("the middle", 0.5f, seekFraction(width / 2, width, radius), 0.0001f)
        // Where the dot is drawn is where a press seeks to: the two rules are one.
        for (f in listOf(0f, 0.1f, 0.37f, 0.9f, 1f)) assertEquals(f, seekFraction(seekDotX(f, width, radius), width, radius), 0.0001f)
    }

    @Test fun thePhonesBarIsInsetAndKeepsBackOffIt() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/PlayerControls.kt").readText()
        assertTrue("the edge-to-edge bar is inset by the dot", "val inset = if (flush) SeekDotBig else 0.dp" in src)
        assertTrue("a drag from the edge is the bar's", ".systemGestureExclusion()" in src)
        assertTrue("the dot is drawn by the inset rule", "center = Offset(seekDotX(shownFraction, size.width, x0), y)" in src)
        assertEquals("presses go by the inset rule", 3, Regex("""seekFraction\([^\n]*?, size\.width\.toFloat\(\), inset\.toPx\(\)\)""").findAll(src).count())
    }
}
