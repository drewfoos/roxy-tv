package tv.roxy.tv.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.PhoneWatchlist
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.TvMyLists
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * My Lists shown again shows what it read last at once, and reads again behind it. Each
 * visit used to begin with nothing (the phone's History with placeholders, the TV's lists
 * blank) and wait for the server, and on the TV each move of the focus from one tab to the
 * other was such a visit. History is read behind the Watchlist as well, so the first move
 * to it is at once too. The stand-in server answers each list the first time and holds
 * every answer after it, so a page that waits for it shows nothing.
 */
@RunWith(RobolectricTestRunner::class)
class MyListsTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val held = CountDownLatch(1)
    private val historyAsked = AtomicInteger()
    private val watchlistAsked = AtomicInteger()
    private val history = (1..3).joinToString(",") { i ->
        """{"id":"e$i","type":"episode","title":"Episode $i","seriesTitle":"Show $i","seriesId":"s$i","images":{"thumb":"/v1/items/e$i/images/thumb?v=1"}}"""
    }
    private val watchlist = """{"id":"m1","type":"movie","title":"A Saved Film","year":2020,"images":{"poster":"/v1/items/m1/images/poster?v=1"}}"""
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val path = ex.requestURI.path
            val body = when {
                path == "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                path == "/v1/me/history" -> {
                    if (historyAsked.incrementAndGet() > 1) held.await(20, TimeUnit.SECONDS)
                    """{"items":[$history]}"""
                }
                path == "/v1/items" && ex.requestURI.query.orEmpty().contains("favorites=1") -> {
                    if (watchlistAsked.incrementAndGet() > 1) held.await(20, TimeUnit.SECONDS)
                    """{"items":[$watchlist],"total":1}"""
                }
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Before fun signIn() {
        MyLists.forget()
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
    }

    @After fun stop() {
        held.countDown()
        server.stop(0)
        MyLists.forget()
        runBlocking { app.prefs.clearSession() }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    @Test fun thePhonesHistoryShownAgainIsThereAtOnce() {
        compose.setContent { RoxyTheme { PhoneWatchlist(onOpenSeries = {}, onOpenMovie = {}, bottomInset = 0.dp) } }
        readAhead("history:200") // the server's one answer: every read after it is held
        compose.onNodeWithText("History").performClick()
        compose.waitUntil(15_000) { shows("Show 1") }
        // Another of the page's tabs and back: History is made anew, as it is when the page is.
        compose.onNodeWithText("Watchlist").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("History").performClick()
        compose.waitForIdle()
        assertTrue("the history read a moment ago is on screen while the server is asked again", shows("Show 1"))
        compose.waitUntil(15_000) { historyAsked.get() >= 2 }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun theTvsListsShownAgainAreThereAtOnce() {
        val shown = mutableStateOf(true)
        compose.setContent { RoxyTheme { if (shown.value) TvMyLists(onOpenSeries = {}, onOpenMovie = {}) } }
        compose.waitUntil(15_000) { shows("A Saved Film") }
        readAhead("history:100") // the server's one answer: every read after it is held
        compose.onNodeWithText("HISTORY").performClick()
        compose.waitUntil(15_000) { shows("Show 1") }
        // The page left and opened again: it begins on the Watchlist.
        shown.value = false
        compose.waitForIdle()
        shown.value = true
        compose.waitForIdle()
        assertTrue("the watchlist read before is on screen while the server is asked again", shows("A Saved Film"))
        // Asked while its tab is still there: leaving a tab gives its request up, and on a slow
        // machine that was before the request had gone out (11 of 250 rounds on one core).
        compose.waitUntil(15_000) { watchlistAsked.get() >= 2 }
        compose.onNodeWithText("HISTORY").performClick()
        compose.waitForIdle()
        assertTrue("and so is the history", shows("Show 1"))
        compose.waitUntil(15_000) { historyAsked.get() >= 2 }
    }

    /** History read behind the Watchlist: written down once its answer is in. */
    private fun readAhead(list: String) = compose.waitUntil(15_000) { MyLists.get(MyLists.key(app, list)) != null }

    @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    @Test fun thePhonesHistoryIsThereAtOnceTheFirstTimeToo() {
        compose.setContent { RoxyTheme { PhoneWatchlist(onOpenSeries = {}, onOpenMovie = {}, bottomInset = 0.dp) } }
        readAhead("history:200")
        compose.onNodeWithText("History").performClick()
        compose.waitForIdle()
        assertTrue("History, read behind the Watchlist, is on screen while its tab asks again", shows("Show 1"))
        compose.waitUntil(15_000) { historyAsked.get() >= 2 }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun theTvsHistoryIsThereAtOnceTheFirstTimeToo() {
        compose.setContent { RoxyTheme { TvMyLists(onOpenSeries = {}, onOpenMovie = {}) } }
        compose.waitUntil(15_000) { shows("A Saved Film") }
        readAhead("history:100")
        compose.onNodeWithText("HISTORY").performClick()
        compose.waitForIdle()
        assertTrue("History, read behind the Watchlist, is on screen while its tab asks again", shows("Show 1"))
        compose.waitUntil(15_000) { historyAsked.get() >= 2 }
    }
}
