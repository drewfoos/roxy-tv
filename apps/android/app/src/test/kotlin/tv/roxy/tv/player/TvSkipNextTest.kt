package tv.roxy.tv.player

import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.data.PlayerSettings

/**
 * The TV's Skip button and the next episode's card under the remote (the owner, 2026-12-28:
 * both felt wrong beside other players). Back said "no, thanks" to them and left the player;
 * a skip put the whole control bar over the first seconds after it; Skip was gone for good
 * after its twenty seconds; and the card stood in the controls, the remote belonging to both.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TvSkipNextTest {
    private var shows = PlayerScreen.Shows()
    private var screen: PlayerScreen? = null
    @After fun tearDown() { screen?.close() }

    private fun screen(settings: PlayerSettings = PlayerSettings()) = PlayerScreen(shows, settings).also { screen = it }
    private fun PlayerScreen.seeks() = lib.calls.filter { it.kind == "command" && it.name == "seek" }.map { (it.value as List<*>)[1].toString().toDouble() }
    private val PlayerScreen.at get() = session.position.positionSec
    private fun PlayerScreen.focused(what: String) = assertTrue("the remote is on $what: ${focus()}", what in focus().orEmpty())

    /** In the opening, a few seconds after Skip came, with nothing else on the screen. */
    private fun opening(settings: PlayerSettings = PlayerSettings()): PlayerScreen {
        val s = screen(settings).tv(start = 86)
        assertTrue(s.until(15_000) { s.shows("tv-skip") })
        s.pass(4_500)
        assertFalse("nothing else is up", s.session.controlsVisible)
        s.focused("Skip intro")
        return s
    }

    /** The credits have begun and the card is up. */
    private fun credits(settings: PlayerSettings = PlayerSettings(nextCard = true)): PlayerScreen {
        val s = screen(settings).tv(start = 1340)
        assertTrue(s.until(20_000) { s.shows("next-card") })
        s.pass(300)
        return s
    }

    @Test fun backPutsSkipAwayAndTheNextOneLeaves() {
        val s = opening()
        s.key(KeyEvent.KEYCODE_BACK); s.pass(400)
        assertFalse("the video plays on", s.gone)
        assertFalse("Skip is away", s.shows("tv-skip"))
        assertTrue("nothing was skipped", s.seeks().isEmpty())
        s.pass(3_000)
        assertFalse("and stays away", s.shows("tv-skip"))
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue(s.gone)
    }

    @Test fun theOpeningIsSkippedAndNothingComesUp() {
        val s = opening()
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(180.0, s.seeks().single(), 0.5)
        s.lib.say("time-pos", 180.0); s.pass(500)
        assertFalse("no control bar over what comes after it", s.session.controlsVisible || s.shows("seek-bar"))
        assertFalse(s.shows("tv-skip"))
        s.pass(3_000)
        assertFalse(s.shows("seek-bar"))
    }

    @Test fun skipIsThereAgainWithTheControls() {
        val s = opening()
        assertTrue("gone by itself after a while", s.until(30_000) { !s.shows("tv-skip") })
        assertTrue("the opening goes on", s.at < 150)
        s.key(KeyEvent.KEYCODE_DPAD_UP); s.pass(300)
        assertTrue("there with the controls", s.shows("tv-skip"))
        assertEquals("the remote is the bar's", "seek-bar", s.focus())
        s.key(KeyEvent.KEYCODE_DPAD_UP)
        s.focused("Skip intro")
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(180.0, s.seeks().single(), 0.5)
        s.lib.say("time-pos", 180.0); s.pass(500)
        assertEquals("then the bar has it", "seek-bar", s.focus())
    }

    @Test fun putAwayItIsThereWithTheControlsToo() {
        val s = opening()
        s.key(KeyEvent.KEYCODE_BACK); s.pass(400)
        s.key(KeyEvent.KEYCODE_DPAD_UP); s.pass(300)
        assertTrue(s.shows("tv-skip"))
        assertEquals("seek-bar", s.focus())
        s.pass(5_000)
        assertFalse("and goes with them", s.shows("tv-skip") || s.shows("seek-bar"))
        // The next time this opening is played it offers itself again.
        s.session.actions.seekTo(20.0); s.lib.say("time-pos", 20.0); s.pass(1_000)
        s.lib.say("time-pos", 91.0); s.pass(1_000)
        assertTrue(s.shows("tv-skip"))
    }

    // The controls went and left Skip standing with the remote nowhere: OK brought them back.
    @Test fun theRemoteIsOnSkipAgainWhenTheControlsGo() {
        val s = opening()
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT); s.pass(100)
        assertEquals("seek-bar", s.focus())
        s.key(KeyEvent.KEYCODE_BACK); s.pass(300)
        assertFalse(s.shows("seek-bar"))
        s.focused("Skip intro")
    }

    @Test fun backPutsTheCardAwayAndTheCreditsPlayOn() {
        val s = credits()
        s.key(KeyEvent.KEYCODE_BACK); s.pass(400)
        assertFalse("the video plays on", s.gone)
        assertFalse(s.shows("next-card"))
        assertFalse("nor does Skip take its place", s.shows("tv-skip"))
        assertFalse("nor the controls", s.shows("seek-bar"))
        s.pass(20_000)
        assertEquals("nothing counts on", "e1", s.session.itemId)
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue("the next one leaves", s.gone)
    }

    @Test fun theCardHasTheScreenToItself() {
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 1340)
        assertTrue(s.until(20_000) { s.at > 1348 })
        s.key(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("the controls are up as the credits begin", s.shows("seek-bar"))
        assertTrue(s.until(5_000) { s.shows("next-card") })
        s.pass(300)
        assertFalse("they make way", s.shows("seek-bar"))
        s.focused("Play now")
        for (k in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)) { s.key(k); s.focused("Play now"); assertFalse(s.shows("seek-bar")) }
        repeat(2) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT); s.focused("Watch credits") }
        assertNull("no place was looked for", s.session.position.scrubSec)
        s.key(KeyEvent.KEYCODE_DPAD_LEFT)
        s.focused("Play now")
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(s.until(5_000) { s.session.itemId == "e2" })
    }

    @Test fun onWatchCreditsNothingCountsDown() {
        val s = credits()
        assertTrue(s.texts().any { it.startsWith("Next episode in") })
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertNull(s.session.nextCard?.secondsLeft)
        s.pass(25_000)
        assertEquals("e1", s.session.itemId)
        assertTrue("the card waits", s.shows("next-card"))
        s.key(KeyEvent.KEYCODE_DPAD_CENTER); s.pass(400)
        assertFalse(s.shows("next-card"))
        assertFalse(s.gone)
    }

    @Test fun fifteenSecondsFromTheCreditsStart() {
        val s = credits()
        val from = s.at
        assertEquals(1350.0, from, 2.0)
        assertTrue(s.until(30_000) { s.session.itemId == "e2" })
        assertEquals("the credits played for", 15.0, (s.at.takeIf { s.session.itemId == "e1" } ?: (from + 15)) - from, 2.0)
    }

    // With nothing said of the credits the card came 15 s before the end and counted 10: the
    // episode's last five seconds were never seen.
    @Test fun withoutCreditsMarkedTheCountRunsToTheEnd() {
        shows = PlayerScreen.Shows(outro = false)
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 1418)
        assertTrue(s.until(20_000) { s.shows("next-card") })
        assertEquals("what is left of it", PlayerScreen.EPISODE_SEC - s.at, s.session.nextCard!!.secondsLeft!!.toDouble(), 1.6)
        var last = 0.0
        s.until(30_000) { if (s.session.itemId == "e1") last = maxOf(last, s.at); s.session.itemId == "e2" }
        assertEquals("e2", s.session.itemId)
        assertTrue("played to its end: $last", last > PlayerScreen.EPISODE_SEC - 2)
    }

    // Sent to just before the end, the card counts what is left and not fifteen seconds more.
    @Test fun aCardThatComesLateCountsWhatIsLeft() {
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 600)
        s.pass(5_000)
        s.session.actions.seekTo(1432.0); s.lib.say("time-pos", 1432.0)
        assertTrue(s.until(5_000) { s.session.nextCard != null })
        assertTrue("${s.session.nextCard}", s.session.nextCard!!.secondsLeft!! <= 9)
    }

    @Test fun pausedUnderTheCardItSaysSo() {
        val s = credits()
        s.key(KeyEvent.KEYCODE_MEDIA_PAUSE); s.pass(500)
        assertTrue("it stands, and says so", s.shows("tv-paused"))
        assertFalse(s.shows("seek-bar"))
        s.focused("Play now")
        val left = s.session.nextCard?.secondsLeft
        s.pass(10_000)
        assertEquals("the count stands too", left!!.toDouble(), s.session.nextCard!!.secondsLeft!!.toDouble(), 1.0)
        s.key(KeyEvent.KEYCODE_BACK); s.pass(400)
        assertFalse(s.shows("next-card"))
        assertEquals("the controls are there to go on with", "seek-bar", s.focus())
    }

    // The credits of some shows end with fifteen seconds of preview: the file was over a moment before
    // the count was, mpv stopped on its last picture, and that was taken for a pause. The big pause
    // mark came up, then the whole bar, and stood over the next episode's first seconds.
    @Test fun theFileEndsBeforeTheCountAndTheNextOneJustBegins() {
        for (first in listOf(false, true)) for (card in listOf(true, false)) {
            shows = PlayerScreen.Shows()
            val s = screen(PlayerSettings(nextCard = card)).tv(start = 1426).also { it.pausesFirst = first }
            assertTrue(s.until(5_000) { s.at > 1427 })
            if (s.session.controlsVisible) s.key(KeyEvent.KEYCODE_BACK)
            s.pass(500)
            var next = 0L
            var t = 0L
            while (next < 6_000 && t < 60_000) {
                assertFalse("$first $card: a pause mark at ${s.session.itemId} ${s.at}", s.shows("tv-paused"))
                assertFalse("$first $card: the bar at ${s.session.itemId} ${s.at}", s.shows("seek-bar") || s.session.controlsVisible)
                assertFalse("$first $card: said to be paused", s.session.ui.paused)
                s.pass(50); t += 50
                if (s.session.itemId == "e2") next += 50
            }
            assertEquals("e2", s.session.itemId)
            assertTrue("it plays: ${s.at}", s.at > 3)
            s.close()
        }
    }

    // Autoplay off: the last picture stands there for the card alone, and went on standing
    // when the card was put away.
    @Test fun putAwayAtTheVeryEndThePlayerCloses() {
        val s = credits(PlayerSettings(nextCard = true, autoplay = false))
        assertNull("nothing counts", s.session.nextCard?.secondsLeft)
        assertTrue(s.until(120_000) { s.lib.getPropertyBoolean("eof-reached") == true })
        s.pass(1_000)
        assertTrue("the card stays", s.shows("next-card") && !s.gone)
        assertTrue("nothing goes on by itself: it stands, and is said to", s.session.ui.paused)
        s.key(KeyEvent.KEYCODE_BACK); s.pass(500)
        assertTrue("nothing is left to see", s.gone)
    }

    @Test fun theCardWaitsForAnOpenListAndHasTheRemoteAfterIt() {
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 1345)
        s.key(KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK)
        assertTrue(s.until(15_000) { s.shows("next-card") })
        s.pass(500) // (as long as it takes to ask for the remote)
        assertEquals("the list stays", Sheet.Audio, s.session.sheet)
        assertFalse("and keeps the remote: ${s.focus()}", "Play now" in s.focus().orEmpty())
        s.key(KeyEvent.KEYCODE_BACK); s.key(KeyEvent.KEYCODE_BACK); s.pass(300)
        assertEquals(Sheet.None, s.session.sheet)
        s.focused("Play now")
        assertFalse(s.shows("seek-bar"))
    }
}
