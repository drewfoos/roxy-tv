package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.util.Collections

/**
 * "Remove from Continue Watching" in a Continue Watching card's menu: the card goes, the
 * server is told (DELETE /v1/me/continue/{id}, the show then stays off until it is played
 * again) and Home is read again. (Only ContinueRow hands its cards' menus the entry.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class ContinueRemoveTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile private var removed = false
    private val episode = """{"id":"e1","type":"episode","title":"Episode One","seriesId":"s1","seriesTitle":"Resume Show","indexAired":1,"seasonAired":1}"""
    private fun home() = """{"rows":[{"key":"continue","title":"Continue Watching","items":[${if (removed) "" else episode}]}]}"""
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            calls += "${ex.requestMethod} $path"
            if (ex.requestMethod == "DELETE" && path == "/v1/me/continue/e1") {
                removed = true
                ex.sendResponseHeaders(204, -1)
                ex.close()
                return@createContext
            }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/home" -> home()
                "/v1/items/s1" -> """{"id":"s1","type":"series","title":"Resume Show"}"""
                "/v1/items/s1/next" -> """{"item":$episode}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @After fun stop() {
        server.stop(0)
        runBlocking { app.prefs.clearSession() }
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            if (ok()) return
            if (System.currentTimeMillis() > end) throw AssertionError("$what; calls: ${synchronized(calls) { calls.toList() }}")
            Thread.sleep(50)
        }
    }

    @Test fun aCardTakenOffContinueWatching() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme { PhoneHome(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, onDownloads = {}, onOpenDownloadedTitle = {}, onUnauthorized = {}, bottomInset = 0.dp) }
        }
        until("Continue Watching was not drawn") { compose.onAllNodesWithText("Continue Watching").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Remove from Continue Watching").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("More").onFirst().performClick()
        until("the Continue Watching card's menu did not offer it") { compose.onAllNodesWithText("Remove from Continue Watching").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Remove from Continue Watching").onFirst().performClick()
        until("the card did not go") { compose.onAllNodesWithText("Continue Watching").fetchSemanticsNodes().isEmpty() }
        until("Home was not read again") { synchronized(calls) { calls.count { it == "GET /v1/home" } } >= 2 }
        assertEquals(1, synchronized(calls) { calls.count { it == "DELETE /v1/me/continue/e1" } })
    }
}
