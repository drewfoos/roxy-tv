package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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
 * "Download over Wi-Fi only" is a setting, in the settings only (Drew 2026-12-21: "I think
 * the download over wifi stuff should just be in settings instead"): the Downloads page's
 * room card says what the phone holds and no more; Account → Downloads has the switch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DownloadsWifiInSettingsTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun source(id: String) = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000_000, isPrimary = true))

    @Before fun setUp() {
        runBlocking { app.prefs.clearSession() }
        app.downloads.enqueue(listOf(Item(id = "a1", type = "episode", title = "a1", seriesId = "showA", hasMedia = true, mediaSources = source("a1"))), Item(id = "showA", type = "series", title = "Show A"))
    }

    @After fun tearDown() { app.downloads.deleteAll() }

    @Test fun theDownloadsPageHasNoWifiSwitch() {
        compose.setContent { RoxyTheme { PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) } }
        compose.waitForIdle()
        assertEquals("the room card is there", 1, compose.onAllNodes(hasTestTag("downloads-room")).fetchSemanticsNodes().size)
        assertEquals("and no switch for Wi-Fi on the page", 0, compose.onAllNodesWithText("Download over Wi-Fi only").fetchSemanticsNodes().size)
    }

    @Test fun theSettingsHaveIt() {
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.onNodeWithText("Download over Wi-Fi only").performScrollTo()
        assertEquals(1, compose.onAllNodesWithText("Download over Wi-Fi only").fetchSemanticsNodes().size)
    }
}
