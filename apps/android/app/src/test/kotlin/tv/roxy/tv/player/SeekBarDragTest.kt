package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A finger on the phone's seek bar while the video under it changes: the length comes (the
 * file has loaded), goes to another measure (a lower quality, whose length is the server's
 * word and not mpv's), or is not known for a moment (a reconnect). The bar used to forget
 * the finger without letting go of its place: the dot stood where the finger had been, the
 * preview stayed up, and the controls never went.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SeekBarDragTest {
    @get:Rule val compose = createComposeRule()

    private val seeks = mutableListOf<Double>()
    private var kept = 0
    private var trickplay: TrickplayPreview? = null

    private companion object {
        /** What of a slide is not counted, in seconds of the 24 minutes (a finger's slop, some 12 dp of the bar), and room for rounding. */
        const val SLOP_S = 60.0
    }
    private var state by mutableStateOf(PlayerUiState(title = "One", subtitle = "Show  S01E01", durationSec = 1440.0, fullscreen = true))
    private var at by mutableStateOf(PlayerPosition(60.0))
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

    private fun show() {
        compose.setContent { Box(Modifier.fillMaxSize()) { PlayerControls(state = state, position = { at }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = { kept++ }, actions = actions, trickplay = trickplay) } }
        compose.waitForIdle()
    }

    private fun bar() = compose.onNodeWithTag("seek-bar")
    private fun previews() = compose.onAllNodesWithTag("seek-preview").fetchSemanticsNodes().size

    /**
     * The finger comes down at three quarters of the bar, far from the dot, and slides to its
     * end: a quarter of the bar on from where the video is.
     */
    private fun slideAQuarterOn() {
        bar().performTouchInput { down(Offset(width * 0.7f, centerY)); moveTo(Offset(width * 0.8f, centerY)); moveTo(Offset(width * 0.95f, centerY)) }
        compose.waitForIdle()
        assertEquals("the preview is up while the finger is on the bar", 1, previews())
    }

    /** Nothing of the drag is left: no preview, and the bar does not hold the controls up any more. */
    private fun letGo() {
        compose.waitForIdle()
        assertEquals("no preview left behind", 0, previews())
        val before = kept
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitForIdle()
        assertEquals("nothing holds the controls up", before, kept)
    }

    @Test fun theLengthOfALowerQualityComesUnderTheFinger() {
        show()
        slideAQuarterOn()
        state = state.copy(durationSec = 1441.5, qualityKey = "480")
        compose.waitForIdle()
        bar().performTouchInput { moveTo(Offset(width * 0.8f, centerY)); moveTo(Offset(width * 0.45f, centerY)); moveTo(Offset(width * 0.85f, centerY)); up() }
        letGo()
        assertEquals("one seek, as far on as the finger is", 1, seeks.size)
        // Back past the beginning the dot waits there, and goes on again with the finger: 0:00 and 40 % of the bar.
        assertEquals(0.4 * 1441.5, seeks.single(), 40.0)
    }

    @Test fun theLengthIsLostForAMomentUnderTheFinger() {
        show()
        slideAQuarterOn()
        state = state.copy(durationSec = 0.0, buffering = true)
        compose.waitForIdle()
        state = state.copy(durationSec = 1440.0)
        compose.waitForIdle()
        bar().performTouchInput { up() }
        letGo()
        assertEquals(1, seeks.size)
        assertEquals(420.0, seeks.single(), SLOP_S)
    }

    // As on YouTube (the owner, 2026-12-28): the bar does not take the video to the finger. A
    // tap that was not meant did that, and so did every slide that began away from the dot.
    @Test fun aFingerPutOnTheBarChangesNothing() {
        show()
        val before = kept
        bar().performTouchInput { down(Offset(width * 0.9f, centerY)) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3_100)
        compose.waitForIdle()
        assertEquals("no other place is shown", 0, previews())
        assertTrue("the controls stay while a finger is on the bar: $before, $kept", kept >= before + 2)
        bar().performTouchInput { up() }
        letGo()
        bar().performTouchInput { down(center); up() }
        letGo()
        assertTrue("nothing was sought: $seeks", seeks.isEmpty())
    }

    @Test fun oneSlideAfterAnotherGoesOnFromTheLast() {
        show()
        repeat(2) {
            slideAQuarterOn()
            bar().performTouchInput { up() }
            compose.waitForIdle()
            at = PlayerPosition(seeks.last()) // the session shows a seek as made at once
            compose.waitForIdle()
        }
        letGo()
        assertEquals(2, seeks.size)
        assertEquals(780.0, seeks.last(), 2 * SLOP_S)
    }

    @Test fun aFingerThatComesBackHasChangedItsMind() {
        show()
        // (Past the slop at the start, which is not counted: it comes back by as much as was.)
        var slop = 0f
        bar().performTouchInput { slop = viewConfiguration.touchSlop; down(center); moveBy(Offset(slop + 200f, 0f)); moveBy(Offset(-100f, 0f)); moveBy(Offset(-100f, 0f)) }
        compose.waitForIdle()
        assertEquals("the preview is up while the finger is on the bar", 1, previews())
        bar().performTouchInput { up() }
        letGo()
        assertTrue("nothing was sought: $seeks", seeks.isEmpty())
    }

    // Neither is a place in the video, and a thumb does not go down in a straight line.
    @Test fun aSwipeUpOrDownOverTheBarMovesNothing() {
        show()
        for (by in listOf(300f, -300f)) {
            bar().performTouchInput { down(Offset(width * 0.7f, centerY)); moveBy(Offset(0f, by / 3)); moveBy(Offset(30f, by / 3)); moveBy(Offset(110f, by / 3)); up() }
            letGo()
        }
        assertTrue("nothing was sought: $seeks", seeks.isEmpty())
    }

    // The bar keeps such a finger (the page under it is not put away), so it can still slide:
    // from where it turned, and only once it goes clearly sideways.
    @Test fun aFingerThatTurnsSidewaysSlidesFromThere() {
        show()
        bar().performTouchInput { down(Offset(width * 0.4f, centerY)); moveBy(Offset(0f, 150f)) }
        compose.waitForIdle()
        assertEquals("down is no slide", 0, previews())
        bar().performTouchInput { repeat(5) { moveBy(Offset(width * 0.05f, 0f)) }; up() }
        letGo()
        assertEquals(1, seeks.size)
        assertEquals("a quarter of the bar on", 420.0, seeks.single(), SLOP_S)
    }

    // The finger is on the first episode's bar when the second begins: what it lets go of is
    // not a place in the second.
    @Test fun theNextEpisodeBeginsUnderTheFinger() {
        show()
        slideAQuarterOn()
        state = state.copy(title = "Two", subtitle = "Show  S01E02")
        at = PlayerPosition(0.0)
        compose.waitForIdle()
        bar().performTouchInput { up() }
        letGo()
        assertTrue("the next episode was not sought: $seeks", seeks.isEmpty())
    }

    @Test fun aDragLikeAnyOther() {
        show()
        slideAQuarterOn()
        bar().performTouchInput { up() }
        letGo()
        assertEquals(1, seeks.size)
        assertEquals(420.0, seeks.single(), SLOP_S)
    }

    // Before anything is known of the file (its facts still on a slow line) the length was
    // taken for one second: a press in the middle of the bar asked for 0:00.5, and the
    // episode that was to go on at 10:00 began at its beginning.
    @Test fun aPressOnABarWithNoLengthSeeksNowhere() {
        state = state.copy(durationSec = 0.0, buffering = true)
        at = PlayerPosition(600.0)
        show()
        bar().performTouchInput { down(center); up() }
        compose.mainClock.advanceTimeBy(1_000)
        bar().performTouchInput { down(Offset(width / 4f, centerY)); moveTo(Offset(width * 0.4f, centerY)); moveTo(center); up() }
        letGo()
        assertTrue("nothing was sought: $seeks", seeks.isEmpty())
    }

    /** How far along the bar the colour of what was played reaches (0..1), read from the picture. */
    private fun drawnTo(): Float {
        val px = bar().captureToImage().toPixelMap()
        val y = px.height / 2
        val last = (0 until px.width).lastOrNull { x -> px[x, y].let { it.blue > 0.6f && it.blue - it.red > 0.25f } } ?: return 0f
        return last / px.width.toFloat()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDotIsWhereTheVideoIs() {
        at = PlayerPosition(720.0)
        show()
        assertEquals("half way", 0.5f, drawnTo(), 0.05f)
        // The length is not known for a moment (a reconnect): the bar stays as it was.
        state = state.copy(durationSec = 0.0, buffering = true)
        compose.waitForIdle()
        assertEquals("still half way", 0.5f, drawnTo(), 0.05f)
        // Another video, whose length is not known yet: nothing of it is played.
        state = state.copy(title = "Two", subtitle = "Show  S01E02")
        at = PlayerPosition(600.0)
        compose.waitForIdle()
        assertEquals("nothing is said of a length not known", 0f, drawnTo(), 0.05f)
        assertEquals("nor \"0:00\"", 0, compose.onAllNodesWithText("0:00").fetchSemanticsNodes().size)
    }

    // The picture of the last place stood under the new place's time for as long as the
    // sheet took: seconds on a slow line, and for good when it never came.
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePreviewDoesNotKeepAnotherPlacesPicture() {
        val manifest = tv.roxy.tv.api.TrickplayManifest(intervalMs = 10_000, width = 32, height = 18, columns = 10, rows = 8, count = 144, sheets = 2)
        trickplay = TrickplayPreview(manifest) { n ->
            if (n == 1) kotlinx.coroutines.awaitCancellation() // the sheet of the second half: on its way
            val sheet = android.graphics.Bitmap.createBitmap(320, 144, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
            java.io.ByteArrayOutputStream().also { sheet.compress(android.graphics.Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
        }
        show()
        fun red() = compose.onNodeWithTag("seek-preview").captureToImage().toPixelMap().let { px -> px[px.width / 2, px.height / 4].let { it.red > 0.7f && it.blue < 0.3f } }
        bar().performTouchInput { down(Offset(width * 0.1f, centerY)); moveTo(Offset(width * 0.2f, centerY)); moveTo(Offset(width * 0.35f, centerY)) }
        compose.waitUntil(5_000) { red() }
        bar().performTouchInput { moveTo(Offset(width * 0.75f, centerY)) }
        compose.mainClock.advanceTimeBy(200); compose.waitForIdle()
        assertTrue("no flash of an empty box", red())
        // The finger goes on moving over the half that is on its way.
        for (i in 1..12) { bar().performTouchInput { moveTo(Offset(width * (0.75f + 0.01f * i), centerY)) }; compose.mainClock.advanceTimeBy(150); compose.waitForIdle() }
        assertTrue("another place's picture is not this one's", !red())
        bar().performTouchInput { up() }
    }
}
