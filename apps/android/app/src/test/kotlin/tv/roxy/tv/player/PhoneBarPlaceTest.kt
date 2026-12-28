package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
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

    private fun show(full: Boolean, card: Boolean = false) {
        val state = PlayerUiState(
            title = "One", subtitle = "Show  S01E01", durationSec = 1440.0, fullscreen = full, hasNext = true, nextCardShown = card,
            segments = listOf(MediaSegment("intro", 90_000, 180_000)), chapters = listOf(ChapterMark(0.0, "Prologue"), ChapterMark(90.0, "Opening")),
        )
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) { // (a picture: white icons do not show on a white window)
                Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    PlayerControls(state = state, position = { PlayerPosition(95.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
                    if (card) NextEpisodeCard(NextCard("S01E02  Next", null, 8), onPlayNow = {}, onDismiss = {}, compact = !full, pageHost = true)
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
