package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where the D-pad takes the focus around the TV player's Skip button and next-episode card. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPlayerFocusTest {
    @get:Rule val compose = createComposeRule()

    private val did = mutableListOf<String>()
    private val actions = object : PlayerActions {
        override fun togglePause() { did += "pause" }
        override fun seekTo(seconds: Double) { did += "seek" }
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) {}
        override fun selectAudio(id: Int) {}
        override fun setSpeed(speed: Double) { did += "speed" }
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() { did += "next" }
        override fun back() {}
        override fun openDetails() { did += "details" }
    }
    private val intro = PlayerUiState(title = "T", subtitle = "S  S01E14", durationSec = 1421.0, fullscreen = null, hasNext = true,
        segments = listOf(tv.roxy.tv.api.MediaSegment("intro", 90_000, 180_000)))

    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() } }

    // Found in review of 0.6.44: Skip moved in from the screen's edge, and from then a second
    // Right press went to the top bar's Next episode icon. OK there ended the episode.
    @Test fun rightFromSkipStaysOnSkip() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) { PlayerControls(state = intro, position = { PlayerPosition(95.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions) }
        }
        compose.waitForIdle()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionCenter))
        assertEquals("OK after Right, Right is still Skip", listOf("seek"), did)
    }

    // The same from the card's last button.
    @Test fun rightFromWatchCreditsStaysOnTheCard() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                PlayerControls(state = intro.copy(nextCardShown = true), position = { PlayerPosition(95.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
                TvNextEpisode(NextCard("S01E15  Next", null, 8), onPlayNow = { did += "play now" }, onDismiss = { did += "credits" })
            }
        }
        compose.waitForIdle()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionRight, Key.DirectionCenter))
        assertEquals("OK after going right is Watch credits", listOf("credits"), did)
    }

    // Skip took the focus away with it (pressed, or the intro ended): OK did nothing until
    // the controls hid and came back. The seek bar has it now: OK there is play/pause.
    @Test fun theSeekBarHasTheFocusWhenSkipLeaves() {
        var at by mutableStateOf(PlayerPosition(95.0))
        compose.setContent {
            Box(Modifier.fillMaxSize()) { PlayerControls(state = intro, position = { at }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions) }
        }
        compose.waitForIdle()
        at = PlayerPosition(181.0)
        compose.waitForIdle()
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf("pause"), did)
    }

    // The next episode's card came up over an open list and took the remote: OK on the row
    // the viewer was on ended the episode.
    @Test fun theNextCardDoesNotTakeAnOpenListsFocus() {
        var sheet by mutableStateOf(Sheet.Speed)
        var card by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                PlayerControls(state = intro.copy(nextCardShown = card), position = { PlayerPosition(1400.0) }, visible = true, sheet = sheet, onSheet = { sheet = it }, onInteraction = {}, actions = actions)
                TvNextEpisode(if (card) NextCard("S01E15  Next", null, 8) else null, onPlayNow = { did += "play now" }, onDismiss = { did += "credits" }, sheetOpen = sheet != Sheet.None)
            }
        }
        compose.waitForIdle()
        card = true
        compose.waitForIdle()
        val panel = compose.onNodeWithText("Playback speed").getUnclippedBoundsInRoot()
        val shown = compose.onNodeWithTag("next-card").getUnclippedBoundsInRoot()
        assertTrue("beside the list, not on it: ${shown.right} and ${panel.left}", shown.right < panel.left)
        press(listOf(Key.DirectionCenter))
        assertEquals("OK is the list's", listOf("speed"), did)
        assertEquals("which closed", Sheet.None, sheet)
        press(listOf(Key.DirectionCenter))
        assertEquals("and the card has the remote now", listOf("speed", "play now"), did)
    }

    // "Watch credits": the card went with the focus on it, Android gave it to the first thing
    // on the page, "Go to Details", and the next OK left the player.
    @Test fun theSeekBarHasTheFocusWhenTheCardLeaves() {
        var card by mutableStateOf(true)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                PlayerControls(state = intro.copy(nextCardShown = card), position = { PlayerPosition(1400.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
                TvNextEpisode(if (card) NextCard("S01E15  Next", null, 8) else null, onPlayNow = { did += "play now" }, onDismiss = { did += "credits"; card = false })
            }
        }
        compose.waitForIdle()
        press(listOf(Key.DirectionRight, Key.DirectionCenter, Key.DirectionCenter))
        assertEquals("OK after it is play/pause", listOf("credits", "pause"), did)
    }

    // Play/Pause with the card up: the controls came and took the remote from it. They stay
    // away under it now; that the video stands still is said.
    @Test fun theControlsLeaveTheCardItsFocus() {
        var visible by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                PlayerControls(state = intro.copy(nextCardShown = true, paused = true), position = { PlayerPosition(1400.0) }, visible = visible, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
                TvNextEpisode(NextCard("S01E15  Next", null, 8), onPlayNow = { did += "play now" }, onDismiss = {})
            }
        }
        compose.waitForIdle()
        visible = true
        compose.waitForIdle()
        compose.onNodeWithText("Go to Details").assertDoesNotExist()
        compose.onNodeWithTag("tv-paused", useUnmergedTree = true).assertIsDisplayed()
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf("play now"), did)
    }

    // The episode moves on with its chapters listed: the list was left empty, with nothing
    // on it to press and no focus anywhere.
    @Test fun theChaptersListGoesWithItsEpisode() {
        var sheet by mutableStateOf(Sheet.Chapters)
        var state by mutableStateOf(intro.copy(segments = emptyList(), chapters = listOf(ChapterMark(0.0, "Prologue"), ChapterMark(300.0, "Part A"))))
        compose.setContent {
            Box(Modifier.fillMaxSize()) { PlayerControls(state = state, position = { PlayerPosition(10.0) }, visible = true, sheet = sheet, onSheet = { sheet = it }, onInteraction = {}, actions = actions) }
        }
        compose.waitForIdle()
        state = state.copy(title = "U", subtitle = "S  S01E15", chapters = emptyList())
        compose.waitForIdle()
        assertEquals("the empty list closes", Sheet.None, sheet)
        press(listOf(Key.DirectionCenter))
        assertEquals("and the seek bar has the remote", listOf("pause"), did)
    }

    // Next pressed with the last episode after it (or gone for as long as the server was asked
    // what follows, before 2026-12-27): the button went with the focus on it, "Go to Details"
    // got it, and the next OK left the player.
    @Test fun theSeekBarHasTheFocusWhenNextLeaves() {
        var more by mutableStateOf(true)
        compose.setContent {
            Box(Modifier.fillMaxSize()) { PlayerControls(state = intro.copy(hasNext = more, segments = emptyList()), position = { PlayerPosition(300.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions) }
        }
        compose.waitForIdle()
        // (The seek bar takes Right for itself: the button is given the focus as Up and Right would.)
        compose.onNodeWithContentDescription("Next episode").onParent().requestFocus()
        compose.waitForIdle()
        press(listOf(Key.DirectionCenter))
        assertEquals("the remote is on Next", listOf("next"), did)
        more = false
        compose.waitForIdle()
        press(listOf(Key.DirectionCenter))
        assertEquals("OK after it is play/pause", listOf("next", "pause"), did)
    }
}
