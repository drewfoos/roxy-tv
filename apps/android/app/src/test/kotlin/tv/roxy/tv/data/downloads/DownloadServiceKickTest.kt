package tv.roxy.tv.data.downloads

import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item

/**
 * Every kick of a running download service (a network change, the app opened) is a start
 * the service must answer in the foreground. It answered with "Preparing downloads", put
 * over the progress or the "Waiting for Roxy" the worker had posted: with the server away,
 * the notification read "Preparing downloads" with no text (six-area audit L7). It answers
 * with what the notification says now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadServiceKickTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private lateinit var service: ServiceController<DownloadService>

    @Before fun setUp() {
        // No server at all: the fetch fails at once and the worker waits for the server.
        runBlocking { app.prefs.clearSession(); app.prefs.setDownloadsWifiOnly(false) }
        val src = Item.Source(id = "src", container = "mkv", size = 5_000_000, isPrimary = true)
        app.downloads.enqueue(listOf(Item(id = "e1", type = "episode", title = "e1", seriesId = "show", hasMedia = true, mediaSources = listOf(src))), Item(id = "show", type = "series", title = "Show"))
        service = Robolectric.buildService(DownloadService::class.java, DownloadService.startIntent(app)).create()
    }

    @After fun tearDown() { service.destroy() }

    private fun title(n: Notification?) = n?.extras?.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()
    private fun foreground() = title(shadowOf(service.get()).lastForegroundNotification)

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(20)
        }
    }

    @Test fun aKickWhileTheServerIsWaitedForLeavesTheNotificationAsItIs() {
        service.startCommand(0, 1)
        assertEquals("Preparing downloads", foreground())
        val nm = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        waitFor("the worker waits for the server") { nm.allNotifications.any { title(it) == "Waiting for Roxy" } }
        // A network came back (or the app was opened): another start of the running service.
        service.withIntent(DownloadService.startIntent(app, queueChanged = false)).startCommand(0, 2)
        assertEquals("Waiting for Roxy", foreground())
        assertEquals("Waiting for Roxy", nm.allNotifications.map { title(it) }.single())
    }
}
