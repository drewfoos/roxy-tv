package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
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
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.util.Collections

/**
 * A Mix card's cover is asked for at the width it is drawn (172 dp): it asked for 720 px,
 * and was sent the 960 px copy, twice the pixels it shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class MixCardSizeTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val asked: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            if (ex.requestURI.path.startsWith("/v1/music/art/")) {
                Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.let { asked += it.groupValues[1].toInt() }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = """{"product":"roxy","id":"srv-1"}""".toByteArray()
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

    @Test fun theCoverIsAskedForAtTheCardsWidth() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { MixCard("Mix 1", "with Artist", art = "4e9b258371eb147185f6489d7aa5f204653ebc42") {} } }
        compose.waitUntil(15_000) { asked.isNotEmpty() }
        val drawn = compose.onAllNodes(hasTestTag("mix-cover"), useUnmergedTree = true).fetchSemanticsNodes().first().size.width
        val widths = synchronized(asked) { asked.toList() }
        assertTrue("the cover asked for at $widths px for a card $drawn px wide", widths.all { it == serverWidth(drawn) })
    }
}
