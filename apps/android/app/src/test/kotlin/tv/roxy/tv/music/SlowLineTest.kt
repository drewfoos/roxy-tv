package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A line too slow for the songs (SlowLine.kt; music audit 2026-12-27, MA-9). */
class SlowLineTest {
    private var clock = 5_000L
    private val pace = SongPace { clock }

    /** [seconds] go by in which [each] ms of the song come every second. */
    private fun comes(each: Long, seconds: Int, id: String = "a") = repeat(seconds) { clock += 1_000; at += each; pace.look(id, at) }
    private var at = 0L

    @Test fun theSpeedIsWhatCameOfTheSongInTheTime() {
        pace.look("a", 0)
        comes(660, 12)
        assertEquals(0.66, pace.part()!!, 0.001)
    }

    @Test fun ofLateAndNotSinceTheBeginning() {
        comes(4_000, 30)
        comes(500, 21)
        assertEquals(0.5, pace.part()!!, 0.001)
    }

    @Test fun littleSeenSaysNothing() {
        assertNull(pace.part())
        pace.look("a", 0)
        comes(500, 3)
        assertNull(pace.part())
        comes(500, 1)
        assertEquals(0.5, pace.part()!!, 0.001)
    }

    @Test fun nothingComingIsNoSpeed() {
        pace.look("a", 0)
        comes(0, 10)
        assertNull(pace.part())
    }

    /** A line that was gone for ten seconds and is well again: the wait is not counted into how fast it is. */
    @Test fun aWaitInWhichNothingCameIsNotCountedIn() {
        comes(1_100, 10)
        comes(0, 3)
        assertEquals("nothing for a moment", 1.1, pace.part()!!, 0.001)
        comes(0, 7)
        assertNull("nothing comes now", pace.part())
        comes(1_500, 5)
        assertEquals(1.5, pace.part()!!, 0.001)
        // Two seconds without anything are only a line that brings it in lumps.
        pace.forget(); at = 0; pace.look("a", 0)
        repeat(6) { comes(0, 2); comes(1_500, 1) }
        assertEquals(0.5, pace.part()!!, 0.1)
    }

    @Test fun anotherSongAPlaceGoneBackToAndAnOpeningBeginAnew() {
        comes(500, 10)
        comes(3_000, 5, id = "b")
        assertEquals(3.0, pace.part()!!, 0.001)
        at = 0
        comes(500, 5, id = "b")
        assertEquals(0.5, pace.part()!!, 0.001)
        pace.forget()
        assertNull(pace.part())
    }

    @Test fun theBestThatFitsWithSomethingLeftOver() {
        assertEquals("a 24-bit FLAC on a hotel's Wi-Fi", 320, lighterFor(2_825, 0.67))
        assertEquals("an MP3 of 276 at 200 kbit/s", 128, lighterFor(276, 0.725))
        assertEquals(192, lighterFor(320, 0.8))
        assertEquals("less than anything fits in: the lightest", 64, lighterFor(320, 0.05))
        assertNull("it is the lightest already", lighterFor(64, 0.5))
        assertNull("what it takes is not known", lighterFor(0, 0.5))
    }

    @Test fun theLighterOfTheSettingAndTheLine() {
        assertEquals(QUALITY_ORIGINAL, lighterOf(QUALITY_ORIGINAL, null))
        assertEquals("192", lighterOf(QUALITY_ORIGINAL, 192))
        assertEquals("96", lighterOf("96", 192))
        assertEquals("128", lighterOf("320", 128))
    }

    @Test fun aLimitHoldsForAWhileOnTheLineItWasFoundOn() {
        var way = "tailscale wifi"
        val limit = LineLimit({ clock }) { way }
        assertNull(limit.kbps)
        limit.set(192)
        assertEquals(192, limit.kbps)
        way = "tailscale mobile"
        assertNull("another line", limit.kbps)
        way = "tailscale wifi"
        clock += LINE_LIMIT_MS - 1
        assertEquals(192, limit.kbps)
        // (Lower while it holds: the time begins again, and is no longer than it was.)
        limit.set(128)
        clock += LINE_LIMIT_MS - 1
        assertEquals(128, limit.kbps)
        clock += 1
        assertNull("the songs are tried as they are again", limit.kbps)
        // Found too slow again: twice as long, and so on, three hours at most.
        limit.set(128)
        clock += 2 * LINE_LIMIT_MS - 1
        assertEquals(128, limit.kbps)
        repeat(5) { clock += LINE_LIMIT_MOST_MS; assertNull(limit.kbps); limit.set(128) }
        clock += LINE_LIMIT_MOST_MS - 1
        assertEquals(128, limit.kbps)
        clock += 1
        assertNull(limit.kbps)
        way = "other mobile"
        limit.set(96)
        clock += LINE_LIMIT_MS
        assertNull("another line begins with the short time", limit.kbps)
    }
}
