package tv.roxy.tv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Moving on to the next episode (the controls' Next, a remote's or a headset's skip, "Play
 * on"'s next, the card's Play now) finishes this one, marked watched and counted, only where
 * it would count as watched anyway, or while the next-episode card or the end of the file
 * shows. It finished it always: a skip at 0:10 ticked an episode never watched and moved
 * Continue Watching past it.
 */
class MovingOnTest {
    private val episode = 1440.0 // 24 minutes

    @Test fun aSkipEarlyOnDoesNotFinishTheEpisode() {
        assertFalse(movingOnFinishes(10.0, episode, emptyList(), cardUp = false, atEnd = false))
        assertFalse(movingOnFinishes(1200.0, episode, emptyList(), cardUp = false, atEnd = false))
        assertFalse("no position known", movingOnFinishes(null, episode, emptyList(), cardUp = false, atEnd = false))
        assertFalse("no length known", movingOnFinishes(1430.0, null, emptyList(), cardUp = false, atEnd = false))
    }

    @Test fun pastWhereItCountsAsWatchedItDoes() {
        // 90 %, or the last second, with no ending known (the server's rule).
        assertTrue(movingOnFinishes(episode * 0.9, episode, emptyList(), cardUp = false, atEnd = false))
        assertFalse(movingOnFinishes(episode * 0.9 - 1, episode, emptyList(), cardUp = false, atEnd = false))
        // With the ending known: from its start, and not before it even past 90 %.
        val ed = listOf(1300.0)
        assertTrue(movingOnFinishes(1300.0, episode, ed, cardUp = false, atEnd = false))
        assertFalse(movingOnFinishes(1299.0, episode, ed, cardUp = false, atEnd = false))
        val lateEd = listOf(1380.0)
        assertFalse("past 90 %, before a late ending", movingOnFinishes(1330.0, episode, lateEd, cardUp = false, atEnd = false))
        assertTrue("the last second", movingOnFinishes(1439.5, episode, lateEd, cardUp = false, atEnd = false))
        // An outro early in the file (an insert song) is not the ending: 90 % decides.
        assertTrue(movingOnFinishes(episode * 0.9, episode, listOf(300.0), cardUp = false, atEnd = false))
        // A short item (under 5 minutes) keeps no resume point: past its first 30 s it is watched.
        assertTrue(movingOnFinishes(31.0, 200.0, emptyList(), cardUp = false, atEnd = false))
        assertFalse(movingOnFinishes(20.0, 200.0, emptyList(), cardUp = false, atEnd = false))
    }

    @Test fun theCardOrTheEndFinishesIt() {
        assertTrue("the next-episode card is up", movingOnFinishes(1250.0, episode, emptyList(), cardUp = true, atEnd = false))
        assertTrue("the file ended", movingOnFinishes(null, null, emptyList(), cardUp = false, atEnd = true))
    }

    @Test fun nextAsksTheRule() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val body = session.substring(session.indexOf("fun playNext()"), session.indexOf("private fun markWatched("))
        assertTrue("playNext marks watched only by the rule", "movingOnFinishes(" in body && body.indexOf("movingOnFinishes(") < body.indexOf("markWatched(finished)"))
    }
}
