package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.notSavedWords
import tv.roxy.tv.ui.phone.music.ToastHost

/**
 * A watched mark, the Watchlist and "Remove from Continue Watching" the server does not
 * take are said where the person is, on the phone and the TV alike (error audit 2026-12-20,
 * EC-1, PV-5, TV-5): the menu closed, nothing changed, and only the log knew. One way for
 * all of them (UserActions -> SaveFailures -> the shell's toast), so a page that adds one
 * more such press says its failure without a line of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SaveFailuresTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val refusal = """{"error":"Something went wrong on the server (reference 5e6f7a8b). The server's log says what.","ref":"5e6f7a8b"}"""
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path.startsWith("/v1/me/") -> 500 to refusal
            else -> 200 to "{}"
        }
    }

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1")) }

    @After fun stop() {
        server.close()
        runBlocking { app.prefs.clearSession() }
    }

    private val heard = ArrayList<String>()

    @Test fun everyOneOfThemIsSaidWithWhyAndTheServersReference() {
        val hearing = app.saveFailures.hear { heard += it.words }
        try {
            runBlocking {
                assertTrue(app.markWatched("ep-1", true).isFailure)
                assertTrue(app.markWatched("ep-1", false).isFailure)
                assertTrue(app.setWatchlist("show-1", true).isFailure)
                assertTrue(app.setWatchlist("show-1", false).isFailure)
                assertTrue(app.removeFromContinue("show-1").isFailure)
            }
        } finally { hearing.close() }
        val why = " Roxy had a problem (reference 5e6f7a8b)."
        assertEquals(
            listOf(
                "Couldn't mark it as watched.$why", "Couldn't mark it as unwatched.$why",
                "Couldn't add it to your Watchlist.$why", "Couldn't remove it from your Watchlist.$why",
                "Couldn't remove it from Continue Watching.$why",
            ),
            heard,
        )
        assertFalse("no request line or body on screen", heard.any { "HTTP" in it || "/v1/" in it || "{" in it })
    }

    @Test fun theWordsSayWhyInAPersonsWords() {
        assertEquals("Couldn't x. Roxy can't be reached right now.", notSavedWords("Couldn't x", java.net.ConnectException("Failed to connect to /192.168.1.125:8097")))
        assertEquals("Couldn't x. This device was signed out of Roxy.", notSavedWords("Couldn't x", tv.roxy.tv.api.ApiException(401, "Not signed in.", "unauthorized")))
        assertEquals("a refusal the server explains: its words", "Couldn't x. That profile is gone.", notSavedWords("Couldn't x", tv.roxy.tv.api.ApiException(409, "That profile is gone", null)))
        assertEquals("a raw request line is no words", "Couldn't x. Roxy did not accept it.", notSavedWords("Couldn't x", tv.roxy.tv.api.ApiException(409, "HTTP 409 POST /v1/me/favorite/x: {\"error\":\"…\"}")))
    }

    /** The phone: the bookmark goes back AND the shell's toast says so. */
    @Test fun thePhonesBookmarkGoesBackAndItsToastSaysSo() {
        val toast = ToastHost()
        val show = Item(id = "show-1", type = "series", title = "The Show")
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                ShellNotices(toast)
                Column { SaveButton(show, app.api) }
            }
        }
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(20_000) { toast.said != null }
        assertEquals("Couldn't add it to your Watchlist. Roxy had a problem (reference 5e6f7a8b).", toast.said?.second)
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Save").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the bookmark is back to empty", compose.onAllNodesWithContentDescription("Saved").fetchSemanticsNodes().isEmpty())
    }
}

/** The TV: the same words at the foot of the screen (the shell's TvMusicToast), whichever page is there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvSaveFailuresTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path.startsWith("/v1/me/") -> 500 to """{"error":"Something went wrong on the server (reference c0ffee12).","ref":"c0ffee12"}"""
            else -> 200 to "{}"
        }
    }

    @After fun stop() {
        server.close()
        runBlocking { app.prefs.clearSession() }
    }

    @Test fun aWatchedMarkTheServerRefusedIsSaidAtTheFootOfTheScreen() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1")) }
        val toast = ToastHost()
        compose.setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                SaysWhatWasNotSaved(toast)
                tv.roxy.tv.ui.tv.TvMusicToast(toast)
            }
        }
        compose.waitForIdle()
        // As the TV's item menu does: it closes, and the request runs on the app's scope.
        compose.runOnUiThread { app.scope.launch { app.markWatched("ep-1", true) } }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("music-toast").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Couldn't mark it as watched. Roxy had a problem (reference c0ffee12).").assertExists()
    }
}
