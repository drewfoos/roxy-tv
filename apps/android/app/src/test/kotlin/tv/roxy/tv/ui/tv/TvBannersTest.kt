package tv.roxy.tv.ui.tv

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
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.util.Collections

/**
 * Drew 2026-12-21: "on the phone all banners should be vertical while the others
 * shouldn't be". The phone's banners take a title's vertical banner (`PhoneBannerTest`);
 * the TV's keep the landscape backdrop, even for a title (or a Discover title) that has
 * a vertical banner.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class TvBannersTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(3, 2, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private fun images(id: String, vararg types: String) = types.joinToString(",", "{", "}") { """"$it":"/v1/items/$id/images/$it?v=1"""" }
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            paths += path
            if (path.contains("/images/") || path.startsWith("/tmdb/")) {
                asked += path
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            // (A server from before a film's page was one answer.)
            if (path.endsWith("/page")) { ex.sendResponseHeaders(404, -1); ex.close(); return@createContext }
            val base = "http://127.0.0.1:${address.port}"
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items/m1" -> """{"id":"m1","type":"movie","title":"Film","images":${images("m1", "poster", "backdrop", "hero", "logo")}}"""
                "/v1/discover/movie/5" -> """{"tmdbId":5,"type":"movie","title":"Found Film","poster":"$base/tmdb/p.jpg","backdrop":"$base/tmdb/b.jpg","hero":"/v1/discover/movie/5/images/hero?v=abc"}"""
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

    /**
     * The pages' view models work on the main thread, which Robolectric runs only when the
     * test goes idle, and the TV's page moves focus each frame: the clock is held and
     * stepped (step, idle, look), as in HomeImageSizeTest.
     */
    private fun waitFor(ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            if (System.currentTimeMillis() > until) throw AssertionError("asked for: ${synchronized(paths) { paths.toList() }}")
            Thread.sleep(50)
        }
    }

    @Test fun aFilmsPageKeepsTheBackdrop() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { TvMovie(movieId = "m1", fallbackTitle = "Film", onOpenSeries = {}, onOpenMovie = {}) } }
        waitFor { synchronized(asked) { asked.any { it.endsWith("/backdrop") || it.endsWith("/hero") } } }
        repeat(10) { compose.mainClock.advanceTimeBy(50); compose.waitForIdle() }
        val seen = synchronized(asked) { asked.toList() }
        assertTrue("the TV's title page took the vertical banner: $seen", seen.none { it.endsWith("/hero") })
        assertTrue("the TV's title page has no backdrop: $seen", "/v1/items/m1/images/backdrop" in seen)
    }

    @Test fun aDiscoverTitleKeepsTheBackdrop() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { TvDiscoverTitle(type = "movie", tmdbId = 5, onOpenSeries = {}, onOpenMovie = {}) } }
        waitFor { synchronized(asked) { asked.any { it.startsWith("/tmdb/") || it.contains("/hero") } } }
        repeat(10) { compose.mainClock.advanceTimeBy(50); compose.waitForIdle() }
        val seen = synchronized(asked) { asked.toList() }
        assertTrue("the TV's Discover page took the vertical banner: $seen", seen.none { it.contains("/hero") })
        assertTrue("the TV's Discover page has no backdrop: $seen", "/tmdb/b.jpg" in seen)
    }
}
