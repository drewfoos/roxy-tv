package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
 * The Downloads page deletes a whole show at once (Drew 2026-12-20: "we need to be able to
 * delete entire shows at once all we have is delete all"): from the dots on the show's row,
 * and from the show's own downloads page, which closes behind it. Another show stays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DownloadsDeleteTitleTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun source(id: String) = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000_000, isPrimary = true))
    private fun episode(id: String, show: String) = Item(id = id, type = "episode", title = id, seriesId = show, hasMedia = true, mediaSources = source(id))

    @Before fun setUp() {
        // No server: nothing is fetched, the entries only wait.
        runBlocking { app.prefs.clearSession() }
        app.downloads.enqueue(listOf(episode("a1", "showA"), episode("a2", "showA")), Item(id = "showA", type = "series", title = "Show A"))
        app.downloads.enqueue(listOf(episode("b1", "showB")), Item(id = "showB", type = "series", title = "Show B"))
    }

    @After fun tearDown() { app.downloads.deleteAll() }

    private fun titles() = app.downloads.titles().map { it.id }.toSet()

    @Test fun theDotsOnAShowsRowDeleteTheWholeShow() {
        // The row's menu rises in the side's sheet, which the shell draws over the page.
        val sheet = tv.roxy.tv.ui.phone.music.SheetHost()
        compose.setContent {
            RoxyTheme {
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalSheet provides sheet) {
                    androidx.compose.foundation.layout.Box { PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}); tv.roxy.tv.ui.phone.music.SheetLayer(sheet) }
                }
            }
        }
        compose.onNode(hasTestTag("title-more") and hasContentDescription("More for Show A")).performClick()
        compose.waitForIdle()
        // The cards' drop-down at the dots, not the music's sheet (Drew 2026-12-21: "show cards yeah that works").
        org.junit.Assert.assertNull("the row's dots open a drop-down, not the sheet", sheet.ask)
        compose.onNode(hasText("Delete downloads")).performClick()
        compose.onNode(hasText("Delete")).performClick()
        compose.waitForIdle()
        assertEquals(setOf("showB"), titles())
    }

    @Test fun theShowsOwnPageDeletesItAndCloses() {
        var back = false
        compose.setContent { RoxyTheme { PhoneDownloadedTitle("showA", onBack = { back = true }) } }
        compose.onNode(hasTestTag("delete-title")).performClick()
        compose.onNode(hasText("Delete")).performClick()
        compose.waitForIdle()
        assertEquals(setOf("showB"), titles())
        assertTrue("the page went back: nothing of the show is left on it", back)
    }
}
