package tv.roxy.tv.ui.tv

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session

/**
 * The TV places that had an error with nothing to press, or raw text (error audit TV-6,
 * TV-11): My Lists, a Discover title. Each has the TV's error panel now, with Try again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPanelPlacesTest {
    @get:Rule val compose = createComposeRule()

    private val server = RecordingServer(answerHeaders = { s -> if (s.path.startsWith("/v1/discover/")) mapOf("Content-Type" to "text/html") else emptyMap() }) { s ->
        when {
            s.path == "/v1/system/info" -> 200 to """{"product":"roxy"}"""
            // A proxy's page in front of the title: raw, it was "HTTP 502 GET /v1/discover/tv/1399: <html>…" (TV-6).
            s.path.startsWith("/v1/discover/") -> 502 to "<html><head><title>502 Bad Gateway</title></head><body>nginx</body></html>"
            else -> 500 to """{"error":"Something went wrong on the server (reference 7f3a9c21).","code":"server_error","ref":"7f3a9c21"}"""
        }
    }
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun start() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) }
    @After fun stop() { server.close(); runBlocking { app.prefs.clearSession() } }

    private fun waitFor(what: String, ms: Long = 8_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (runCatching(cond).getOrDefault(false)) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; server saw ${server.seen.map { it.path }}")
            Thread.sleep(20)
        }
    }

    private fun retryShown() = compose.onAllNodes(hasTestTag("page-retry")).fetchSemanticsNodes().isNotEmpty()
    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test fun myListsHasTryAgainWithItsReference() {
        compose.setContent { TvMyLists(onOpenSeries = {}, onOpenMovie = {}) }
        waitFor("the list's error has its button") { retryShown() }
        assertTrue("the reference, small under the words", shown("Reference 7f3a9c21"))
        val asked = server.seen.count { it.path == "/v1/items" }
        compose.onNodeWithTag("page-retry").performClick()
        waitFor("the list is asked for again") { server.seen.count { it.path == "/v1/items" } > asked }
    }

    @Test fun aDiscoverTitleThatCannotBeReadHasTheFocusedPanelAndNoRawText() {
        compose.setContent { TvDiscoverTitle("tv", 1399, onOpenSeries = {}, onOpenMovie = {}) }
        waitFor("the title's error has its button") { retryShown() }
        compose.onNodeWithTag("page-retry").assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        assertFalse("no request line", shown("HTTP"))
        assertFalse("no page", shown("<html") || shown("nginx"))
        assertFalse("no path", shown("/v1/"))
        val asked = server.seen.count { it.path == "/v1/discover/tv/1399" }
        compose.onNodeWithTag("page-retry").performClick()
        waitFor("the title is asked for again") { server.seen.count { it.path == "/v1/discover/tv/1399" } > asked }
    }
}
