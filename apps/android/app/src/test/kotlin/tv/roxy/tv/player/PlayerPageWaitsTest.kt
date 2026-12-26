package tv.roxy.tv.player

import dev.jdtech.mpv.MPVLib
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch

/**
 * The phone's player page before there is a player: the server is asked for the episode
 * first, and on a slow line that took seconds in which the page stood still, a picture
 * with nothing to say it was coming (player audit 2026-12-26).
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class PlayerPageWaitsTest {
    private val shows = PlayerScreen.Shows()
    private val screen = PlayerScreen(shows)
    @After fun tearDown() { shows.facts?.countDown(); screen.close() }

    @Test fun theWaitForTheServerTurnsAndGoesOnTurningUntilThePicture() {
        val facts = CountDownLatch(1).also { shows.facts = it }
        screen.pictureAfterMs = 1_000
        screen.page()
        assertFalse("a quick answer shows no spinner", screen.shows("buffering"))
        screen.pass(1_000)
        assertTrue("the server is being asked: it turns", screen.shows("buffering"))

        facts.countDown()
        screen.arrived()
        // From the server's answer to the picture is one wait to a viewer: it does not stop and start.
        var still = 0
        screen.pass(200) { if (!screen.shows("buffering")) still++ }
        screen.surfaceMade()
        assertTrue(screen.until(15_000) { if (!screen.shows("buffering") && (screen.lib.loads == 0 || screen.session.ui.buffering)) still++; screen.session.position.positionSec > 0 })
        assertEquals("looks without the spinner in between", 0, still)
        screen.pass(1_000)
        assertFalse("and with the picture it is gone", screen.shows("buffering"))
    }

    /**
     * Making the player holds the main thread, and a press that came meanwhile is heard
     * before the next frame is drawn: the page went without ever having heard of the player
     * it had just made, and mpv and the system's media controls of it stayed for good.
     */
    @Test fun aPlayerMadeAsAnotherEpisodeIsPressedEndsWithItsPage() {
        screen.page()
        screen.theMomentThereIsAPlayer()
        val first = MPVLib.newest()
        screen.dock.open("e2", "Episode 2")
        assertTrue("the episode pressed has its player", screen.until(10_000) { screen.app.remote.activePlayer?.itemId == "e2" })
        assertTrue("and the one before it has ended", screen.until(5_000) { first.destroyed })
    }

    /** The TV's player opens on a page of its own, and its file is asked for a moment later (its facts, its fonts). */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun theTvTurnsBeforeTheFileIsAskedFor() {
        screen.tv(playing = false)
        screen.pass(1_000)
        assertEquals(0, screen.lib.loads)
        assertTrue("the file is still to be asked for: it turns", screen.shows("buffering"))
        screen.surfaceMade()
        assertTrue(screen.until(15_000) { screen.lib.loads > 0 && !screen.session.ui.buffering && screen.session.position.positionSec > 0 })
        screen.pass(1_000)
        assertFalse("and with the picture it is gone", screen.shows("buffering"))
    }
}
