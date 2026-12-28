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
 * Looking for a place on the bar with the TV's remote (the owner, 2026-12-28, beside the
 * YouTube app on the same TV): the video stands while the dot is moved and goes nowhere until
 * OK; Back goes on from where it was. It used to go there by itself 0.65 s after the last
 * press, so every place somebody stopped to look at was loaded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TvScrubTest {
    private val shows = PlayerScreen.Shows()
    private var screen: PlayerScreen? = null
    private fun screen(settings: PlayerSettings = PlayerSettings()) = PlayerScreen(shows, settings).also { screen = it }
    @After fun tearDown() { screen?.close() }

    private fun PlayerScreen.seeks() = lib.calls.filter { it.kind == "command" && it.name == "seek" }.map { (it.value as List<*>)[1].toString().toDouble() }
    private val PlayerScreen.at get() = session.position.positionSec
    private val PlayerScreen.to get() = session.position.scrubSec
    private fun PlayerScreen.standing(): PlayerScreen { val was = at; pass(3_000); assertEquals("the video stands", was, at, 0.0); return this }
    private fun PlayerScreen.playing(): PlayerScreen { val was = at; pass(1_000); assertTrue("the video plays on: $was, $at", at > was + 0.5); return this }

    /** An episode that has been playing for a while, with nothing over it. */
    private fun watching(start: Int = 300, settings: PlayerSettings = PlayerSettings()) = screen(settings).tv(start = start).also { it.pass(5_000); assertFalse("nothing over it", it.session.controlsVisible) }

    @Test fun theFirstPressOnlyShowsTheBar() {
        val s = watching()
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("seek-bar", s.focus())
        assertNull("no other place is looked at", s.to)
        s.playing()
        s.pass(5_000)
        assertFalse("and it goes again", s.session.controlsVisible)
        assertTrue("nothing was sought", s.seeks().isEmpty())
    }

    @Test fun theVideoWaitsForOk() {
        val s = watching()
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        val from = s.at
        repeat(3) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("three steps on", from + 30, s.to!!, 0.5)
        assertTrue(s.shows("seek-preview"))
        s.standing(); s.pass(20_000)
        assertTrue("however long it takes: ${s.seeks()}", s.seeks().isEmpty())
        assertTrue("and the bar stays", s.shows("seek-preview"))
        val there = s.to!!
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("one seek, there", there, s.seeks().single(), 0.01)
        assertFalse("the controls go with it", s.session.controlsVisible)
        assertFalse(s.shows("seek-preview"))
        s.lib.say("time-pos", there); s.settle()
        s.playing()
    }

    @Test fun backGoesOnFromWhereItWas() {
        val s = watching()
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(4) { s.key(KeyEvent.KEYCODE_DPAD_LEFT) }
        val stood = s.standing().at
        s.key(KeyEvent.KEYCODE_BACK)
        assertNull(s.to)
        assertFalse(s.shows("seek-preview"))
        assertEquals("the remote is still on the bar", "seek-bar", s.focus())
        assertTrue("from there: $stood, ${s.at}", s.at - stood < 1)
        s.playing()
        assertTrue("nothing was sought", s.seeks().isEmpty())
        s.key(KeyEvent.KEYCODE_BACK)
        assertFalse("the next Back is the controls'", s.session.controlsVisible || s.gone)
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue("and the one after leaves", s.gone)
    }

    @Test fun ofAPausedVideoOkPlaysAndBackLeavesItPaused() {
        val s = watching()
        s.key(KeyEvent.KEYCODE_MEDIA_PAUSE)
        assertTrue(s.session.ui.paused)
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        s.key(KeyEvent.KEYCODE_BACK)
        s.standing()
        assertTrue("paused as before", s.session.ui.paused)
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, s.seeks().size)
        s.playing()
    }

    @Test fun nothingElseIsReachedMeanwhile() {
        val s = watching()
        repeat(2) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        for (k in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) { s.key(k); assertEquals("seek-bar", s.focus()) }
        s.standing()
        s.key(KeyEvent.KEYCODE_BACK)
        s.key(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("and is again after: ${s.focus()}", s.focus() != "seek-bar")
    }

    // Skip has the remote when an intro begins: Left and Right were its own then, and the bar
    // was not to be had without Down.
    @Test fun theBarIsReachedPastSkip() {
        val s = screen().tv(start = 85)
        assertTrue(s.until(15_000) { s.shows("tv-skip") })
        s.pass(5_000)
        assertFalse(s.session.controlsVisible)
        assertTrue("Skip has the remote: ${s.focus()}", "Skip intro" in s.focus().orEmpty())
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT); s.pass(100)
        assertEquals("seek-bar", s.focus())
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(s.to != null)
    }

    // The rewind key while the remote is on a button: OK pressed that button.
    @Test fun okGoesThereWhateverHadTheRemote() {
        val s = watching()
        s.key(KeyEvent.KEYCODE_DPAD_UP); s.key(KeyEvent.KEYCODE_DPAD_UP); s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("on a button: ${s.focus()}", s.focus() != "seek-bar" && s.to == null)
        s.key(KeyEvent.KEYCODE_MEDIA_REWIND)
        s.pass(100)
        val there = s.to!!
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(there, s.seeks().single(), 0.01)
        assertEquals(Sheet.None, s.session.sheet)
    }

    @Test fun playGoesThereAndPauseDoesNot() {
        val s = watching()
        repeat(2) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        s.key(KeyEvent.KEYCODE_MEDIA_PAUSE)
        assertTrue("still looking", s.to != null && s.seeks().isEmpty())
        s.key(KeyEvent.KEYCODE_BACK)
        s.standing()
        assertTrue("a pause of the viewer's holds", s.session.ui.paused)
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        s.key(KeyEvent.KEYCODE_MEDIA_PLAY)
        assertEquals(1, s.seeks().size)
        s.playing()
    }

    @Test fun aListOpenedGivesItUp() {
        val s = watching()
        repeat(2) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        s.key(KeyEvent.KEYCODE_CAPTIONS)
        assertEquals(Sheet.Subtitles, s.session.sheet)
        assertNull(s.to)
        s.playing()
        assertTrue(s.seeks().isEmpty())
    }

    @Test fun theNextEpisodeWaitsWhileAPlaceIsLookedFor() {
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 1345)
        assertTrue(s.until(15_000) { s.shows("next-card") })
        s.key(KeyEvent.KEYCODE_BACK); s.pass(200)
        s.key(KeyEvent.KEYCODE_MEDIA_REWIND)
        val left = s.session.nextCard?.secondsLeft
        s.pass(15_000)
        assertEquals("e1", s.session.itemId)
        assertEquals(left, s.session.nextCard?.secondsLeft)
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue("and goes on after", s.until(15_000) { s.session.itemId == "e2" })
    }

    // The app is left with a place on the bar nobody said to go to.
    @Test fun leavingGivesItUp() {
        val s = watching()
        repeat(4) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        val stood = s.at
        s.session.onStop(); s.settle()
        assertTrue(s.seeks().isEmpty())
        assertEquals(stood, s.at, 0.5)
        assertTrue(s.session.ui.paused)
    }

    @Test fun aStreamLostMeanwhileStandsUntilOk() {
        val s = watching()
        repeat(4) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        val loads = s.lib.loads
        val there = s.to!!
        s.streamDrops()
        assertTrue("opened again", s.until(30_000) { s.lib.loads > loads })
        s.pass(2_000)
        assertEquals("still looking at the same place", there, s.to!!, 0.01)
        assertTrue("and standing", s.lib.getPropertyBoolean("pause") == true)
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("sought there", there, s.seeks().last(), 0.01)
        s.lib.say("time-pos", there); s.settle()
        s.playing()
    }

    // "Play on" from the phone shows a video that stands: Play there means the video as it is.
    @Test fun playedOnFromAnotherDeviceItGoesOnWhereItStood() {
        val s = watching()
        repeat(4) { s.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        s.session.remoteToggle(); s.pass(100)
        assertNull(s.to)
        s.playing()
        assertTrue(s.seeks().isEmpty())
    }
}
