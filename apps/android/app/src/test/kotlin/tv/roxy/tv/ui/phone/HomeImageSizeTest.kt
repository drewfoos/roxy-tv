package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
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
 * Home's pictures are asked for at the width they are drawn: the carousel's slide, the
 * Continue Watching cards, the rows' cards. Asked for at twice their width (the slide at a
 * fixed 480 dp), the phone was sent 1,920 px backdrops for cards 900 px wide (317 KB a
 * picture where 104 KB fills the card) and 960 px posters for cards 390 px wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class HomeImageSizeTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private data class Asked(val item: String, val type: String, val width: Int)
    private val asked: MutableList<Asked> = Collections.synchronizedList(mutableListOf())
    private val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private fun images(id: String, vararg types: String) = types.joinToString(",", "{", "}") { """"$it":"/v1/items/$id/images/$it?v=1"""" }
    private val resumeShow = """{"id":"s1","type":"series","title":"Resume Show","year":2020,"images":${images("s1", "poster", "hero")}}"""
    private val episode = """{"id":"e1","type":"episode","title":"Episode One","seriesId":"s1","seriesTitle":"Resume Show","indexAired":1,"seasonAired":1,"images":${images("e1", "thumb")}}"""
    private val film = """{"id":"m1","type":"movie","title":"Film One","year":2021,"dateCreated":"2026-12-01T00:00:00Z","images":${images("m1", "poster", "backdrop", "hero")}}"""
    private val series = (2..4).joinToString(",") { """{"id":"s$it","type":"series","title":"Row Show $it","year":2019,"dateCreated":"2026-11-0${it}T00:00:00Z","images":${images("s$it", "poster")}}""" }
    private val home = """{"rows":[{"key":"continue","title":"Continue Watching","items":[$episode]},{"key":"recentEpisodes","title":"","items":[]},""" +
        """{"key":"recentMovies","title":"","items":[$film]},{"key":"series","title":"Series","items":[$series]},{"key":"movies","title":"Movies","items":[$film]}]}"""
    // A 2x3 JPEG of one colour: something for the image loader to decode.
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 3, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            paths += path
            Regex("""^/v1/items/([^/]+)/images/([a-z]+)$""").find(path)?.let { m ->
                Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.let { asked += Asked(m.groupValues[1], m.groupValues[2], it.groupValues[1].toInt()) }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/home" -> home
                "/v1/items/s1" -> resumeShow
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

    @Test fun picturesAreAskedForAtTheWidthTheyAreDrawn() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme { PhoneHome(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, onDownloads = {}, onOpenDownloadedTitle = {}, onUnauthorized = {}, bottomInset = 0.dp) }
        }
        val title = mapOf("s1" to "Resume Show", "e1" to "Resume Show", "m1" to "Film One", "s2" to "Row Show 2", "s3" to "Row Show 3", "s4" to "Row Show 4")
        // The slide (the series' hero), the Continue card (the episode's still) and the rows' posters.
        // Home's view model works on the main thread, which Robolectric runs only when the
        // test goes idle; the carousel turns by itself, so the clock is held and stepped:
        // step, idle, look, until the three kinds of picture were asked for.
        val until = System.currentTimeMillis() + 20_000
        while (true) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            val seen = synchronized(asked) { asked.map { it.item to it.type }.toSet() }
            if (("s1" to "hero") in seen && ("e1" to "thumb") in seen && ("s2" to "poster") in seen) break
            if (System.currentTimeMillis() > until) throw AssertionError("pictures asked for: ${synchronized(asked) { asked.toList() }}; paths: ${synchronized(paths) { paths.toList() }}")
            Thread.sleep(100)
        }
        compose.waitForIdle()
        val requests = synchronized(asked) { asked.toList() }
        val wrong = requests.filter { a ->
            val drawn = compose.onAllNodes(hasContentDescription(title.getValue(a.item))).fetchSemanticsNodes().maxOfOrNull { it.size.width } ?: 0
            a.width > tv.roxy.tv.api.serverWidth(drawn + 2) // the server's step at or above what is drawn
        }
        assertTrue("asked wider than drawn: $wrong (all: $requests)", wrong.isEmpty())
    }
}
