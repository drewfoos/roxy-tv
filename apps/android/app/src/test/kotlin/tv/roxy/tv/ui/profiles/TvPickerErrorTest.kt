package tv.roxy.tv.ui.profiles

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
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
 * "Who's watching?" on the TV with the profiles refused: it said so with a lone Try again
 * that nothing focused, and no Log out (error audit TV-7). Try again has the focus now, and
 * Log out stays beside it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPickerErrorTest {
    @get:Rule val compose = createComposeRule()
    private val server = RecordingServer { s ->
        if (s.path == "/v1/system/info") 200 to """{"product":"roxy"}""" else 500 to """{"error":"x","code":"server_error","ref":"9c0d1e2f"}"""
    }
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun tvMode(on: Boolean) = shadowOf(app.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager)
        .setCurrentModeType(if (on) android.content.res.Configuration.UI_MODE_TYPE_TELEVISION else android.content.res.Configuration.UI_MODE_TYPE_NORMAL)

    @Before fun start() { tvMode(true); runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t")) } }
    @After fun stop() { tvMode(false); server.close(); runBlocking { app.prefs.clearSession() } }

    @Test fun tryAgainHasTheFocusAndLogOutStays() {
        compose.setContent { ProfilePicker() }
        val until = System.currentTimeMillis() + 8_000
        while (compose.onAllNodes(hasTestTag("picker-retry")).fetchSemanticsNodes().isEmpty()) {
            shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle()
            if (System.currentTimeMillis() > until) throw AssertionError("no Try again; server saw ${server.seen.map { it.path }}")
            Thread.sleep(20)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("picker-retry").assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        compose.onNodeWithTag("picker-logout").assertExists()
    }
}
