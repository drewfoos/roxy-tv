package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * A download kept the watch state of the day it was made: an episode watched at home
 * afterwards was still "Play S1 E1" on the plane (offline audit OV-1, 2026-12-20). The
 * server's watch state is taken in while it answers, except where this phone has progress the
 * server has not had yet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DownloadWatchStateTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { s ->
        when (s.path) {
            "/v1/items" -> 200 to """{"items":[
                {"id":"e1","type":"episode","title":"One","userData":{"played":true,"playCount":1}},
                {"id":"e2","type":"episode","title":"Two","userData":{"positionMs":60000}},
                {"id":"e3","type":"episode","title":"Three","userData":{"positionMs":5000}}
            ],"total":3}"""
            else -> 404 to "{}"
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private lateinit var downloads: Downloads

    private fun episode(id: String, index: Int) = Item(
        id = id, type = "episode", title = id, seriesId = "konosuba", seasonAired = 1, indexAired = index, hasMedia = true,
        mediaSources = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000, isPrimary = true)),
    )

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) }
        downloads = Downloads(context, prefs, scope)
    }

    @After fun stop() { downloads.deleteAll(); server.close(); scope.cancel() }

    @Test fun watchedElsewhereReachesTheDownloads() {
        downloads.enqueue(listOf(episode("e1", 1), episode("e2", 2), episode("e3", 3)), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        // Watched on this phone away, not sent yet: the phone's own stays.
        downloads.recordProgress("e3", 900_000, reportedToServer = false)
        val e3Before = downloads.entry("e3")!!.item.userData
        runBlocking { downloads.learnWatchState(api) }
        assertEquals("watched at home", true, downloads.entry("e1")!!.item.userData?.played)
        assertEquals("stopped part-way elsewhere", 60_000L, downloads.entry("e2")!!.positionMs)
        assertEquals("the phone's own progress, not yet sent, is kept", e3Before, downloads.entry("e3")!!.item.userData)
        assertTrue(server.seen.any { it.path == "/v1/items" && "parent=konosuba" in it.query })
    }

    @Test fun aServerThatDoesNotAnswerChangesNothing() {
        server.close()
        downloads.enqueue(listOf(episode("e1", 1)), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        runBlocking { downloads.learnWatchState(api) }
        assertNull(downloads.entry("e1")!!.item.userData)
    }
}
