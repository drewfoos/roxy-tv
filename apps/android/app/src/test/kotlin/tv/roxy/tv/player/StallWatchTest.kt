package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stream that stands buffering (six-area audit N3): after a Wi-Fi dropout the picture
 * waited for the server's TCP back-off (14.2 s after a 20 s dropout ended) or a 45 s watch.
 * The server is asked after 8 s, again every 2 s while it is away, and the stream is opened
 * again the moment it answers with nothing coming in; never while bytes are coming in.
 */
class StallWatchTest {
    private fun looks(w: StallWatch, n: Int, receiving: Boolean = false): List<StallWatch.Act> = (1..n).map { w.tick(receiving) }

    @Test fun theServerIsAskedAfterEightSeconds() {
        val w = StallWatch()
        val acts = looks(w, StallWatch.CHECK_TICKS)
        assertEquals(StallWatch.CHECK_TICKS - 1, acts.count { it == StallWatch.Act.Nothing })
        assertEquals(StallWatch.Act.Ask, acts.last())
    }

    @Test fun awayAtTheFirstLookBackTwoLooksLaterReopensOnceThen() {
        val w = StallWatch()
        looks(w, StallWatch.CHECK_TICKS)
        assertEquals("away: nothing yet", StallWatch.Act.Nothing, w.answered(up = false, stillStanding = true))
        assertTrue(w.away)
        // Asked again every 2 s while it stands: away once more, then back.
        val first = looks(w, StallWatch.AWAY_TICKS)
        assertEquals(StallWatch.Act.Ask, first.last())
        assertEquals(StallWatch.Act.Nothing, w.answered(up = false, stillStanding = true))
        val second = looks(w, StallWatch.AWAY_TICKS)
        assertEquals(StallWatch.Act.Ask, second.last())
        assertEquals("back, nothing coming in: opened again now", StallWatch.Act.Reopen, w.answered(up = true, stillStanding = true))
        // And only once: the watch starts again from nothing.
        assertEquals(StallWatch.CHECK_TICKS - 1, looks(w, StallWatch.CHECK_TICKS - 1).count { it == StallWatch.Act.Nothing })
    }

    @Test fun backWithBytesComingInIsLeftAlone() {
        val w = StallWatch()
        looks(w, StallWatch.CHECK_TICKS)
        w.answered(up = false, stillStanding = true)
        looks(w, StallWatch.AWAY_TICKS, receiving = true)
        assertEquals("the connection came back by itself", StallWatch.Act.Nothing, w.answered(up = true, stillStanding = true))
    }

    @Test fun thereAndNothingComingInForSixSecondsIsOpenedAgainAtTheFirstLook() {
        val w = StallWatch()
        looks(w, StallWatch.CHECK_TICKS)
        assertEquals(StallWatch.Act.Reopen, w.answered(up = true, stillStanding = true))
    }

    @Test fun thereWithBytesComingInIsNotStartedAgain() {
        // A conversion slower than the picture: opening it again would only start it again.
        val w = StallWatch()
        val acts = looks(w, StallWatch.RESTART_TICKS + 10, receiving = true).toMutableList()
        assertEquals(StallWatch.Act.Ask, acts[StallWatch.CHECK_TICKS - 1])
        assertEquals("one ask at a time", 1, acts.count { it == StallWatch.Act.Ask })
        assertEquals(StallWatch.Act.Nothing, w.answered(up = true, stillStanding = true))
        // However long it goes on so, it is never opened again while bytes come in.
        val more = looks(w, StallWatch.RESTART_TICKS, receiving = true)
        assertFalse(StallWatch.Act.Reopen in more)
    }

    @Test fun aStreamThatStopsBringingAnythingLaterIsOpenedAgainAtFortyFiveSeconds() {
        val w = StallWatch()
        looks(w, StallWatch.CHECK_TICKS, receiving = true)
        assertEquals(StallWatch.Act.Nothing, w.answered(up = true, stillStanding = true))
        val rest = looks(w, StallWatch.RESTART_TICKS - StallWatch.CHECK_TICKS, receiving = false)
        assertEquals(StallWatch.Act.Ask, rest.last())
        assertEquals(StallWatch.Act.Reopen, w.answered(up = true, stillStanding = true))
    }

    @Test fun anAnswerForAStreamThatNoLongerStandsDoesNothing() {
        val w = StallWatch()
        looks(w, StallWatch.CHECK_TICKS)
        assertEquals(StallWatch.Act.Nothing, w.answered(up = true, stillStanding = false))
        assertEquals(StallWatch.Act.Nothing, w.answered(up = false, stillStanding = false))
        assertFalse(w.away)
    }

    // The session's side, in its source (it needs a server and a stream to run): something
    // comes in when the read-ahead's end moves or the app was sent bytes (mpv's cache-speed stands
    // still while a read waits on a dead connection; PlayerMomentsTest has both), and an answer to
    // reopen reconnects where it stands.
    @Test fun theSessionDrivesItByTheReadAheadsEnd() {
        val src = java.io.File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val body = src.substring(src.indexOf("    private fun watchStall() {")).substringBefore("\n    }\n")
        assertTrue("val receiving = (end != null && end != stallCacheEnd) || (stallBytes >= 0 && bytes - stallBytes >= StallWatch.RECEIVING_BYTES)" in body)
        assertTrue("if (stallWatch.tick(receiving) != StallWatch.Act.Ask) return" in body)
        assertTrue("if (stallWatch.answered(up, standing) == StallWatch.Act.Reopen) {" in body)
        assertTrue("reconnect(at)" in body.substringAfter("StallWatch.Act.Reopen"))
    }
}
