package tv.roxy.tv.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.QueuePage
import tv.roxy.tv.ui.phone.music.QueueRowGap
import tv.roxy.tv.ui.phone.music.QueueRowHeight
import tv.roxy.tv.ui.phone.music.SheetHost
import java.io.File

/**
 * A layer over a page takes every touch inside it (Drew 2026-12-16: Home pressed on the
 * music's Library started the song under the bar). A press on a layer's margin or gap went
 * through to what was under it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class TakesTouchesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aPressOnALayersMarginDoesNotReachWhatIsUnderIt() {
        var under = 0
        var button = 0
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { under++ }) // a page's row, scrolled under the bars
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().takesTouches()) {
                    Box(Modifier.fillMaxWidth().height(56.dp).clickable { button++ }.testTag("tab"))
                    Box(Modifier.fillMaxWidth().height(24.dp).testTag("system-strip")) // the strip over the system's bar: nothing in it
                }
            }
        }
        compose.onNodeWithTag("system-strip").performClick()
        assertEquals("the row under the bars was not pressed", 0, under)
        compose.onNodeWithTag("tab").performClick()
        assertEquals("what the layer holds still takes its presses", 1, button)
    }

    // The queue lies over the music's player: a press on its foot beside its buttons (or on its head) went through to
    // the player's buttons under it. (Between its rows the list itself takes the press: it scrolls.)
    @Test fun aPressOnTheQueuesFootBesideItsButtonsDoesNotReachThePlayerUnderIt() {
        var under = 0
        val songs = (1..4).map { MusicTrack(id = "t$it", title = "Song $it", artist = "Kite") }
        compose.setContent {
            CompositionLocalProvider(LocalSheet provides SheetHost()) {
                PhoneTheme {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().clickable { under++ })
                        QueuePage(PlayQueue.start(songs, 0), NowPlaying(songs[0], playing = true, index = 0, count = 4), PlayerHands(), onClose = {})
                    }
                }
            }
        }
        val sheet = compose.onNodeWithTag("music-queue").fetchSemanticsNode().boundsInRoot
        val clear = compose.onNodeWithTag("queue-clear").fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(sheet.left + 40f, clear.center.y)) }
        assertEquals("the player under the queue was not pressed", 0, under)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagSafe(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes()

    @Test fun theBarsAtTheScreensFootTakeEveryTouch() {
        val root = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneRoot.kt").readText()
        assertTrue("Column(modifier = Modifier.align(Alignment.BottomCenter).padding(start = rail).onSizeChanged { barsHeight = it.height }.takesTouches()) {" in root)
    }

    // The heads that float over a page that scrolls under them (Home's, a title's, Discover's) take their touches too.
    @Test fun theHeadsOverAScrollingPageTakeEveryTouch() {
        fun src(name: String) = File("src/main/kotlin/tv/roxy/tv/ui/phone/$name").readText()
        assertTrue("Home", ".statusBarsPadding().padding(horizontal = PhonePad, vertical = 10.dp).takesTouches()," in src("PhoneHome.kt"))
        assertTrue("a series or a film", ".statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp).takesTouches()," in src("PhoneSeries.kt"))
        assertTrue("Discover", ".statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).takesTouches(), verticalAlignment" in src("PhoneDiscover.kt"))
    }
}
