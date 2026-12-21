package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A downloaded show's page leads to the show's own page from its menu, not from a button
 * under Play (Drew 2026-12-21: "the find more episodes is that even needed lmao doesnt it
 * just take us to the series page"): the button is gone, the list bar's dots offer "Go to
 * the show's page" while the server answers, and it opens that page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DownloadedTitleMenuTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun source(id: String) = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000_000, isPrimary = true))
    private fun episode(id: String) = Item(id = id, type = "episode", title = id, seriesId = "showA", hasMedia = true, mediaSources = source(id))

    @Before fun setUp() {
        runBlocking { app.prefs.clearSession() }
        app.downloads.enqueue(listOf(episode("a1"), episode("a2")), Item(id = "showA", type = "series", title = "Show A"))
    }

    @After fun tearDown() { app.downloads.deleteAll() }

    @Test fun theShowsPageIsAnEntryOfItsMenuAndNoButtonUnderPlay() {
        var opened: Item? = null
        val sheet = tv.roxy.tv.ui.phone.music.SheetHost()
        compose.setContent {
            RoxyTheme {
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalSheet provides sheet) {
                    androidx.compose.foundation.layout.Box {
                        PhoneDownloadedTitle("showA", onBack = {}, onOpenFull = { opened = it })
                        tv.roxy.tv.ui.phone.music.SheetLayer(sheet)
                    }
                }
            }
        }
        compose.onNode(hasText("Find more episodes")).assertDoesNotExist()
        compose.onNode(hasTestTag("downloads-more")).performClick()
        compose.waitForIdle()
        org.junit.Assert.assertNull("the bar's dots open a drop-down, not the sheet", sheet.ask)
        compose.onNode(hasText("Go to the show's page")).performClick()
        compose.waitForIdle()
        assertEquals("showA", opened?.id)
    }

    /** An episode's dots open the cards' drop-down too (Drew 2026-12-21: "show cards yeah that works"), and its entries act. */
    @Test fun anEpisodesDotsOpenTheDropDown() {
        val sheet = tv.roxy.tv.ui.phone.music.SheetHost()
        compose.setContent {
            RoxyTheme {
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalSheet provides sheet) {
                    androidx.compose.foundation.layout.Box {
                        PhoneDownloadedTitle("showA", onBack = {})
                        tv.roxy.tv.ui.phone.music.SheetLayer(sheet)
                    }
                }
            }
        }
        compose.onAllNodes(hasTestTag("episode-more"))[0].performClick()
        compose.waitForIdle()
        org.junit.Assert.assertNull("an episode's dots open a drop-down, not the sheet", sheet.ask)
        compose.onNode(hasText("Cancel download")).performClick()
        compose.waitForIdle()
        assertEquals("one episode is left", 1, app.downloads.titles().single().entries.size)
    }
}
