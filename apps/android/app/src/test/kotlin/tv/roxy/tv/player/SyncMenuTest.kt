package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Kodi audit K7: the sound's and the subtitles' timing are moved from the player's own
 * menus, the Audio list and the Subtitles list each leading to one of its own. A press moves
 * it and the list stays open, the remote's focus on the row pressed.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w915dp-h412dp-land-xxhdpi")
class SyncMenuTest {
    @get:Rule val compose = createComposeRule()

    private val did = mutableListOf<String>()
    private var state by mutableStateOf(
        PlayerUiState(title = "T", subtitle = "S  S01E02", durationSec = 1440.0, paused = true, fullscreen = true, currentSid = 2,
            subtitleTracks = listOf(MpvPlayer.Track(2, "sub", "eng", "Full", "ass", false, false)), audioTracks = listOf(MpvPlayer.Track(1, "audio", "jpn", "", "aac", true, false))),
    )
    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) { did += "sub $id" }
        override fun selectAudio(id: Int) { did += "audio $id" }
        override fun setSpeed(speed: Double) {}
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() {}
        override fun back() {}
        override fun stepAudioDelay(byMs: Int) { did += "audio $byMs"; state = state.copy(audioDelayMs = state.audioDelayMs + byMs) }
        override fun resetAudioDelay() { did += "audio 0"; state = state.copy(audioDelayMs = 0) }
        override fun stepSubtitleDelay(byMs: Int) { did += "sub $byMs"; state = state.copy(subtitleDelayMs = state.subtitleDelayMs + byMs) }
        override fun resetSubtitleDelay() { did += "sub 0"; state = state.copy(subtitleDelayMs = 0) }
    }

    private fun show(first: Sheet): () -> Sheet {
        var sheet by mutableStateOf(first)
        compose.setContent {
            Box(Modifier.fillMaxSize()) { PlayerControls(state = state, position = { PlayerPosition(300.0) }, visible = true, sheet = sheet, onSheet = { sheet = it }, onInteraction = {}, actions = actions) }
        }
        compose.waitForIdle()
        return { sheet }
    }

    @Test fun theAudioListLeadsToItsTiming() {
        val sheet = show(Sheet.Audio)
        compose.onNodeWithText("Audio sync").performClick()
        assertEquals(Sheet.AudioSync, sheet())
        compose.onNodeWithText("Sound later").performClick()
        compose.onNodeWithText("Sound later").performClick()
        compose.onNodeWithText("Sound earlier").performClick()
        assertEquals("still open", Sheet.AudioSync, sheet())
        compose.onNodeWithText("now +25 ms").assertExists()
        compose.onNodeWithText("Back to 0").performClick()
        assertEquals(listOf("audio 25", "audio 25", "audio -25", "audio 0"), did)
    }

    @Test fun theSubtitlesListLeadsToItsTimingWhileSomeShow() {
        val sheet = show(Sheet.Subtitles)
        compose.onNodeWithText("Subtitle timing").performClick()
        assertEquals(Sheet.SubtitleSync, sheet())
        compose.onAllNodesWithText("Subtitles later")[1].performClick() // +1 s
        compose.onAllNodesWithText("Subtitles earlier")[0].performClick() // -0.1 s
        compose.onNodeWithText("now +900 ms").assertExists()
        assertEquals(listOf("sub 1000", "sub -100"), did)
    }

    @Test fun noTimingWithNoSubtitles() {
        state = state.copy(currentSid = 0)
        show(Sheet.Subtitles)
        compose.onAllNodesWithText("Subtitle timing").assertCountEquals(0)
    }

    // On the TV: OK on a row moves it, and the focus stays there for the next press.
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun theRemotesFocusStaysOnTheRowPressed() {
        state = state.copy(fullscreen = null) // the TV's player owns the screen
        show(Sheet.AudioSync)
        // Down to "Sound earlier", twice OK, Up to "Sound later", OK: each press where the last left it.
        for (k in listOf(Key.DirectionDown, Key.DirectionCenter, Key.DirectionCenter, Key.DirectionUp, Key.DirectionCenter)) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() }
        assertEquals(listOf("audio -25", "audio -25", "audio 25"), did)
    }
}
