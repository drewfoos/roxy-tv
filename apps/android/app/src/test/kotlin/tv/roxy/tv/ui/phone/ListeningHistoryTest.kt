package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import androidx.compose.ui.test.performTextInput
import tv.roxy.tv.api.ImportAlias
import tv.roxy.tv.api.ImportMatch
import tv.roxy.tv.api.ImportMatchedTrack
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.ImportMiss
import tv.roxy.tv.api.ImportSummary
import java.time.Duration

/** The phone's Listening history page as drawn: what an import came to, and taking it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h2600dp-xxhdpi")
class ListeningHistoryTest {
    @get:Rule val compose = createComposeRule()

    private val done = ImportSummary(entries = 38, listens = 26, short = 1, other = 5, missing = 6, misses = listOf(ImportMiss("Gone Song", "Nobody", 2), ImportMiss("Other", "", 1)))

    @Test fun whatAnImportCameToIsShown() {
        compose.setContent { ListeningHistoryBody(done, null, null, "26 listens added.", {}, {}, {}, {}) }
        compose.onNodeWithText("26 listens added.").assertIsDisplayed()
        compose.onNodeWithText("Listens counted").assertIsDisplayed()
        compose.onNodeWithText("Played on YouTube, not counted").assertIsDisplayed()
        assertEquals(2, compose.onAllNodesWithTag("import-miss").fetchSemanticsNodes().size)
        compose.onNodeWithText("2 plays").assertIsDisplayed()
        compose.onNodeWithText("1 play").assertIsDisplayed()
    }

    @Test fun nothingImportedShowsTheWayInAndNoCounts() {
        compose.setContent { ListeningHistoryBody(ImportSummary(), null, null, null, {}, {}, {}, {}) }
        compose.onNodeWithTag("import-pick").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Listens counted").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("import-take-back").fetchSemanticsNodes().size)
    }

    @Test fun theImportIsTakenBackOnASecondPressNotADoubleTap() {
        var taken = 0
        compose.setContent { ListeningHistoryBody(done, null, null, null, {}, {}, {}, { taken++ }) }
        val button = compose.onNodeWithTag("import-take-back")
        button.performClick()
        compose.onNodeWithText("Tap again to remove 26 listens").assertIsDisplayed()
        button.performClick() // the same breath: a double tap
        assertEquals(0, taken)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        button.performClick()
        assertEquals(1, taken)
    }

    @Test fun nothingCanBePressedWhileSomethingIsUnderWay() {
        var picked = 0
        compose.setContent { ListeningHistoryBody(done, "Sent 5,000 entries…", null, null, {}, { picked++ }, {}, {}) }
        compose.onNodeWithText("Sent 5,000 entries…", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("import-pick").performClick()
        assertEquals(0, picked)
    }

    @Test fun anImportThatStoppedSaysHowToFinishIt() {
        var finished = 0
        compose.setContent { ListeningHistoryBody(done.copy(pending = true), null, null, null, {}, {}, {}, {}, onFinish = { finished++ }) }
        compose.onNodeWithTag("import-pending").assertIsDisplayed()
        compose.onNodeWithTag("import-finish").performClick()
        assertEquals(1, finished)
        assertEquals("", stoppedAfter(0))
        assertTrue(stoppedAfter(4000).contains("4,000 entries were sent") && stoppedAfter(4000).contains("Nothing is counted twice"))
    }

    @Test fun nothingSaysAnImportStoppedWhenItWasCounted() {
        compose.setContent { ListeningHistoryBody(done, null, null, null, {}, {}, {}, {}) }
        assertEquals(0, compose.onAllNodesWithTag("import-pending").fetchSemanticsNodes().size)
    }

    @Test fun aNameOfTheHistoryIsSaidToBeAnArtistOfTheLibrary() {
        val summary = done.copy(misses = listOf(ImportMiss("百花繚乱", "Lilas", 144)))
        val artists = listOf(MusicArtist(id = "a1", name = "幾田りら"), MusicArtist(id = "a2", name = "Joost"), MusicArtist(id = "a3", name = "Joost Klein"))
        var opened = 0
        var named: Pair<String, String>? = null
        compose.setContent { ListeningHistoryBody(summary, null, null, null, {}, {}, {}, {}, artists = artists, onNaming = { opened++ }, onName = { n, id -> named = n to id }) }
        compose.onNodeWithText("Lilas is in my library").performClick()
        assertEquals(1, opened)
        compose.onNodeWithTag("import-picker-field").performTextInput("幾田")
        compose.onNodeWithText("幾田りら").performClick()
        assertEquals("Lilas" to "a1", named)
    }

    @Test fun theNamesSaidAreListedWithUndoAndAWordForOneWhoseArtistIsGone() {
        var undone: String? = null
        compose.setContent {
            ListeningHistoryBody(
                done, null, null, null, {}, {}, {}, {},
                aliases = listOf(ImportAlias("Lilas", "幾田りら", gone = true)),
                matches = listOf(ImportMatch("百花繚乱", "Lilas", 128, ImportMatchedTrack("t1", "百花繚乱", "幾田りら"))),
                onForgetName = { undone = it },
            )
        }
        compose.onNodeWithText("Lilas is 幾田りら").assertIsDisplayed()
        compose.onNodeWithText("No artist of that name now", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("import-undo-name").performClick()
        assertEquals("Lilas", undone)
        compose.onNodeWithText("→ 百花繚乱 · 幾田りら").assertIsDisplayed()
    }

    @Test fun thePickerOffersTheArtistsThatHoldWhatWasTypedTheOnesThatBeginWithItFirst() {
        val artists = listOf(MusicArtist(id = "1", name = "Klein Joost"), MusicArtist(id = "2", name = "Joost"), MusicArtist(id = "3", name = "Other"))
        assertEquals(listOf("Joost", "Klein Joost"), pickable(artists, "joost").map { it.name })
        assertEquals(emptyList<MusicArtist>(), pickable(artists, "  "))
    }
}
