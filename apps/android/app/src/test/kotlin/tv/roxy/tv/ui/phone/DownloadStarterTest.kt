package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * The episode page's Next Episode row hands the download an episode without its file (a list's
 * row knows the episode, not the file): it was skipped by the queue while the log said "queued
 * 1" (offline audit OV-3, 2026-12-20). It is read in full first; when it cannot be, the person
 * is told, not left with nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DownloadStarterTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var answer: Pair<Int, String> = 200 to """{"id":"e2","type":"episode","title":"Two","seriesId":"konosuba","hasMedia":true,
        "mediaSources":[{"id":"src-e2","container":"mkv","size":0,"isPrimary":true}]}""" // size 0: no room check (a test machine says 0 bytes free)
    // A stand-in must answer as Roxy: the app asks who the server is before it asks for anything.
    private val server = RecordingServer { s -> if (s.path == "/v1/system/info") 200 to """{"product":"roxy","id":"srv-1"}""" else answer }
    private val series = Item(id = "konosuba", type = "series", title = "KONOSUBA")
    private val next = Item(id = "e2", type = "episode", title = "Two", seriesId = "konosuba", hasMedia = true) // no file: as a list's row

    @After fun tearDown() {
        app.downloads.deleteAll()
        server.close()
        runBlocking { app.prefs.clearSession() }
    }

    private fun start() {
        // A phone that allowed notifications already: the ask for them is not this test's.
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) }
        var starter: ((List<Item>, Item, String?) -> Unit)? = null
        compose.setContent { RoxyTheme { starter = rememberDownloadStarter() } }
        compose.runOnIdle { starter!!(listOf(next), series, "Season 1") }
    }

    @Test fun anEpisodeHandedInWithoutItsFileIsReadInFullAndQueued() {
        start()
        val said = { compose.onAllNodes(hasText("Download not started") or hasText("Not enough space")).fetchSemanticsNodes().size }
        compose.waitUntil(10_000) { app.downloads.entry("e2") != null || said() > 0 }
        assertNotNull("asked ${server.seen.map { it.path }}, dialogs ${said()}", app.downloads.entry("e2"))
    }

    @Test fun whenItCannotBeReadThePersonIsTold() {
        answer = 500 to """{"error":"Roxy had a problem.","code":"server_error","ref":"R1"}"""
        start()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Download not started")).fetchSemanticsNodes().isNotEmpty() }
        assertNull(app.downloads.entry("e2"))
        assertTrue("the episode was asked for (and refused): ${server.seen.map { it.path }}", server.seen.any { it.path == "/v1/items/e2" })
    }
}
