package tv.roxy.tv.ui.phone

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.DownloadedTitle

/**
 * Away from the server, Home's hat is still the way to the music, whose kept songs play
 * away (Drew 2026-12-21: "I cant swap between shows and music on home page offline"; the
 * offline audit's OA-5): the offline Home drew a plain hat, with downloads and without.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class OfflineHomeSidesTest {
    @get:Rule val compose = createComposeRule()

    private var picked: Side? = null
    private val both = SideSwitch(Side.Video, listOf(Side.Video, Side.Music)) { picked = it }

    private val kono = DownloadedTitle(
        "kono", Item(id = "kono", type = "series", title = "KonoSuba"),
        listOf(DownloadEntry(itemId = "kono-e1", sourceId = "src", titleId = "kono", seasonNumber = 1, state = DownloadState.Done, bytesTotal = 1, bytesDone = 1,
            item = Item(id = "kono-e1", type = "episode", title = "Episode 1", seriesId = "kono", seriesTitle = "KonoSuba", seasonAired = 1, indexAired = 1))),
    )

    private fun home(titles: List<DownloadedTitle>, switch: SideSwitch? = both) {
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalSideSwitch provides switch) {
                    OfflineState(serverUrl = "http://192.168.1.50:8097", titles = titles, bottomInset = 0.dp, onRetry = {}, onDownloads = {}, onOpenTitle = {})
                }
            }
        }
        compose.waitForIdle()
    }

    private fun goToMusic() {
        compose.onNode(hasTestTag("side-hat")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Music")).performClick()
        compose.waitForIdle()
        assertEquals(Side.Music, picked)
    }

    @Test fun withDownloadsTheHatSwitchesSides() {
        home(listOf(kono))
        goToMusic()
    }

    @Test fun withNothingDownloadedTheHatSwitchesSidesToo() {
        home(emptyList())
        goToMusic()
    }

    @Test fun aServerWithoutMusicShowsNoSwitchAway() {
        home(emptyList(), SideSwitch(Side.Video, listOf(Side.Video)) { picked = it })
        assertEquals(0, compose.onAllNodes(hasTestTag("side-hat"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
