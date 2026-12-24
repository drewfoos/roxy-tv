package tv.roxy.tv

import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session

/**
 * The loader of pictures is one a process, and it fetches through the app it was made for. A
 * device has one app a process; the unit tests have one a test, and every test's pictures went
 * through the app of whichever test had loaded one first, with that app's sign-in and its idea
 * of whether the server is there. Each app has a loader of its own. (Tests that wait for a
 * picture to be asked for, as `DiscoverImageSizeTest` and `PhoneBannerTest`, failed now and then
 * in a whole run in December 2026: this is the likely cause, not a proven one.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PictureLoaderPerAppTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var server: RecordingServer? = null

    @After fun stop() {
        server?.close()
        runBlocking { app.prefs.clearSession() }
    }

    private fun load(address: String) = runBlocking {
        withContext(Dispatchers.IO) { withTimeout(20_000) { SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(address).build()) } }
    }

    @Test fun a_anAppWhoseServerIsAwayLoadsAPicture() {
        val gone = RecordingServer().also { it.close() }.url
        runBlocking { app.prefs.saveSession(Session(serverUrl = gone, token = "t", profileId = "p")) }
        assertTrue(load("$gone/v1/items/x/images/poster?v=1&w=320") is ErrorResult)
    }

    @Test fun b_theNextAppsPicturesAreAskedForByItsOwn() {
        val s = RecordingServer { """{"product":"roxy","id":"srv-1"}""".let { b -> 200 to b } }.also { server = it }
        runBlocking { app.prefs.saveSession(Session(serverUrl = s.url, token = "t2", profileId = "p")) }
        load("${s.url}/v1/items/x/images/poster?v=1&w=320")
        val asked = s.seen.filter { it.path.endsWith("/images/poster") }
        assertTrue("the picture was asked for", asked.isNotEmpty())
        assertTrue("with this app's own sign-in", asked.all { it.header("authorization") == "Bearer t2" })
    }
}
