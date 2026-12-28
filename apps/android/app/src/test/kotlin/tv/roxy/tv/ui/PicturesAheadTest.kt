package tv.roxy.tv.ui

import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session

/**
 * A picture fetched before its page asks for it is fetched once: the page's own asking waits
 * for it. Fetched twice, over a slow line, both were later than the one alone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // (the pictures are read for what they are)
@Config(sdk = [35])
class PicturesAheadTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val server = PictureServer()
    /** The app's own, which its loader waits for. */
    private val ahead by lazy { app.picturesAhead }

    @Before fun signIn() {
        PictureServer.readPicturesHere(app)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    }
    @After fun stop() { server.close(); runBlocking { app.prefs.clearSession() } }

    private fun ask(name: String) = PictureAsk("${server.url}/v1/items/$name/images/backdrop?v=1&w=320", 320, 180)
    private fun <T> untilDone(what: String, look: () -> T?): T {
        val until = System.currentTimeMillis() + 20_000
        while (true) {
            // (The app's main thread is this one: what ends there ends only while it is let run.)
            ShadowLooper.idleMainLooper()
            look()?.let { return it }
            if (System.currentTimeMillis() > until) throw AssertionError("$what; asked for ${server.pictures.map { it.address }}")
            Thread.sleep(5)
        }
    }
    private fun draw(a: PictureAsk): ImageResult {
        val loading = CoroutineScope(Dispatchers.IO).async { SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(a.url).size(a.width, a.height).build()) }
        return untilDone("the picture never came") { if (loading.isCompleted) runBlocking { loading.await() } else null }
    }
    private fun inMemory(a: PictureAsk) = SingletonImageLoader.get(app).memoryCache!!.keys.any { "/items/${a.url.substringAfter("/items/").substringBefore("/")}/" in it.key }

    private fun drawn(a: PictureAsk) = draw(a).let { assertTrue("the page's picture comes: ${(it as? ErrorResult)?.throwable}", it is SuccessResult) }

    @Test fun whoAsksWhileItIsOnItsWayWaitsForIt() {
        server.slow = 300
        ahead.toDisk(ask("a"))
        drawn(ask("a"))
        assertEquals("asked for once", 1, server.asked("a"))
        ahead.toMemory(ask("b"))
        drawn(ask("b"))
        assertEquals(1, server.asked("b"))
    }

    @Test fun aPictureForThePageThatMayNeverOpenIsNotHeldInMemory() {
        ahead.toDisk(ask("a"))
        server.waitFor("a")
        val came = CoroutineScope(Dispatchers.IO).async { ahead.waitFor(ImageRequest.Builder(app).data(ask("a").url).build()) }
        untilDone("a never came") { came.isCompleted.takeIf { it } }
        ahead.toMemory(ask("b"))
        untilDone("b never came to memory: ${SingletonImageLoader.get(app).memoryCache!!.keys}") { inMemory(ask("b")).takeIf { it } }
        assertTrue(!inMemory(ask("a")))
    }

    @Test fun thePressAfterTheRestFetchesNothingAgain() {
        server.slow = 200
        ahead.toDisk(ask("a"))
        ahead.toMemory(ask("a"))
        drawn(ask("a"))
        assertEquals(1, server.asked("a"))
    }

    @Test fun oneThatFailedIsFetchedByThePageItself() {
        server.slow = 200
        server.fail = true
        ahead.toDisk(ask("a"))
        server.waitFor("a")
        server.fail = false
        drawn(ask("a"))
        assertEquals(2, server.asked("a"))
    }
}
