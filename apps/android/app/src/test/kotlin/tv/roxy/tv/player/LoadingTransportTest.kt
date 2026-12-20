package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * While a video loads on the phone the spinner and Pause were drawn over each other in the
 * middle of the picture (the controls are up at the start). As YouTube's: a video opens with
 * its controls away, and with them up the spinner stands where Pause is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class LoadingTransportTest {
    @get:Rule val compose = createComposeRule()

    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) {}
        override fun selectAudio(id: Int) {}
        override fun setSpeed(speed: Double) {}
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() {}
        override fun back() {}
    }

    private fun show(spinning: Boolean, fullscreen: Boolean = false) {
        val state = PlayerUiState(title = "Episode", durationSec = 1440.0, paused = false, buffering = spinning, fullscreen = fullscreen)
        compose.setContent { Box(Modifier.fillMaxSize()) { PlayerControls(state = state, position = { PlayerPosition(0.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions, spinning = spinning) } }
        compose.waitForIdle()
    }

    private fun spinners() = compose.onAllNodesWithTag("buffering").fetchSemanticsNodes().size
    private fun pauses() = compose.onAllNodesWithContentDescription("Pause").fetchSemanticsNodes().size + compose.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().size

    @Test fun whileItLoadsTheSpinnerStandsWherePauseIs() {
        show(spinning = true)
        assertEquals("one spinner", 1, spinners())
        assertEquals("and no Pause under it", 0, pauses())
        assertEquals("the -10 / +10 stay", 1, compose.onAllNodesWithContentDescription("Back 10 seconds").fetchSemanticsNodes().size)
    }

    @Test fun fullscreenToo() {
        show(spinning = true, fullscreen = true)
        assertEquals(1, spinners())
        assertEquals(0, pauses())
    }

    @Test fun playingItIsPauseAgain() {
        show(spinning = false)
        assertEquals(0, spinners())
        assertEquals(1, pauses())
    }

    @Test fun onThePhoneAVideoOpensWithItsControlsAway() {
        assertFalse("the page, upright", controlsAtStart(fullscreen = false))
        assertFalse("the page, fullscreen", controlsAtStart(fullscreen = true))
        assertTrue("the TV's player", controlsAtStart(fullscreen = null))
    }
}
