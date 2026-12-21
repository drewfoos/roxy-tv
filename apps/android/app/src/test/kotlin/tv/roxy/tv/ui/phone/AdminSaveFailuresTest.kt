package tv.roxy.tv.ui.phone

import android.os.Looper
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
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
 * Admin pages that lost what a person had (error audit PV-21, PV-17): deleting any API key
 * wiped the key just made, which the page shows once, before it was copied; a refusal read
 * "HTTP 500 DELETE /v1/auth/keys/k1: {json}".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-xxhdpi")
class AdminSaveFailuresTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var arrPuts = 0
    @Volatile private var keys = """{"keys":[{"id":"k1","name":"Old","createdAt":"2026-12-01"}]}"""
    private val server = RecordingServer { s ->
        when {
            s.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv"}"""
            s.path == "/v1/auth/keys" && s.method == "POST" -> { keys = """{"keys":[{"id":"k1","name":"Old","createdAt":"2026-12-01"},{"id":"k2","name":"Sonarr","createdAt":"2026-12-21"}]}"""; 200 to """{"id":"k2","name":"Sonarr","token":"rx_newkey_once"}""" }
            s.path == "/v1/auth/keys" -> 200 to keys
            s.path == "/v1/settings/arr" && s.method == "PUT" -> if (++arrPuts == 1) 200 to ARR else 500 to """{"error":"x","code":"server_error","ref":"0ddba11e"}"""
            s.path == "/v1/settings/arr" -> 200 to ARR
            s.path == "/v1/auth/keys/k1" && s.method == "DELETE" -> 500 to """{"error":"Something went wrong on the server (reference 5e6f7a8b).","code":"server_error","ref":"5e6f7a8b"}"""
            else -> 200 to "{}"
        }
    }

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", isAdmin = true, profileId = "p")) }
    @After fun stop() { server.close(); runBlocking { app.prefs.clearSession() } }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle()
            if (runCatching(cond).getOrDefault(false)) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; server saw ${server.seen.map { it.method + " " + it.path }}")
            Thread.sleep(20)
        }
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    // A save of Sonarr & Radarr refused after one that went through: the button still said
    // "Saved" over the error (error audit PV-20).
    @Test fun aRefusedSaveIsNeverSaidSaved() {
        compose.setContent { PhoneArrSettings(onBack = {}) }
        waitFor("the settings are read") { shown("Save") }
        compose.onNodeWithText("Save").performClick()
        waitFor("saved") { shown("Saved") && arrPuts == 1 }
        compose.onNodeWithText("Saved").performClick()
        waitFor("the refusal is said") { shown("Roxy had a problem") }
        assertTrue("no Saved beside it", !shown("Saved"))
        assertTrue(shown("Reference 0ddba11e"))
    }

    @Test fun deletingAnotherKeyKeepsTheNewOneAndSaysTheRefusalInWords() {
        compose.setContent { PhoneWebhooks(onBack = {}) }
        waitFor("the keys are listed") { shown("Old") }
        compose.onNodeWithText("New key for Sonarr").performClick()
        waitFor("the new key is shown once") { shown("New key (shown once") }
        // Delete the OLD key (the first delete button), which the server refuses.
        compose.onAllNodesWithContentDescription("Delete key")[0].performClick()
        waitFor("the refusal is said") { shown("Roxy had a problem") }
        assertTrue("the new key is still on the page", shown("New key (shown once"))
        assertTrue("its reference", shown("Reference 5e6f7a8b"))
        assertTrue("never the request's line", !shown("HTTP 500") && !shown("/v1/auth/keys"))
    }
}

private const val ARR = """{"sonarr":{"url":"http://sonarr.lan:8989","apiKey":"••••"},"radarr":{"url":"http://radarr.lan:7878","apiKey":"••••"}}"""
