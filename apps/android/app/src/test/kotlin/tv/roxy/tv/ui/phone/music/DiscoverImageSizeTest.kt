package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverNamed
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.util.Collections

/**
 * A suggestion's picture is the server's own copy (never an address of the source's), asked
 * for at the width it is drawn, at the server's step at or above it: a card 98 dp wide on
 * a phone of three pixels a dp asks for the 320 px copy, as a song's card on Home does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DiscoverImageSizeTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val asked: MutableList<Pair<String, Int>> = Collections.synchronizedList(mutableListOf())
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            if (ex.requestURI.path.startsWith("/v1/music/")) {
                Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.let { asked += ex.requestURI.path to it.groupValues[1].toInt() }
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

    @Test fun aSuggestionsCoverIsTheServersCopyAtTheCardsWidth() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        val card = DiscoverCard(kind = "song", ref = "s-one", key = "k-one", title = "One", artists = listOf(DiscoverNamed("Kite")), art = "p-one")
        compose.setContent { RoxyTheme { MusicColors { DiscoverSongCard(card, null, canGet = false) } } }
        compose.waitUntil(15_000) { asked.isNotEmpty() }
        val drawn = compose.onAllNodes(hasTestTag("discover-song"), useUnmergedTree = true).fetchSemanticsNodes().first().size.width
        val seen = synchronized(asked) { asked.toList() }
        assertEquals("from Discover's own picture address, by its key", setOf("/v1/music/discover/art/p-one"), seen.map { it.first }.toSet())
        assertTrue("the cover asked for at ${seen.map { it.second }} px for a card $drawn px wide", seen.all { it.second == serverWidth(drawn) })
        assertEquals(320, serverWidth(drawn))
    }
}
