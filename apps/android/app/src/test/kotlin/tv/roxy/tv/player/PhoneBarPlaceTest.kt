package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MediaSegment

/**
 * Where the phone's bar is (2026-12-28): it lay ten dp over the phone's bottom edge, out of a
 * thumb's reach and in the strip where a slide is Android's own (from one app to another). It
 * stands well above it now, tall enough to a finger, and nothing else stands on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w915dp-h412dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneBarPlaceTest {
    @get:Rule val compose = createComposeRule()

    private val dp get() = compose.density.density
    private val seeks = mutableListOf<Double>()
    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) { seeks += seconds }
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

    private var controls by mutableStateOf(true)
    private var asked = 0
    private fun show(full: Boolean, card: Boolean = false) {
        val state = PlayerUiState(
            title = "One", subtitle = "Show  S01E01", durationSec = 1440.0, fullscreen = full, hasNext = true, nextCardShown = card,
            segments = listOf(MediaSegment("intro", 90_000, 180_000)), chapters = listOf(ChapterMark(0.0, "Prologue"), ChapterMark(90.0, "Opening")),
        )
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) { // (a picture: white icons do not show on a white window)
                Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    PlayerControls(state = state, position = { PlayerPosition(95.0) }, visible = controls, sheet = Sheet.None, onSheet = {}, onInteraction = { asked++ }, actions = actions)
                    if (card) NextEpisodeCard(NextCard("S01E02  Next", null, 8), onPlayNow = {}, onDismiss = {}, compact = !full, controls = controls)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun box(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun words(text: String): Rect = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    @Test fun inFullScreenItStandsAboveTheEdge() {
        show(full = true)
        val bar = box("seek-bar")
        assertTrue("a finger's height: ${bar.height / dp}", bar.height >= 48 * dp - 1)
        assertTrue("its grip ends above the system's strip: ${412 - bar.bottom / dp}", bar.bottom <= (412 - 24) * dp + 1)
        assertTrue("in from the sides: ${bar.left / dp}, ${915 - bar.right / dp}", bar.left >= 20 * dp && bar.right <= (915 - 20) * dp)
        assertTrue("the times are over it", words("1:35").bottom <= bar.top + 1 && words("24:00").bottom <= bar.top + 1)
        assertTrue("Skip clear of the times", words("Skip intro").bottom < words("24:00").top)
    }

    @Test @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun inTheSmallPlayerNothingStandsOnIt() {
        show(full = false)
        val bar = box("seek-bar")
        assertTrue("${bar.height / dp}", bar.height >= 32 * dp - 1)
        assertTrue("the times are over it", words("1:35").bottom <= bar.top + 1)
        assertTrue("Skip clear of the times", words("Skip intro").bottom < words("24:00").top)
    }

    @Test fun theNextEpisodesCardIsClearOfIt() {
        show(full = true, card = true)
        assertTrue(box("next-card").bottom < words("24:00").top)
    }

    // Skip and the card had one place, just above where the bar is, whether the bar was there or
    // not: with the controls away they floated in the picture over nothing, a quarter of the way up
    // (seen on the owner's phone; the TV's had been put right two days before).
    private fun inTheCornerAndUpForTheBar(corner: Float, foot: Float, side: Float, what: () -> Rect) {
        val up = what()
        assertTrue("clear of the times: ${up.bottom / dp}", up.bottom < words("24:00").top)
        assertTrue("right above them, not far up: ${(words("24:00").top - up.bottom) / dp}", words("24:00").top - up.bottom < 16 * dp)
        controls = false
        compose.waitForIdle()
        val alone = what()
        assertEquals("the same right edge", up.right, alone.right, 1f)
        assertEquals("in the corner: from the side", corner, side - alone.right / dp, 0.6f)
        assertEquals("as far from the foot", corner, foot - alone.bottom / dp, 0.6f)
        controls = true
        compose.waitForIdle()
        assertEquals("and up again", up.bottom, what().bottom, 1f)
    }

    @Test fun skipStandsInTheCornerAndGoesUpForTheBar() { show(full = true); inTheCornerAndUpForTheBar(32f, foot = 412f, side = 915f) { box("skip") } }
    @Test fun soDoesTheNextEpisodesCard() { show(full = true, card = true); inTheCornerAndUpForTheBar(32f, foot = 412f, side = 915f) { box("next-card") } }
    @Test @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun soDoesSkipInTheSmallPlayer() { show(full = false); inTheCornerAndUpForTheBar(10f, foot = 412f * 9 / 16, side = 412f) { box("skip") } }
    @Test @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun soDoesTheCardInTheSmallPlayer() { show(full = false, card = true); inTheCornerAndUpForTheBar(10f, foot = 412f * 9 / 16, side = 412f) { box("next-card") } }

    // The controls came up over the first seconds after every opening skipped.
    @Test fun skipLeavesTheControlsWhereTheyAre() {
        show(full = true)
        controls = false
        compose.waitForIdle()
        asked = 0
        compose.onNodeWithTag("skip").performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertEquals(listOf(180.0), seeks)
        assertEquals("nothing called them", 0, asked)
        controls = true
        compose.waitForIdle()
        asked = 0 // (their own coming asks once)
        compose.onNodeWithTag("skip").performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertEquals("with them there, they stay for it", 1, asked)
    }

    /** Skip's ground is the same with the controls there as without them: their shade lay over it, as if it stood behind the bar. */
    @Test fun skipIsDrawnOverTheControlsShade() {
        fun ground() = compose.onNodeWithTag("skip").captureToImage().toPixelMap().let { it[(8 * dp).toInt(), it.height / 2] }
        show(full = true)
        val with = ground()
        controls = false
        compose.waitForIdle()
        val without = ground()
        assertEquals(without.red, with.red, 0.04f)
    }

    /** A finger looks for a place on the bar: its preview has the room over the bar's end to itself. */
    @Test fun skipStepsAsideForThePreview() {
        show(full = true)
        fun words() = compose.onNodeWithTag("skip").captureToImage().toPixelMap().let { px -> (0 until px.width step 2).any { x -> (0 until px.height step 2).any { y -> px[x, y].let { it.red > 0.9f && it.green > 0.9f && it.blue > 0.9f } } } }
        assertTrue(words())
        compose.onNodeWithTag("seek-bar").performTouchInput { down(center); moveBy(Offset(120f, 0f)); moveBy(Offset(-900f, 0f)) }
        compose.waitForIdle()
        assertFalse("not beside it", words())
        compose.onNodeWithTag("seek-bar").performTouchInput { up() }
        compose.waitForIdle()
        assertTrue("and is back", words())
    }

    /** White of the three buttons in the middle of the picture. */
    private fun buttonsSeen(): Boolean {
        val px = compose.onNodeWithTag("transport").captureToImage().toPixelMap()
        return (0 until px.width step 3).any { x -> (0 until px.height step 3).any { y -> px[x, y].let { it.red > 0.9f && it.green > 0.9f && it.blue > 0.9f } } }
    }

    @Test fun theButtonsStepAsideForThePreview() {
        show(full = true)
        assertTrue(buttonsSeen())
        compose.onNodeWithTag("seek-bar").performTouchInput { down(center); moveBy(Offset(120f, 0f)); moveBy(Offset(500f, 0f)) }
        compose.waitForIdle()
        val preview = box("seek-preview")
        assertTrue("the preview is over the times", preview.bottom <= words("24:00").top + 1)
        assertFalse("the buttons are not under it", buttonsSeen())
        compose.onNodeWithTag("seek-bar").performTouchInput { up() }
        compose.waitForIdle()
        assertTrue("and are back", buttonsSeen())
        assertEquals(1, seeks.size)
    }
}
