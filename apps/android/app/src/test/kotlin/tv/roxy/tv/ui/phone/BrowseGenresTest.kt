package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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

/**
 * Browse's head (Drew 2026-12-16: "shouldn't it be a drop down since there's lots of
 * categories?"): the few kinds as chips, the genres behind one chip that opens their list
 * and then names the genre chosen. Over a stand-in library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class BrowseGenresTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val items = """{"id":"i1","type":"series","title":"Bocchi the Rock!","year":2022,"genres":["Comedy","Music"]},""" +
        """{"id":"i2","type":"series","title":"Frieren","year":2023,"genres":["Fantasy"]},{"id":"i3","type":"movie","title":"Perfect Blue","year":1997,"genres":["Thriller"]}"""
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = when (ex.requestURI.path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items" -> """{"items":[$items],"total":3}"""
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

    private fun shown(title: String) = compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()

    @Test fun theGenresAreOneChipThatOpensTheirListAndNamesTheOneChosen() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) } }
        compose.waitUntil(15_000) { shown("Frieren") }
        for (kind in listOf("new", "az", "series", "movies")) compose.onNodeWithTag("browse-$kind").assertExists()
        assertEquals("no genre stands as a chip of its own", 0, compose.onAllNodes(hasTestTag("browse-genre:Comedy")).fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("browse-genres") and hasText("Genres")).performClick()
        compose.waitForIdle()
        for (g in listOf("Comedy", "Fantasy", "Music", "Thriller")) compose.onNodeWithTag("browse-genre:$g").assertExists()
        compose.onNodeWithTag("browse-genre:Fantasy").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("browse-genres") and hasText("Fantasy")).assertExists()
        assertEquals("the grid is the genre's", listOf(true, false, false), listOf("Frieren", "Bocchi the Rock!", "Perfect Blue").map(::shown))
    }
}
