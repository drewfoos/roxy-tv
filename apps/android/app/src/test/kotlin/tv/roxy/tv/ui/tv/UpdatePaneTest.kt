package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.BuildConfig
import tv.roxy.tv.data.UpdateState
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * The TV's "Check for updates" pane: a check changed its line ("Up to date" is one line
 * where the words before it were two), and "Check now" moved up under the focus (Drew
 * 2026-12-20: "clicking it causes a redraw"). The line keeps room for two.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class UpdatePaneTest {
    @get:Rule val compose = createComposeRule()

    @Test fun checkNowStaysWhereItIsWhateverTheCheckSaid() {
        var note by mutableStateOf<String?>(null)
        // In the frame Settings gives it: the list at the left, the pane in what is left, as TvSettings lays them out.
        compose.setContent {
            RoxyTheme {
                Row(Modifier.fillMaxSize()) {
                    Spacer(Modifier.width(PanelStart + PanelWidth))
                    Column(Modifier.weight(1f).fillMaxHeight().padding(start = 60.dp, top = 52.dp, end = 60.dp)) {
                        UpdatePane(UpdateState.None, note, onInstall = {}, onCheck = {}, memory = rememberFocusMemory())
                    }
                }
            }
        }
        compose.waitForIdle()
        val before = top("Check now")
        for (said in listOf("Checking…", "Up to date  ·  ${BuildConfig.VERSION_NAME}", "Couldn't reach the server")) {
            note = said
            compose.waitForIdle()
            assertEquals("with \"$said\"", before, top("Check now"), 0.5f)
        }
    }

    private fun top(text: String): Float = compose.onAllNodesWithText(text).fetchSemanticsNodes().first().boundsInRoot.top
}
