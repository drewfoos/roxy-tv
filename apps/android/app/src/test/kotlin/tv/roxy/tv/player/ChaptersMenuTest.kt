package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The file's chapters in the player (interop PLAY-11): the list under the gear, on the phone and with the TV's remote, and the name beside the phone's time. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w915dp-h412dp-land-xxhdpi")
class ChaptersMenuTest {
    @get:Rule val compose = createComposeRule()

    private val sought = mutableListOf<Double>()
    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) { sought += seconds }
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
    /** Twenty chapters of a minute each. */
    private val twenty = (0 until 20).map { ChapterMark(it * 60.0, "Part ${it + 1}") }
    private var sheet by mutableStateOf(Sheet.None)
    private var at by mutableStateOf(PlayerPosition(300.0))

    private fun show(first: Sheet, fullscreen: Boolean?, chapters: List<ChapterMark> = twenty) {
        sheet = first
        val state = PlayerUiState(title = "T", subtitle = "S  S01E02", durationSec = 1200.0, paused = true, fullscreen = fullscreen, chapters = chapters)
        compose.setContent {
            Box(if (fullscreen == false) Modifier.fillMaxWidth().aspectRatio(16f / 9f) else Modifier.fillMaxSize()) {
                PlayerControls(state = state, position = { at }, visible = true, sheet = sheet, onSheet = { sheet = it }, onInteraction = {}, actions = actions)
            }
        }
        compose.waitForIdle()
    }

    @Test fun theSettingsLeadToTheListWithTheOneThatPlaysAndAllSevenRowsFit() {
        show(Sheet.Settings, fullscreen = true)
        compose.onNodeWithText("Part 6").assertIsDisplayed() // at 5:00: the row's value
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue("Autoplay, the last row, wholly on a phone held sideways", compose.onNodeWithText("Autoplay").getUnclippedBoundsInRoot().bottom <= root.bottom)
        compose.onNodeWithText("Chapters").performClick()
        compose.waitForIdle()
        assertEquals(Sheet.Chapters, sheet)
    }

    @Test fun theListOpensAtTheOneThatPlaysAndAPressGoesThere() {
        at = PlayerPosition(15 * 60.0 + 10)
        show(Sheet.Chapters, fullscreen = true)
        compose.onNodeWithText("Part 16").assertIsDisplayed()
        compose.onNodeWithText("15:00").assertIsDisplayed()
        compose.onNodeWithText("Part 15").performClick()
        compose.waitForIdle()
        assertEquals(listOf(14 * 60.0), sought)
        assertEquals("closed", Sheet.None, sheet)
    }

    /** How tall the bar at the list's right is, in dp (ScrollHint.kt). */
    private fun bar(): Float {
        val p = compose.onRoot().captureToImage().toPixelMap()
        val x = p.width - (5.5f * compose.density.density).toInt()
        // Under the title bar, whose shade is grey too.
        return ((70 * compose.density.density).toInt() until p.height).count { y -> p[x, y].let { it.red in 0.4f..0.5f && it.red == it.green } } / compose.density.density
    }

    // "I had no idea I could scroll" (the owner, 2026-12-27, of the music's menu): the player's lists say it too.
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun aLongListSaysThatItCanBeScrolledAndOneThatFitsDoesNot() {
        show(Sheet.Chapters, fullscreen = true)
        assertTrue("twenty chapters, seven in view: ${bar()} dp", bar() in 60f..180f)
        sheet = Sheet.Settings
        compose.waitForIdle()
        assertEquals("the settings are in view whole", 0f, bar())
    }

    @Test fun thePhoneNamesTheChapterAfterTheTimeAndAPressOpensTheList() {
        show(Sheet.None, fullscreen = true)
        compose.onNodeWithTag("chapter-name").assertTextEquals("·  Part 6")
        at = PlayerPosition(361.0)
        compose.waitForIdle()
        compose.onNodeWithTag("chapter-name").assertTextEquals("·  Part 7").performClick()
        assertEquals(Sheet.Chapters, sheet)
    }

    @Test fun nothingOfThemWithoutChapters() {
        show(Sheet.None, fullscreen = true, chapters = emptyList())
        compose.onAllNodesWithTag("chapter-name").assertCountEquals(0)
        sheet = Sheet.Settings
        compose.waitForIdle()
        compose.onAllNodesWithText("Chapters").assertCountEquals(0)
    }

    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() } }

    // The TV's remote: Chapters is the settings' first row, and its list has the focus on the
    // chapter that plays, in view however far down it is.
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun theRemoteOpensTheListOnTheOneThatPlays() {
        at = PlayerPosition(17 * 60.0 + 10)
        show(Sheet.Settings, fullscreen = null)
        press(listOf(Key.DirectionCenter))
        assertEquals(Sheet.Chapters, sheet)
        compose.onNodeWithText("Part 18").assertIsDisplayed()
        press(listOf(Key.DirectionDown, Key.DirectionCenter))
        assertEquals(listOf(18 * 60.0), sought)
        assertEquals(Sheet.None, sheet)
    }

    @Test fun backFromTheListIsTheSettings() = assertEquals(Sheet.Settings, sheetAbove(Sheet.Chapters))

    // A scrub's preview says the chapter it is in.
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun aScrubsPreviewNamesTheChapter() {
        at = PlayerPosition(300.0, scrubSec = 610.0)
        show(Sheet.None, fullscreen = null)
        compose.onNodeWithText("Part 11").assertIsDisplayed()
        compose.onNodeWithText("10:10").assertIsDisplayed()
    }
}
