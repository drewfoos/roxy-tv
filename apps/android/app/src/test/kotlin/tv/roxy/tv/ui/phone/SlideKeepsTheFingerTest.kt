package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.player.PlayerActions
import tv.roxy.tv.player.PlayerControls
import tv.roxy.tv.player.PlayerPosition
import tv.roxy.tv.player.PlayerUiState
import tv.roxy.tv.player.Sheet
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.NowPlayingPage
import tv.roxy.tv.ui.phone.music.PlayerHands

/**
 * A finger on a seek bar is the bar's until it lifts (the owner, 2027-01-01: "when dragging
 * the seek bar on phone i shouldn't be able to go to mini player by swiping down"). Both
 * players are put away by a swipe down, and a slide that strayed downwards was taken for one.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xhdpi")
class SlideKeepsTheFingerTest {
    @get:Rule val compose = createComposeRule()

    private val seeks = mutableListOf<Double>()
    private val settled = mutableListOf<Boolean>()
    private var furthest = 0f
    private lateinit var motion: DockMotion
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

    private fun video() {
        val state = PlayerUiState(title = "One", subtitle = "Show  S01E01", durationSec = 1440.0, fullscreen = false)
        compose.setContent {
            motion = remember { DockMotion(mini = false) }
            var mini by remember { mutableStateOf(false) }
            DockScaffold(
                motion = motion, mini = mini, full = false, aspect = 16f / 9f, ground = Color.Black, bottomInset = { 0 }, canDock = true,
                onMini = { settled += it; mini = it }, page = { Box(Modifier.fillMaxSize()) },
                video = { Box(Modifier.fillMaxSize().testTag("picture")) { PlayerControls(state = state, position = { PlayerPosition(60.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions) } },
                card = {},
            )
        }
        compose.waitForIdle()
    }

    /** A finger on [tag] goes as [moves] say, one after the other; then it lifts. */
    private fun finger(tag: String, moves: List<Offset>, from: TouchInjectionScope.() -> Offset = { center }, look: () -> Float) {
        compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { down(from()) }
        for (m in moves) {
            compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { moveBy(m, delayMillis = 30) }
            compose.waitForIdle()
            furthest = maxOf(furthest, look())
        }
        compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { up() }
        compose.waitForIdle()
    }
    private val sideways = List(4) { Offset(40f, 0f) }
    private val downwards = List(12) { Offset(0f, 40f) }

    private fun onTheBar(moves: List<Offset>) = finger("seek-bar", moves) { motion.progress.value }

    @Test fun aSlideThatStraysDownwardsStaysASlide() {
        video()
        onTheBar(sideways + downwards)
        assertEquals("the player stays where it is", 0f, furthest, 0f)
        assertTrue("and is not put away: $settled", settled.isEmpty())
        assertEquals("the video goes where the bar was slid to", 1, seeks.size)
        assertTrue("$seeks", seeks.single() > 120)
    }
    @Test fun aFingerPutOnTheBarAndMovedDownDoesNothing() {
        video()
        onTheBar(downwards)
        assertEquals(0f, furthest, 0f)
        assertTrue("$settled, $seeks", settled.isEmpty() && seeks.isEmpty())
    }
    @Test fun aSlideThatBeganDownwardsIsStillASlide() {
        video()
        onTheBar(listOf(Offset(4f, 20f), Offset(6f, 20f)) + sideways + sideways)
        assertEquals(0f, furthest, 0f)
        assertEquals(1, seeks.size)
        assertTrue("$settled", settled.isEmpty())
    }
    @Test fun aSecondFingerOnTheBarDoesNotPutItAwayEither() {
        video()
        val bar = compose.onNodeWithTag("seek-bar")
        bar.performTouchInput { down(0, center); moveBy(0, Offset(60f, 0f)); moveBy(0, Offset(40f, 0f)); down(1, Offset(width * 0.2f, centerY)) }
        bar.performTouchInput { up(0) }
        repeat(12) { bar.performTouchInput { moveBy(1, Offset(0f, 40f), delayMillis = 30) }; compose.waitForIdle(); furthest = maxOf(furthest, motion.progress.value) }
        bar.performTouchInput { up(1) }
        compose.waitForIdle()
        assertEquals(0f, furthest, 0f)
        assertEquals("the first finger's slide counts", 1, seeks.size)
    }
    /** A mouse beside a tablet: a page follows it from its first pixel. */
    @Test fun aMouseOnTheBarIsTheBarsToo() {
        video()
        val bar = compose.onNodeWithTag("seek-bar")
        bar.performMouseInput { moveTo(center); press() }
        for (by in listOf(Offset(2f, 6f)) + sideways + downwards) {
            bar.performMouseInput { moveBy(by) }
            furthest = maxOf(furthest, motion.progress.value)
            compose.waitForIdle()
            furthest = maxOf(furthest, motion.progress.value)
        }
        bar.performMouseInput { release() }
        compose.waitForIdle()
        assertEquals(0f, furthest, 0f)
        assertEquals(1, seeks.size)
    }
    @Test fun aSwipeDownOnThePictureStillPutsItAway() {
        video()
        finger("picture", downwards + downwards + downwards, from = { Offset(width * 0.5f, height * 0.3f) }) { motion.progress.value }
        assertEquals(listOf(true), settled)
        assertTrue(seeks.isEmpty())
    }

    // ---- the music's open player

    private var closed = 0
    private val sought = mutableListOf<Long>()
    private fun music() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme { MusicColors { NowPlayingPage(NowPlaying(MusicTrack(id = "a", title = "Low Tide", artist = "Mara Voss", durationMs = 200_000), playing = false, index = 0, count = 1), PlayerHands(seekTo = { sought += it }, position = { 20_000 }, duration = { 200_000 }), onClose = { closed++ }) } }
        }
        compose.mainClock.advanceTimeBy(500)
    }
    private fun pulled() = compose.onNodeWithTag("now-playing", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun onTheLine(moves: List<Offset>) = finger("now-playing-seek", moves) { compose.mainClock.advanceTimeBy(50); pulled() }

    @Test fun theSongsLineKeepsItsFingerToo() {
        music()
        val before = pulled()
        onTheLine(sideways + downwards)
        assertEquals("the page stays where it is", before, maxOf(before, furthest), 0f)
        assertEquals("the song goes where the line was slid to", 1, sought.size)
        assertEquals("where the finger was", 142_000f, sought.single().toFloat(), 8_000f)
        assertEquals(0, closed)
    }
    @Test fun movedDownOnTheLineThePageStays() {
        music()
        val before = pulled()
        onTheLine(downwards)
        assertEquals(before, maxOf(before, furthest), 0f)
        assertEquals("$sought", 0, closed + sought.size)
    }
    /** The system took the touch away (its shade pulled down, a call): nobody let go of the line. */
    @Test fun aTouchTakenAwayLeavesTheSongWhereItIs() {
        music()
        val line = compose.onNodeWithTag("now-playing-seek", useUnmergedTree = true)
        fun at() = line.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        line.performTouchInput { down(center); moveBy(Offset(60f, 0f)); moveBy(Offset(60f, 0f)) }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(100); compose.waitForIdle()
        assertTrue("the line is under the finger: ${at()}", at() > 0.5f)
        line.performTouchInput { cancel() }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(100); compose.waitForIdle()
        assertEquals("the song's own place again", 0.1f, at(), 0.01f)
        assertTrue("$sought", sought.isEmpty())
    }
    @Test fun aPressOnTheLineStillGoesThere() {
        music()
        finger("now-playing-seek", listOf(Offset(2f, 1f)), from = { Offset(width * 0.75f, centerY) }) { 0f }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(150_000f, sought.single().toFloat(), 3_000f)
    }
    @Test fun aSwipeDownOnTheCoverStillPutsItAway() {
        music()
        finger("now-playing", downwards + downwards, from = { Offset(width * 0.5f, height * 0.3f) }) { 0f }
        assertEquals(1, closed)
    }
}
