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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.PicturesKept

/**
 * The loader of pictures is one a process, and it fetches through the app it was made for. A
 * device has one app a process; the unit tests have one a test, and every test's pictures went
 * through the app of whichever test had loaded one first, with that app's sign-in and its idea
 * of whether the server is there. Each app has a loader of its own, and pictures of its own on
 * disk. Tests that wait for a picture to be asked for (`SeriesImageSizeTest`, `PhoneBannerTest`)
 * failed now and then in a whole run in December 2026: the loader keeps its pictures in the
 * system's folder for temporary files, which on a computer outlives the test and the run, under
 * their address; a stand-in server gets a port at random, and with a port that had been used
 * before, the picture was on disk already and nobody asked for it (63 of 800 rounds, with the
 * folder of a week's runs).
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

    /** The server's "no such picture" was kept as the picture, and read from the disk from then on: a cover made since stayed a stand-in. */
    @Test fun d_aPictureThatWasNotThereIsAskedForAgain() {
        var answer = 404
        val s = RecordingServer { r -> if ("/manga/art/" in r.path) answer to """{"error":"not now"}""" else 200 to """{"product":"roxy","id":"srv-1"}""" }.also { server = it }
        runBlocking { app.prefs.saveSession(Session(serverUrl = s.url, token = "t3", profileId = "p")) }
        fun asked() = s.seen.count { "/v1/manga/art/" in it.path }
        for (code in listOf(404, 500, 503)) {
            answer = code
            val (address, before) = "${s.url}/v1/manga/art/${"%03d".format(code).repeat(14).take(40)}?w=320" to asked()
            repeat(2) { assertTrue(load(address) is ErrorResult) }
            assertEquals("asked each time after a $code", before + 2, asked())
        }
    }

    /** A phone that has such an answer from an older build asks all the same. */
    @Test fun e_norIsOneThatAnOlderBuildKept() = runBlocking {
        val asked = coil3.network.NetworkRequest("https://server/v1/manga/art/x")
        val options = coil3.request.Options(app)
        val kept = PicturesKept.read(coil3.network.NetworkResponse(code = 404), asked, options)
        assertSame(asked, kept.request)
        assertNull(kept.response)
        val picture = coil3.network.NetworkResponse(code = 200)
        assertSame("a picture is read from the disk", picture, PicturesKept.read(picture, asked, options).response)
    }

    @Test fun c_picturesAreKeptInTheAppsOwnFolder() {
        val kept = SingletonImageLoader.get(app).diskCache!!.directory.toFile()
        assertTrue("kept in $kept, where the next test finds them", kept.startsWith(app.cacheDir))
    }
}
