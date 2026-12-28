package tv.roxy.tv.ui.phone

import android.os.Looper
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A film's page on the phone: its buttons are in the page (Play and Download across it),
 * with no list holding the film a second time and no bar at the foot, and what is like it
 * under them.
 */
@RunWith(RobolectricTestRunner::class)
// (Tall, so the whole page is laid out.)
@Config(sdk = [35], qualifiers = "w412dp-h2400dp-port-xxhdpi")
class PhoneFilmTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var at = 0L
    @Volatile private var extras = """{"items":[]}"""
    @Volatile private var similar = 200
    /** The film belongs to no series. */
    @Volatile private var alone = false
    private val server: RecordingServer = RecordingServer { r -> answer(r.path) }
    private fun answer(path: String): Pair<Int, String> =
        when (path) {
            // (All of it in one answer, made of the same parts; what is like it by itself when that is to fail.)
            "/v1/items/m1/page" -> 200 to """{"item":${answer("/v1/items/m1").second},"partOf":${if (alone) "[]" else """[{"id":"s1","type":"series","title":"The Show"}]"""},
                "similar":${if (similar == 200) answer("/v1/items/m1/similar").second.removePrefix("{\"items\":").removeSuffix("}") else "null"},"extras":${extras.removePrefix("{\"items\":").removeSuffix("}")},"details":${answer("/v1/items/m1/details").second}}"""
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/items/m1" -> 200 to """{"id":"m1","type":"movie","title":"The Film","year":2016,"runtimeMs":7800000,"overview":"What it is about.","genres":["Drama"],"officialRating":"PG-13",
                "userData":{"positionMs":$at,"played":false},"mediaSources":[{"id":"src","size":2147483648,"durationMs":7800000}]}"""
            "/v1/items/m1/related" -> 200 to if (alone) "{}" else """{"partOf":[{"id":"s1","type":"series","title":"The Show"}]}"""
            "/v1/items/m1/similar" -> similar to """{"items":[{"tmdbId":1,"type":"movie","title":"Not here"},{"tmdbId":2,"type":"movie","title":"Here","libraryItemId":"m2"},{"tmdbId":3,"type":"tv","title":"Third"}]}"""
            "/v1/items/m1/extras" -> 200 to extras
            "/v1/items/m1/details" -> 200 to """{"item":{"id":"m1","type":"movie","title":"The Film"},"directors":["A Director"],"cast":[{"name":"An Actor"}]}"""
            else -> 200 to "{}"
        }
    private val opened = mutableListOf<String>()

    @Before fun signIn() { movieSides.clear(); runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) } }
    @After fun stop() { server.close(); movieSides.clear(); runBlocking { app.prefs.clearSession() } }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (runCatching(cond).getOrDefault(false)) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the server saw ${server.seen.map { it.path }}")
            Thread.sleep(20)
        }
    }
    private fun count(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun has(text: String) = count(text) > 0
    private fun tagged(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun page() {
        compose.setContent {
            RoxyTheme { PhoneMovie("m1", "The Film", onBack = {}, onOpenSeries = { opened += "series:" + it.id }, onOpenDetails = { opened += "details" }, onOpenMovie = { opened += "movie:" + it.id }, onOpenDiscover = { opened += "discover:" + it.tmdbId }) }
        }
        waitFor("the page is whole") { has("Director: A Director") && !tagged("alike-pending") }
    }

    @Test fun theFilmsButtonsAreInItsPageAndItIsNotListedAgain() {
        page()
        assertEquals("one Play, in the page: no bar at its foot", 1, count("Play"))
        assertFalse(has("Start watching"))
        assertTrue(has("Download  ·  2.0 GB"))
        val play = compose.onNodeWithTag("film-play").fetchSemanticsNode().size
        val download = compose.onNodeWithTag("film-download").fetchSemanticsNode().size
        assertEquals("Download is as wide as Play", play.width, download.width)
        compose.onNodeWithTag("film-play").assertHeightIsAtLeast(44.dp)
        assertTrue("both across the page", play.width > compose.onNodeWithTag("film-story").fetchSemanticsNode().size.width * 0.98f)
        // (A film with no pictures: its name stands for its banner and for its logo, and in the strip at the top.)
        assertEquals("the film is not a row of its own as well", 3, count("The Film"))
        assertFalse(has("Movie"))
        assertTrue(has("What it is about.") && has("Starring: An Actor") && has("Director: A Director"))
        compose.onNodeWithTag("film-credits").performClick()
        assertEquals(listOf("details"), opened)
    }

    @Test fun aFilmBegunSaysHowMuchIsLeft() {
        at = 4_020_000 // 67 of 130 minutes
        page()
        assertTrue(has("Resume") && has("1h 3m left"))
        assertFalse(has("Play"))
    }

    @Test fun whatItBelongsToIsFirstAndEachOpensItsOwnPage() {
        page()
        for (t in listOf("The Show", "Not here", "Here", "Third")) assertTrue(t, has(t))
        for (t in listOf("The Show", "Not here", "Here")) compose.onAllNodes(hasText(t))[0].performClick()
        assertEquals(listOf("series:s1", "discover:1", "movie:m2"), opened)
        assertFalse("no tab for extras it has none of", has("Extras"))
    }

    @Test fun itsExtrasHaveATabBehindTheOther() {
        extras = """{"items":[{"id":"x1","type":"extra","title":"How it was made","extraType":"behindthescenes"}]}"""
        page()
        waitFor("the tab") { has("Extras") }
        assertFalse(has("How it was made"))
        compose.onAllNodes(hasText("Extras"))[0].performClick()
        waitFor("the extra") { has("How it was made") }
        assertFalse(has("The Show"))
    }

    @Test fun aListThatCouldNotBeReadIsNotSaidToBeEmpty() {
        similar = 500
        alone = true
        page()
        waitFor("it says so") { has("What is like this could not be read. Tap to try again.") }
        similar = 200
        compose.onAllNodes(hasText("What is like this could not be read. Tap to try again."))[0].performClick()
        waitFor("it is read") { has("Here") }
    }

    @Test fun theSignsUnderTheStory() {
        page()
        for (says in listOf("Add to Watchlist", "Mark as watched", "Details", "Share")) assertTrue(says, compose.onAllNodes(hasContentDescription(says)).fetchSemanticsNodes().isNotEmpty())
        compose.onAllNodes(hasContentDescription("Add to Watchlist"))[0].performClick()
        waitFor("the sign says it at once") { compose.onAllNodes(hasContentDescription("On your Watchlist")).fetchSemanticsNodes().isNotEmpty() }
        waitFor("and the server is told") { server.seen.any { it.method != "GET" && "favorite" in it.path.lowercase() || "watchlist" in it.path.lowercase() } }
    }

    @Test fun theDownloadsButtonSaysWhereItStands() {
        val film = Item(id = "m1", type = "movie", title = "The Film", mediaSources = listOf(Item.Source(id = "src", size = 2_147_483_648)))
        fun words(state: DownloadState, done: Long = 0) = filmDownloadWords(film, DownloadEntry(itemId = "m1", sourceId = "src", item = film, titleId = "m1", state = state, bytesTotal = 1_000, bytesDone = done))
        assertEquals("Download  ·  2.0 GB", filmDownloadWords(film, null))
        assertEquals("Download", filmDownloadWords(film.copy(mediaSources = emptyList()), null))
        assertEquals("Downloading  ·  40%", words(DownloadState.Downloading, 400))
        assertEquals("Queued", words(DownloadState.Queued))
        assertEquals("Paused  ·  40%", words(DownloadState.Paused, 400))
        assertEquals("Waiting for Wi-Fi", words(DownloadState.WaitingForWifi))
        assertEquals("Download failed", words(DownloadState.Failed))
        assertTrue(words(DownloadState.Done, 1_000).startsWith("Downloaded  ·  "))
    }
}
