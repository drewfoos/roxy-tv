package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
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
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RelatedEntry
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.util.Collections

/**
 * A series' pictures are asked for at the width they are drawn (at the server's step at or
 * above it): an episode's thumbnail asked for twice its 150 dp (the whole 59 KB still,
 * where 29 KB fills the tile), "more like this" posters twice a fixed 108 dp (124 KB where
 * 45 KB fills one), the details page's picture at 2 x 420 dp (2,560 px for a 220 dp box).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SeriesImageSizeTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private data class Asked(val item: String, val type: String, val width: Int)
    private val asked: MutableList<Asked> = Collections.synchronizedList(mutableListOf())
    private fun images(id: String, vararg types: String) = types.associateWith { "/v1/items/$id/images/$it?v=1" }
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            Regex("""^/v1/items/([^/]+)/images/([a-z]+)$""").find(path)?.let { m ->
                Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.let { asked += Asked(m.groupValues[1], m.groupValues[2], it.groupValues[1].toInt()) }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items/s1/details" -> """{"item":{"id":"s1","type":"series","title":"Show","images":{"backdrop":"/v1/items/s1/images/backdrop?v=1"}}}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }

    @After fun stop() {
        server.stop(0)
        runBlocking { app.prefs.clearSession() }
    }

    private fun waitFor(n: Int) = compose.waitUntil(15_000) { asked.size >= n }

    private fun drawnWidth(description: String) =
        compose.onAllNodes(hasContentDescription(description), useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.size.width }

    @Test fun anEpisodesThumbnail() {
        val ep = Item(id = "e1", type = "episode", title = "Pilot", seasonAired = 1, indexAired = 1, images = images("e1", "thumb"))
        compose.setContent { RoxyTheme { PhoneEpisodeRow(ep, app.api, onClick = {}, onDownload = {}, onMarkWatched = {}) } }
        waitFor(1)
        val drawn = drawnWidth(ep.episodeCode)
        val widths = synchronized(asked) { asked.map { it.width } }
        assertTrue("a thumbnail drawn $drawn px wide asked for at $widths", widths.all { it == serverWidth(drawn) })
    }

    @Test fun moreLikeThisPosters() {
        val row = (1..2).map { i -> RelatedEntry(relation = "sequel", provider = "anilist", providerId = "$i", title = "Related $i", inLibrary = true, item = Item(id = "r$i", type = "series", title = "Related $i", images = images("r$i", "poster"))) }
        compose.setContent { RoxyTheme { RelatedGridRow(row, app.api, onOpen = {}) } }
        waitFor(2)
        val requests = synchronized(asked) { asked.toList() }
        val wrong = requests.filter { it.width != serverWidth(drawnWidth("Related " + it.item.removePrefix("r"))) }
        assertTrue("posters asked for wider or narrower than their cells: $wrong", wrong.isEmpty())
    }

    @Test fun theDetailsPagesPicture() {
        compose.setContent { RoxyTheme { PhoneDetails(itemId = "s1", fallbackTitle = "Show", onBack = {}) } }
        waitFor(1)
        val box = compose.onAllNodes(hasTestTag("details-art"), useUnmergedTree = true).fetchSemanticsNodes().first().size
        val needed = maxOf(box.width, box.height * 16 / 9)
        val widths = synchronized(asked) { asked.map { it.width } }
        assertTrue("a picture filling a ${box.width}x${box.height} px box asked for at $widths", widths.all { it == serverWidth(needed) })
    }
}
