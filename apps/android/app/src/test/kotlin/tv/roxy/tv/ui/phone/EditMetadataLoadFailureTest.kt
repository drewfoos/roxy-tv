package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session

/**
 * Edit details is drawn only from the title as the server has it (error audit 2026-12-20,
 * PV-1): a read that failed drew the form anyway, empty but for the title, and Save wrote
 * those empty fields over the title's year, synopsis, genres, studio and date, and locked
 * them so no refresh brought them back. Now a failed read is "couldn't load" with a Retry,
 * nothing can be saved, and Retry draws the form from the title.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class EditMetadataLoadFailureTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var itemFails = true
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path == "/v1/items/show-1" && itemFails -> 500 to """{"error":"Something went wrong on the server (reference 0ddba11e). The server's log says what.","ref":"0ddba11e"}"""
            r.path == "/v1/items/show-1" -> 200 to """{"id":"show-1","type":"series","title":"The Show","year":2020,"overview":"A synopsis.","genres":["Drama","Comedy"],"studio":"A Studio","premiered":"2020-04-06"}"""
            r.path == "/v1/items/show-1/metadata" -> 200 to """{"id":"show-1","type":"series","title":"The Show"}"""
            else -> 200 to "{}"
        }
    }

    @After fun stop() {
        server.close()
        runBlocking { app.prefs.clearSession() }
    }

    private val WAIT_MS = 20_000L
    private fun has(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun puts() = server.seen.filter { it.path.endsWith("/metadata") }

    @Test fun aTitleThatCannotBeReadHasNoFormToSave() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", isAdmin = true, profileId = "p1", lastProfileId = "p1")) }
        compose.setContent { PhoneEditMetadata(itemId = "show-1", fallbackTitle = "The Show", onBack = {}) }
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTag("edit-details-failed").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("it says it could not be read", has("Roxy had a problem loading this title's details"))
        assertTrue("with a Retry", has("Retry"))
        assertTrue("and no form: nothing to save", !has("Save") && !has("Synopsis") && !has("Keep my edits"))
        assertEquals("nothing was written", 0, puts().size)

        // The server reads it again: Retry draws the form from the title as it is.
        itemFails = false
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntil(WAIT_MS) { has("A synopsis.") }
        assertTrue(has("Drama, Comedy") && has("A Studio") && has("2020-04-06") && has("2020"))
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.waitUntil(WAIT_MS) { puts().isNotEmpty() }
        val body = puts().single().body
        assertTrue("what was read is what is saved: $body", "A synopsis." in body && "Drama" in body && "A Studio" in body && "2020-04-06" in body && "2020" in body)
    }
}
