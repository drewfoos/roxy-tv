package tv.roxy.tv.data.downloads

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item

/**
 * The downloads' notification opens the Downloads page, and while something comes in it
 * has Pause and Cancel beside it (offline audit OV-9: a press opened the app wherever it
 * was, and there were no buttons; Plex's opens its Downloads).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadNotificationTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun entry(id: String, state: DownloadState) = DownloadEntry(
        itemId = id, sourceId = "src", titleId = "show", state = state, bytesTotal = 1_000, bytesDone = 400,
        item = Item(id = id, type = "episode", title = id, seriesId = "show"),
    )

    private fun index(entries: List<DownloadEntry>) {
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>).value = DownloadIndex(entries = entries.associateBy { it.itemId })
    }

    @After fun clean() = index(emptyList())

    @Test fun aPressOpensTheDownloadsPage() {
        val n = downloadsNotification(app, "KonoSuba S01E02", "40%", 0.4f, indeterminate = false, coming = true)
        val opens = shadowOf(n.contentIntent).savedIntent
        assertEquals(DownloadService.DOWNLOADS_LINK, opens.data)
        assertEquals("the app's own page", "tv.roxy.tv.MainActivity", opens.component?.className)
        assertTrue("the link is read as the Downloads page", DownloadService.opensDownloads(opens.data))
        assertFalse("a Watch Next card's link is not", DownloadService.opensDownloads(Uri.parse("roxytv://play/abc")))
        assertFalse(DownloadService.opensDownloads(null))
    }

    @Test fun whileSomethingComesInItHasPauseAndCancel() {
        val n = downloadsNotification(app, "KonoSuba S01E02", "40%", 0.4f, indeterminate = false, coming = true)
        assertEquals(listOf("Pause", "Cancel"), n.actions.map { it.title.toString() })
        val pause = shadowOf(n.actions[0].actionIntent).savedIntent
        assertEquals(DownloadService.ACTION_PAUSE, pause.action)
        assertEquals("tv.roxy.tv.data.downloads.DownloadService", pause.component?.className)
        assertEquals(DownloadService.ACTION_CANCEL, shadowOf(n.actions[1].actionIntent).savedIntent.action)
        val waiting = downloadsNotification(app, "Waiting for Roxy", "Downloads continue when the server is back", 0f, indeterminate = true, coming = false)
        assertEquals("nothing to pause while nothing comes in", 0, waiting.actions?.size ?: 0)
    }

    @Test fun pausePausesEveryDownloadUnderWayAndCancelTakesTheOneComingIn() {
        index(listOf(entry("e1", DownloadState.Downloading), entry("e2", DownloadState.Queued), entry("e3", DownloadState.Done)))
        val service = Robolectric.buildService(DownloadService::class.java, Intent(app, DownloadService::class.java).setAction(DownloadService.ACTION_PAUSE)).create()
        try {
            service.startCommand(0, 1)
            assertEquals(listOf(DownloadState.Paused, DownloadState.Paused, DownloadState.Done), listOf("e1", "e2", "e3").map { app.downloads.entry(it)?.state })
            index(listOf(entry("e1", DownloadState.Downloading), entry("e2", DownloadState.Queued), entry("e3", DownloadState.Done)))
            service.withIntent(Intent(app, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL)).startCommand(0, 2)
            assertEquals("the one coming in went; the rest of the queue stays", setOf("e2", "e3"), app.downloads.index.value.entries.keys)
        } finally {
            service.destroy()
        }
    }
}
