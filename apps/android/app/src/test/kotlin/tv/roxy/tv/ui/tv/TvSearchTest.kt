package tv.roxy.tv.ui.tv

import android.os.Looper
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** The TV's search: what the server finds, and the remote's way through it. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class TvSearchTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    /** Held until the test lets the answer go. */
    private val gate = java.util.concurrent.Semaphore(0)
    @Volatile private var held = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path == "/v1/items" -> 200 to """{"items":[
                {"id":"v","type":"series","title":"Vinland Saga","dateCreated":"2024-01-03T00:00:00Z"},
                {"id":"a","type":"series","title":"The Apothecary Diaries","dateCreated":"2024-01-02T00:00:00Z"},
                {"id":"m","type":"movie","title":"Your Name","dateCreated":"2024-01-01T00:00:00Z"}],"total":3}"""
            r.path == "/v1/search" -> {
                if (held) gate.acquire()
                when (r.query) {
                    "q=apothacary" -> 200 to """{"titles":[{"id":"a","type":"series","title":"The Apothecary Diaries"},{"id":"m","type":"movie","title":"Your Name"}],
                        "episodes":[{"id":"e4","type":"episode","title":"The Threat","seriesTitle":"The Apothecary Diaries","seasonAired":1,"indexAired":4}],
                        "why":{"m":{"by":"otherName","text":"Kimi no Na wa."}},"corrected":"apothecary"}"""
                    "q=s1e4" -> 200 to """{"titles":[],"episodes":[{"id":"e4","type":"episode","title":"The Threat","seriesTitle":"The Apothecary Diaries","seasonAired":1,"indexAired":4}]}"""
                    // (By the server's reckoning "saga" is another title than the one that has the word here.)
                    "q=saga" -> 200 to """{"titles":[{"id":"a","type":"series","title":"The Apothecary Diaries"}],"episodes":[]}"""
                    else -> 200 to """{"titles":[],"episodes":[]}"""
                }
            }
            else -> 200 to "{}"
        }
    }
    private val opened = mutableListOf<String>()

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    @After fun stop() { gate.release(100); server.close(); runBlocking { app.prefs.clearSession() } }

    private fun has(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (runCatching(cond).getOrDefault(false)) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; focused: ${focusedWords()}; server saw ${server.seen.map { it.path + "?" + it.query }}")
            Thread.sleep(20)
        }
    }

    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() } }

    /** What is written on whatever the remote is on ("field" for the search's own). */
    private fun focusedWords(): String {
        val n = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull() ?: return "nothing"
        // (The field is a frame the remote stands on, with the text field itself inside it.)
        fun field(x: androidx.compose.ui.semantics.SemanticsNode): Boolean = x.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText) != null || x.children.any(::field)
        if (field(n)) return "field"
        fun words(x: androidx.compose.ui.semantics.SemanticsNode): List<String> = x.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + x.children.flatMap(::words)
        return words(n).joinToString(" | ").ifEmpty { "?" }
    }

    private fun page() {
        compose.setContent {
            RoxyTheme {
                androidx.compose.foundation.layout.Row {
                    // The rail stands before the page, as on the TV: focus that is lost goes to the first thing there is.
                    androidx.compose.foundation.layout.Box(Modifier.size(40.dp).focusable()) { androidx.compose.material3.Text("Rail") }
                    TvSearch(onOpenSeries = { opened += "series:" + it.id }, onOpenMovie = { opened += "movie:" + it.id }, onOpenEpisode = { opened += "episode:" + it.id })
                }
            }
        }
        waitFor("with nothing typed the whole library is there") { has("Vinland Saga") && has("Your Name") }
        // OK on the field's frame begins the typing, as with a remote.
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused), useUnmergedTree = true)[1].requestFocus()
        assertEquals("field", focusedWords())
        press(listOf(Key.DirectionCenter))
    }

    private fun type(words: String) { compose.onNode(hasSetTextAction()).performTextInput(words) }

    @Test fun theServersAnswerIsShownAndTheRemoteWalksFromTheTitlesToTheEpisodes() {
        page()
        type("apothacary")
        waitFor("the answer is shown") { has("Also called Kimi no Na wa.") }
        assertTrue(has("Showing results for apothecary") && has("Episodes") && has("S01E04  The Threat"))
        assertTrue("what does not fit is gone", !has("Vinland Saga"))
        press(listOf(Key.DirectionDown))
        assertTrue("Down from the field is the first title, past the line that says how the words were read: ${focusedWords()}", "The Apothecary Diaries" in focusedWords())
        press(listOf(Key.DirectionRight))
        assertTrue(focusedWords(), "Your Name" in focusedWords())
        press(listOf(Key.DirectionDown))
        assertTrue("then the episode, past its head: ${focusedWords()}", "The Threat" in focusedWords())
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf("episode:e4"), opened)
        press(listOf(Key.DirectionUp, Key.DirectionUp))
        assertEquals("and back up to the field", "field", focusedWords())
    }

    @Test fun episodesAloneAreReachedFromTheFieldAndLeadBackToIt() {
        page()
        type("s1e4")
        waitFor("the episode is found") { has("S01E04  The Threat") && !has("Vinland Saga") }
        press(listOf(Key.DirectionDown))
        assertTrue(focusedWords(), "The Threat" in focusedWords())
        press(listOf(Key.DirectionUp))
        assertEquals("field", focusedWords())
    }

    /** Down pressed before the server has answered: the title the remote is on is not in the answer, and the remote is not left on nothing. */
    @Test fun anAnswerThatTakesAwayTheCardTheRemoteIsOnHandsTheFocusToTheField() {
        held = true
        page()
        type("saga")
        waitFor("the titles here with the word are shown meanwhile") { has("Vinland Saga") && !has("Your Name") }
        waitFor("the server is being asked") { server.seen.any { it.path == "/v1/search" } }
        press(listOf(Key.DirectionDown))
        assertTrue(focusedWords(), "Vinland Saga" in focusedWords())
        held = false
        gate.release(10)
        waitFor("the answer is shown") { has("The Apothecary Diaries") && !has("Vinland Saga") }
        assertEquals("field", focusedWords())
    }

    @Test fun nothingFoundIsSaid() {
        page()
        type("zzz")
        waitFor("the page says so") { has("Nothing in your library for “zzz”. Discover looks beyond it.") }
    }
}
