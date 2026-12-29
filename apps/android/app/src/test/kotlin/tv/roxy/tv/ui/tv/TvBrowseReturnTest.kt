package tv.roxy.tv.ui.tv

import android.os.Looper
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A title opened from Browse and left again: the remote is on its poster, wherever in the
 * list that was. It stood on the category at the left, because the posters were not there
 * yet in the page's first moment, and the list had gone back to its top.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvBrowseReturnTest {
    @get:Rule val compose = createComposeRule()

    private val films = (10..69).joinToString(",") { """{"id":"m$it","type":"movie","title":"Film $it","dateCreated":"2026-01-01T00:00:${it - 10}Z"}""" }
    /** The list does not come (for up to five seconds). */
    @Volatile private var silent = false
    private val server = RecordingServer { r -> if (r.path == "/v1/items") { val until = System.currentTimeMillis() + 5_000; while (silent && System.currentTimeMillis() < until) Thread.sleep(10) }; if (r.path == "/v1/items") 200 to """{"items":[$films],"total":60}""" else 200 to """{"product":"roxy","id":"srv-1"}""" }
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var there by mutableStateOf(true)
    private var rail by mutableStateOf(RailPage.Home)
    private val opened = mutableListOf<String>()

    @Before fun start() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) }
    /** (The shell's moment of not remembering is a time of this test's clock, and the next test's begins at nothing: it was "a moment" all through [TvFilmTest].) */
    @After fun stop() { server.close(); runBlocking { app.prefs.clearSession() }; FocusMemory.muteUntil = 0L }

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle(); Thread.sleep(20) }
    private fun words(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::words)
    private fun on(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull()?.let { words(it).firstOrNull() ?: "?" } ?: "nothing"
    private fun has(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; settle() } }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) { settle(); if (ok()) return; if (System.currentTimeMillis() > until) throw AssertionError("$what; the remote is on ${on()}") }
    }

    private fun browse() {
        compose.setContent {
            RoxyTheme {
                // (As the navigation keeps a page that another one covers.)
                val holder = rememberSaveableStateHolder()
                TvShell(current = rail.takeIf { there }, onSelect = { rail = it }, onSwitchProfile = {}) {
                    if (there && rail == RailPage.Browse) holder.SaveableStateProvider("browse") { TvBrowse(onOpenSeries = {}, onOpenMovie = { opened += it.title; there = false }) }
                    else Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-Browse").performClick()
        waitFor("the remote is on a category") { on() == "Newly Added" }
        // (For a moment after the rail closed the remote's place is not remembered: nobody is that quick.)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        settle()
    }

    @Test fun theRemoteIsOnTheFilmItOpened() {
        browse()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown))
        val film = on()
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf(film), opened)
        there = true
        waitFor("back on $film") { on() == film }
    }

    @Test fun anotherProfileIsNotShownTheListOfTheLast() {
        browse()
        assertTrue(has("Film 69"))
        there = false
        settle()
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "other")) }
        silent = true
        there = true
        settle()
        assertFalse("what the last one was shown", has("Film 69"))
        silent = false
    }

    @Test fun anotherCategoryStillBeginsAtItsTop() {
        browse()
        press(listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionLeft))
        assertEquals("Newly Added", on())
        press(listOf(Key.DirectionDown))
        assertEquals("A-Z", on())
        press(listOf(Key.DirectionRight))
        assertEquals("the first of its films", "Film 10", on())
    }

    /** Down held in the posters, quicker than the list scrolls: it came out in another column (GridKeys). */
    @Test fun aHeldKeyKeepsItsColumn() {
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        browse()
        press(listOf(Key.DirectionDown))
        assertEquals("A-Z", on())
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionRight))
        assertEquals("the third of the first row", "Film 12", on())
        compose.mainClock.autoAdvance = false
        fun held(key: Key, n: Int) = List(n) { compose.onRoot().performKeyInput { pressKey(key, 0) }; compose.mainClock.advanceTimeBy(16); compose.waitForIdle(); on() }
        assertEquals((1..11).map { "Film ${12 + 5 * it}" }, held(Key.DirectionDown, 11))
        assertEquals((10 downTo 0).map { "Film ${12 + 5 * it}" }, held(Key.DirectionUp, 11))
        compose.mainClock.autoAdvance = true
    }
}
