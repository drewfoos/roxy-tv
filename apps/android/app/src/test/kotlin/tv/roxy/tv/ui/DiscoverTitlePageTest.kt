package tv.roxy.tv.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.PhoneDiscoverDetail
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.TvDiscoverTitle

/**
 * A title's page on Discover comes in one answer: what is in it is on the page when it opens,
 * what the server had not read yet is asked for by itself, and facts that are hours old are
 * shown and asked for again behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiscoverTitlePageTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var stale = false
    @Volatile private var films: String? = """{"requestsEnabled":true,"films":[{"anilistId":1,"tmdbId":11,"title":"Between","afterSeason":1,"eligible":true,"withRequest":true}]}"""
    @Volatile private var details: String? = """{"item":{"id":"","type":"movie","title":"The Film","overview":"A long story."},"directors":["A Director"]}"""
    @Volatile private var request = "null"
    private fun title(name: String, stale: Boolean = false) =
        """{"tmdbId":7,"type":"tv","title":"$name","isAnime":true,"requestsEnabled":true,"stale":$stale,"request":$request,"seasons":[{"number":1,"name":"Season 1","episodes":13,"requested":${request != "null"}}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/discover/tv/7/page" -> 200 to """{"title":${title(if (stale) "As it was" else "The Show", stale)},"films":$films,"details":null}"""
            "/v1/discover/tv/7" -> 200 to title("The Show")
            "/v1/discover/tv/7/films" -> 200 to """{"requestsEnabled":true,"films":[{"anilistId":2,"tmdbId":12,"title":"Asked apart","afterSeason":1,"eligible":true}]}"""
            "/v1/discover/movie/8/page" -> 200 to """{"title":{"tmdbId":8,"type":"movie","title":"The Film","requestsEnabled":true},"films":null,"details":$details}"""
            "/v1/discover/movie/8/details" -> 200 to """{"item":{"id":"","type":"movie","title":"The Film","overview":"A long story."},"directors":["Asked Apart"]}"""
            "/v1/discover/request" -> { request = """{"id":"r1","status":"sent"}"""; 200 to request }
            else -> 404 to "{}"
        }
    }

    @Before fun start() { titlePages.clear(); runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) } }
    @After fun stop() { server.close(); titlePages.clear(); runBlocking { app.prefs.clearSession() } }

    private fun settle() { ShadowLooper.idleMainLooper(); compose.waitForIdle() }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) { settle(); if (ok()) return; if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${asked()}"); Thread.sleep(10) }
    }
    private fun later() { val until = System.currentTimeMillis() + 500; while (System.currentTimeMillis() < until) { settle(); Thread.sleep(10) } }
    private fun shown(text: String, part: Boolean = false) = compose.onAllNodes(hasText(text, substring = part), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun asked() = server.seen.map { it.path }.filter { it.startsWith("/v1/discover/") }
    private fun phone(type: String, id: Int) = compose.setContent { RoxyTheme { PhoneDiscoverDetail(type, id, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) } }

    @Test @Config(qualifiers = "w412dp-h1800dp-port-xxhdpi")
    fun aSeriesWithItsFilmsOnThePhone() {
        phone("tv", 7)
        waitFor("the page") { shown("Between") }
        assertTrue("the button knows what it sends", shown("Request + 1 film"))
        assertFalse(compose.onAllNodes(hasTestTag("films-pending"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        later()
        assertEquals("one answer has it all", listOf("/v1/discover/tv/7/page"), asked())
        assertEquals("The Show", app.pages.remembered("tv:7")?.title?.title)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun aSeriesWithItsFilmsOnTheTv() {
        compose.setContent { RoxyTheme { TvDiscoverTitle("tv", 7, onOpenSeries = {}, onOpenMovie = {}) } }
        waitFor("the page") { shown("Between") }
        later()
        assertEquals("one answer has it all", listOf("/v1/discover/tv/7/page"), asked())
    }

    @Test @Config(qualifiers = "w412dp-h1800dp-port-xxhdpi")
    fun filmsTheServerHadNotReadAreAskedForByThemselves() {
        films = null
        phone("tv", 7)
        waitFor("the films") { shown("Asked apart") }
        later()
        assertEquals(listOf("/v1/discover/tv/7/page", "/v1/discover/tv/7/films"), asked())
    }

    @Test @Config(qualifiers = "w412dp-h1800dp-port-xxhdpi")
    fun aRequestSentReadsTheFilmsAgain() {
        phone("tv", 7)
        waitFor("the page") { shown("Request + 1 film") }
        compose.onNode(hasText("Request + 1 film")).performClick()
        waitFor("which films it brought is the server's word") { "/v1/discover/tv/7/films" in asked() && shown("Asked apart") }
    }

    @Test @Config(qualifiers = "w412dp-h1800dp-port-xxhdpi")
    fun factsOfHoursAgoAreShownAndReadAgain() {
        stale = true
        phone("tv", 7)
        waitFor("the facts of now") { shown("The Show") }
        later()
        assertEquals("(the films came with the page and nothing moved)", listOf("/v1/discover/tv/7/page", "/v1/discover/tv/7"), asked())
    }

    @Test @Config(qualifiers = "w412dp-h2400dp-port-xxhdpi")
    fun aFilmWithWhoMadeIt() {
        phone("movie", 8)
        waitFor("its details") { shown("A Director", part = true) }
        later()
        assertEquals(listOf("/v1/discover/movie/8/page"), asked())
    }

    @Test @Config(qualifiers = "w412dp-h2400dp-port-xxhdpi")
    fun aFilmWhoseDetailsWereNotRead() {
        details = null
        phone("movie", 8)
        waitFor("its details") { shown("Asked Apart", part = true) }
        later()
        assertEquals(listOf("/v1/discover/movie/8/page", "/v1/discover/movie/8/details"), asked())
    }

    @Test @Config(qualifiers = "w412dp-h1800dp-port-xxhdpi")
    fun aTitleSeenBeforeIsThereAtOnce() {
        runBlocking { app.pages.ahead.read(app.pages.title("tv", 7), first = true) }
        server.close()
        phone("tv", 7)
        settle()
        assertTrue("with nobody answering", shown("Between") && shown("Request + 1 film"))
    }
}
