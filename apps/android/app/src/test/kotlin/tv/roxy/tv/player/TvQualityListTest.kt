package tv.roxy.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The TV's list of qualities says each whole. On the TV "Auto" read "the best your conne…"
 * and the chosen "1080p light" lost its end to its tick and its figure (found on the TV, 0.8.44).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvQualityListTest {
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

    private fun whole(vararg words: String) = words.forEach { w ->
        val out = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(w, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        assertFalse("\"$w\" is cut off", out.single().isLineEllipsized(0) || out.single().hasVisualOverflow)
    }

    @Test fun everyRowIsSaidWhole() {
        var chosen by mutableStateOf(QualityOption.AUTO)
        fun menu(key: String) = qualityMenu(1080, hasSource = true, signedIn = true, local = false, serverOnline = true, fileKbps = 12_800,
            playing = if (key == "original" || key == QualityOption.AUTO) null else QualityOption.byKey(key), auto = key == QualityOption.AUTO).options
        compose.setContent {
            PlayerControls(state = PlayerUiState(title = "Rick Fu Hustle", durationSec = 1355.0, qualityOptions = menu(chosen), qualityKey = chosen),
                position = { PlayerPosition(300.0) }, visible = true, sheet = Sheet.Quality, onSheet = {}, onInteraction = {}, actions = actions)
        }
        whole("Auto", "now 1080p", "1080p light", "up to 2 Mbit/s", "13 Mbit/s")
        for (key in listOf("original", "1080-light", "720", "480")) {
            chosen = key
            compose.waitForIdle()
            whole("Auto", "follows your connection", "1080p", "1080p light", "720p", "480p", "up to 2 Mbit/s", "up to 1.2 Mbit/s", "up to 0.6 Mbit/s", "13 Mbit/s")
        }
    }
}
