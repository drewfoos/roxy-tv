package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.player.Refusal
import tv.roxy.tv.player.RefusalAction
import tv.roxy.tv.player.RefusedPanel
import tv.roxy.tv.ui.components.TvErrorPanel

/**
 * The TV's one error panel (Drew's rule 8: the remote can always act on an error): it takes
 * the focus when it comes, unless something on the page has it; Try again is pressed with
 * OK; and when a retry works, the focus goes back to the page instead of nowhere (the arrows
 * went dead under a page that had filled in: error audit TV-10). Real D-pad keys.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvErrorPanelTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    // The panel shows the offline page while the server is away; the app starts thinking it is there.
    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p")) }
    @After fun signOut() = runBlocking { app.prefs.clearSession() }

    private val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() } }

    @Test fun itTakesTheFocusAndOkPressesTryAgain() {
        var pressed = 0
        compose.setContent { TvErrorPanel("Roxy had a problem loading the library. Try again in a moment.\nReference 7f3a9c21", onRetry = { pressed++ }) }
        compose.waitForIdle()
        compose.onNodeWithTag("page-retry").assert(focused)
        compose.onNodeWithTag("error-ref").assertExists()
        press(listOf(Key.DirectionCenter))
        assertEquals(1, pressed)
    }

    @Test fun itLeavesTheFocusWhereThePageHasIt() {
        compose.setContent {
            val pageFocused = remember { mutableStateOf(false) }
            CompositionLocalProvider(LocalPageFocused provides pageFocused) {
                Column(Modifier.onFocusChanged { pageFocused.value = it.hasFocus }) {
                    val tab = remember { FocusRequester() }
                    TvButton("Watchlist", onClick = {}, modifier = Modifier.focusRequester(tab).testTag("tab"))
                    androidx.compose.runtime.LaunchedEffect(Unit) { tab.requestFocus() }
                    var error by remember { mutableStateOf(false) }
                    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); error = true }
                    if (error) TvErrorPanel("Roxy had a problem loading the watchlist.", onRetry = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onNodeWithTag("tab").assert(focused)
        // Down reaches it.
        press(listOf(Key.DirectionDown))
        compose.onNodeWithTag("page-retry").assert(focused)
    }

    @Test fun aRetryThatWorkedGivesTheFocusBack() {
        var loaded by mutableStateOf(false)
        val entry = FocusRequester()
        compose.setContent {
            if (!loaded) TvErrorPanel("Roxy had a problem loading the library.", onRetry = { loaded = true }, returnFocus = entry)
            // The page that fills in: its remembered element is not its first one.
            else androidx.compose.foundation.layout.Row {
                TvButton("Search", onClick = {}, modifier = Modifier.testTag("first"))
                TvButton("Newly added", onClick = {}, modifier = Modifier.focusRequester(entry).testTag("entry"))
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("page-retry").assert(focused)
        press(listOf(Key.DirectionCenter))
        compose.mainClock.advanceTimeBy(200)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        compose.waitForIdle()
        compose.onNodeWithTag("entry").assert(focused)
        // And the arrows work from there.
        press(listOf(Key.DirectionLeft))
        compose.onNodeWithTag("first").assert(focused)
    }

    @Test fun thePlayersRefusalHasItsButtonFocused() {
        var did = ""
        compose.setContent {
            RefusedPanel(Refusal(tv.roxy.tv.api.ErrorWords("The server can't read this file. The server's owner can see why.", "ab12cd34"), RefusalAction.TryAgain, "file_unreadable"),
                tv = true, onAction = { did += "again;" }, onClose = { did += "close;" })
        }
        compose.waitForIdle()
        compose.onNodeWithTag("player-refused-action").assert(focused)
        compose.onNodeWithTag("player-refused-ref").assertExists()
        press(listOf(Key.DirectionCenter, Key.DirectionRight, Key.DirectionCenter))
        assertEquals("again;close;", did)
    }
}
