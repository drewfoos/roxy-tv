package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session

/**
 * The Trakt key on the phone's key settings (the web has the same section): the owner
 * enters the key that turns episode comments on, sees which it is, and this phone has its
 * Comments row from then on, not from its next start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class TraktSettingsTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var on = false
    @Volatile private var refuse = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path == "/v1/settings/tmdb" -> 200 to """{"set":true}"""
            r.path == "/v1/settings/fanart" -> 200 to """{"apiKey":"","enabled":false}"""
            r.path == "/v1/settings/trakt" && r.method == "GET" -> 200 to """{"clientId":"","enabled":$on}"""
            r.path == "/v1/settings/trakt" && refuse -> 400 to """{"error":"Trakt refused this key. It is the Client ID of an app under your Trakt settings.","code":"trakt_key"}"""
            r.path == "/v1/settings/trakt" -> { on = keyIn(r.body) != null; 200 to """{"clientId":"","enabled":$on}""" }
            else -> 200 to "{}"
        }
    }

    @After fun stop() { server.close() }

    /** The key a save carries, or null for none (an empty one, or the field left out: both turn comments off). */
    private fun keyIn(body: String): String? = Regex("\"clientId\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)

    // Real time, for a real socket (see EpisodeInfoFetchTest).
    private val WAIT_MS = 20_000L

    private fun open() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", isAdmin = true, profileId = "p1", lastProfileId = "p1")) }
        compose.setContent { PhoneFanartSettings(onBack = {}) }
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithText("Comments are", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun puts() = server.seen.filter { it.path == "/v1/settings/trakt" && it.method == "PUT" }
    private val state get() = compose.onNodeWithTag("trakt-state")
    private fun save() { compose.onNodeWithTag("trakt-save").performScrollTo().performClick() }
    private fun type(text: String) { compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("trakt-key"))).performScrollTo().performTextInput(text) }
    private fun label(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun aKeyTurnsCommentsOnHereAtOnce() {
        open()
        state.assertTextEquals(TraktWords.state(false))
        assertTrue(label("Save Trakt key") && label(TraktWords.NOTICE))
        // Nothing typed, comments off: there is nothing to save, and nothing is sent.
        save()
        compose.waitForIdle()
        assertTrue(puts().isEmpty())

        type("  my-client-id ")
        save()
        compose.waitUntil(WAIT_MS) { puts().isNotEmpty() && compose.onAllNodesWithText(TraktWords.state(true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("the key as typed, without the spaces around it", "my-client-id", keyIn(puts().single().body))
        // By the time the page says so, the login knows: this phone has its Comments row from now.
        assertTrue("this phone has its Comments row from now", app.prefs.session.value.comments)
        compose.waitUntil(WAIT_MS) { label("Saved") }
    }

    @Test fun commentsThatAreOnCanBeTurnedOff() {
        on = true
        runBlocking { app.prefs.setComments(true) }
        open()
        state.assertTextEquals(TraktWords.state(true))
        assertTrue(label("Turn comments off"))
        save()
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithText(TraktWords.state(false)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("a save with no key in it", null, keyIn(puts().single().body))
        assertFalse("and by then the login knows", app.prefs.session.value.comments)
    }

    @Test fun aKeyTraktRefusesIsSaidAndChangesNothing() {
        refuse = true
        open()
        type("not-the-key")
        save()
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTag("trakt-error").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("trakt-error").assertTextEquals("Trakt refused this key. It is the Client ID of an app under your Trakt settings.")
        state.assertTextEquals(TraktWords.state(false))
        assertFalse(app.prefs.session.value.comments)
    }

    @Test fun theButtonSaysWhatItWillDo() {
        assertEquals(TraktWords.Action("Save Trakt key", true), TraktWords.action("abc", on = false))
        assertEquals(TraktWords.Action("Save Trakt key", true), TraktWords.action("abc", on = true))
        assertEquals(TraktWords.Action("Turn comments off", true), TraktWords.action("  ", on = true))
        assertEquals("nothing to save, nothing to turn off", TraktWords.Action("Save Trakt key", false), TraktWords.action("", on = false))
    }
}
