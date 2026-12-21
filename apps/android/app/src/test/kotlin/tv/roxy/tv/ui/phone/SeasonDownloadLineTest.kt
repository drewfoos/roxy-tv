package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadService
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.underWay

/**
 * Downloads that only wait say so, and for what (error audit 2026-12-20, PV-9): while an
 * episode waited for Wi-Fi, its season said "Downloading Season 1 · 1 of 3 · 33%" and the
 * Account page "1 downloading"; only the episode's own menu said "Waiting for Wi-Fi".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SeasonDownloadLineTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun ep(n: Int) = Item(id = "e$n", type = "episode", title = "Episode $n", seriesId = "show", hasMedia = true, mediaSources = listOf(Item.Source(id = "s$n", container = "mkv", size = 5_000_000, isPrimary = true)))
    private fun entry(n: Int, state: DownloadState, error: String? = null) = DownloadEntry(itemId = "e$n", sourceId = "s$n", item = ep(n), titleId = "show", state = state, error = error)

    @After fun stop() { listOf("e1", "e2", "e3").forEach { app.downloads.delete(it) } }

    @Test fun whatOnlyWaitsSaysWhatItWaitsFor() {
        val wifi = underWay(listOf(entry(1, DownloadState.WaitingForWifi), entry(2, DownloadState.Done)))
        assertEquals("1 waiting for Wi-Fi", wifi.words())
        assertEquals("Waiting for Wi-Fi", wifi.short)
        val roxy = underWay(listOf(entry(1, DownloadState.Queued, DownloadService.WAITING_FOR_SERVER)))
        assertEquals("1 waiting for Roxy", roxy.words())
        val both = underWay(listOf(entry(1, DownloadState.Downloading), entry(2, DownloadState.Queued), entry(3, DownloadState.WaitingForWifi)))
        assertEquals("2 downloading  ·  1 waiting for Wi-Fi", both.words())
        assertEquals("Downloading", both.short)
        assertEquals("", underWay(listOf(entry(1, DownloadState.Done), entry(2, DownloadState.Paused))).words())
    }

    @Test fun aSeasonWaitingForWifiSaysSoNotDownloading() {
        runBlocking { app.prefs.setDownloadsWifiOnly(true) }
        val eps = listOf(ep(1), ep(2), ep(3))
        app.downloads.enqueue(eps, Item(id = "show", type = "series", title = "Show"))
        // The service finds mobile data (Robolectric's network is metered): every one waits for Wi-Fi.
        assertEquals(null, app.downloads.nextToFetch())
        assertTrue(eps.all { app.downloads.entry(it.id)?.state == DownloadState.WaitingForWifi })
        compose.setContent { androidx.compose.foundation.layout.Column { SeasonDownloadRow(eps, "Season 1", onDownloadAll = {}); SeasonDownloadRow(eps, "Season 1", onDownloadAll = {}, compact = true) } }
        compose.waitForIdle()
        fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        assertTrue(has("Waiting for Wi-Fi  ·  Season 1  ·  0 of 3"))
        assertTrue("the short form too", compose.onAllNodesWithText("Waiting for Wi-Fi").fetchSemanticsNodes().isNotEmpty())
        assertTrue("never downloading", !has("Downloading"))
    }
}
