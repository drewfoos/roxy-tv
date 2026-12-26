package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme

/** The shows' search page on the phone: what the server finds, in its order, and what is said of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h1400dp-port-xxhdpi")
class PhoneSearchTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var old = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            r.path == "/v1/items" -> 200 to """{"items":[
                {"id":"v","type":"series","title":"Vinland Saga","year":2019,"genres":["Action"]},
                {"id":"a","type":"series","title":"The Apothecary Diaries","year":2023,"genres":["Drama"]},
                {"id":"m","type":"movie","title":"Your Name","year":2016,"genres":["Drama"]}],"total":3}"""
            r.path == "/v1/search" && old -> 404 to """{"error":"not found"}"""
            r.path == "/v1/search" && r.query == "q=apothacary" -> 200 to """{"titles":[
                {"id":"a","type":"series","title":"The Apothecary Diaries","year":2023},
                {"id":"m","type":"movie","title":"Your Name","year":2016}],
                "episodes":[{"id":"e4","type":"episode","title":"The Threat","seriesTitle":"The Apothecary Diaries","seasonAired":1,"indexAired":4}],
                "why":{"m":{"by":"otherName","text":"Kimi no Na wa."}},"corrected":"apothecary"}"""
            r.path == "/v1/search" -> 200 to """{"titles":[],"episodes":[]}"""
            else -> 200 to "{}"
        }
    }
    private val opened = mutableListOf<String>()

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    @After fun stop() { server.close(); runBlocking { app.prefs.clearSession() } }

    private fun has(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun wait(what: String, cond: () -> Boolean) = compose.waitUntil(what, 15_000) { runCatching(cond).getOrDefault(false) }

    private fun page() {
        compose.setContent {
            RoxyTheme {
                PhoneSearch(onBack = {}, onOpenSeries = { opened += "series:" + it.id }, onOpenMovie = { opened += "movie:" + it.id }, onOpenEpisode = { opened += "episode:" + it.id }, onDiscover = { opened += "discover:$it" })
            }
        }
        wait("the library is read") { has("Start typing to search your library.") }
    }

    private fun type(words: String) = compose.onNodeWithTag("library-search-field").performTextInput(words)

    @Test fun aWordSpelledWrongFindsWhatWasMeantAndSaysHowItWasRead() {
        page()
        type("apothacary")
        wait("the server's answer is shown") { has("The Apothecary Diaries") && has("Your Name") }
        assertTrue("how it was read", has("Showing results for apothecary"))
        // Best first, and why a title is there whose name does not say so; the others keep their year.
        val first = compose.onAllNodes(hasTestTag("browse-tile")).fetchSemanticsNodes()
        assertEquals(2, first.size)
        assertTrue("side by side in the server's order", compose.onNodeWithText("Also called Kimi no Na wa.", useUnmergedTree = true).getUnclippedBoundsInRoot().left > compose.onNodeWithText("2023 · Series", useUnmergedTree = true).getUnclippedBoundsInRoot().left)
        assertTrue("the other name stands for the year", !has("2016 · Movie"))
        // Its episodes, under the titles: a press plays one.
        assertTrue(has("Episodes") && has("S01E04  The Threat"))
        assertTrue(compose.onNodeWithText("Episodes").getUnclippedBoundsInRoot().top > compose.onNodeWithText("Also called Kimi no Na wa.", useUnmergedTree = true).getUnclippedBoundsInRoot().top)
        compose.onAllNodes(hasTestTag("browse-tile"))[0].performClick()
        compose.onAllNodes(hasTestTag("browse-tile"))[1].performClick()
        assertEquals(listOf("series:a", "movie:m"), opened)
    }

    @Test fun anEpisodeFoundPlaysOnAPress() {
        page()
        type("apothacary")
        wait("the episode is there") { has("S01E04  The Threat") }
        // (The still is what is pressed: it stands between the head and the episode's words.)
        val head = compose.onNodeWithText("Episodes").getUnclippedBoundsInRoot()
        val words = compose.onNodeWithText("S01E04  The Threat", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val y = (head.bottom + words.top) / 2
        val grid = compose.onNodeWithTag("library-search-results")
        val top = grid.getUnclippedBoundsInRoot().top
        grid.performTouchInput { click(androidx.compose.ui.geometry.Offset((words.left + 20.dp).toPx(), (y - top).toPx())) }
        assertEquals(listOf("episode:e4"), opened)
    }

    @Test fun nothingInTheLibraryLeadsToDiscover() {
        page()
        type("one piece")
        wait("the page says so once the server has looked") { has("Nothing in your library for “one piece”.") }
        compose.onNodeWithTag("library-search-discover").performClick()
        assertEquals(listOf("discover:one piece"), opened)
    }

    @Test fun anOlderServerHasTheTitlesHereLookedThrough() {
        old = true
        page()
        type("saga vinland")
        wait("the title is found by its words, in any order") { has("Vinland Saga") }
        wait("the server was asked") { has("Vinland Saga") && server.seen.any { it.path == "/v1/search" } }
        compose.onNodeWithTag("library-search-field").performTextClearance()
        wait("with the words gone the page is as it began") { has("Start typing to search your library.") }
        type("apothacary")
        wait("and what none of them has is said") { has("Nothing in your library for “apothacary”.") }
    }
}
