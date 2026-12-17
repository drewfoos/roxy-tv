package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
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
 * Browse's posters are asked for at the width their cells are drawn (the server keeps a
 * copy that size). Asked for at twice a fixed 108 dp, the phone was sent the whole
 * original for most of them: 178 KB a poster on average, for cells about 320 px wide
 * that a 46 KB copy fills.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class BrowsePosterSizeTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val asked: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    private val items = (1..6).joinToString(",") { i ->
        """{"id":"i$i","type":"series","title":"Show $i","year":2020,"genres":["Drama"],"images":{"poster":"/v1/items/i$i/images/poster?v=1"}}"""
    }
    // A 2x3 JPEG of one colour: something for the image loader to decode.
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 3, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            if (path.endsWith("/images/poster")) {
                Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.let { asked += it.groupValues[1].toInt() }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items" -> """{"items":[$items],"total":6}"""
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

    @Test fun postersAreAskedForAtTheWidthTheyAreDrawn() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Show 1").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) { asked.size >= 6 }
        val drawn = compose.onAllNodes(hasTestTag("browse-tile")).fetchSemanticsNodes().first().size.width
        val widths = synchronized(asked) { asked.toList() }
        // The server's width at or above the tile's (its copies come in steps: tv.roxy.tv.api.serverWidth).
        assertTrue("posters asked for at $widths px for tiles $drawn px wide", widths.all { it == tv.roxy.tv.api.serverWidth(drawn) })
    }
}
