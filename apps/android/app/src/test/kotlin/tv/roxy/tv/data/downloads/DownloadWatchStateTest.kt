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
    @Volatile private var pictureAway = false
    private val server = RecordingServer { s ->
        when (s.path) {
            "/v1/items" -> 200 to """{"items":[
                {"id":"e1","type":"episode","title":"One","userData":{"played":true,"playCount":1}},
                {"id":"e2","type":"episode","title":"Two","overview":"What happens in two.","airDate":"2026-10-23","indexAired":2,
                    "images":{"thumb":"/v1/items/e2/images/thumb?v=b"},"userData":{"positionMs":60000}},
                {"id":"e3","type":"episode","title":"Three","userData":{"positionMs":5000}}
            ],"total":3}"""
            "/v1/items/e2/images/thumb" -> if (pictureAway) 503 to "{}" else 200 to "the new picture"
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
        runBlocking { downloads.learnFromServer(api) }
        assertEquals("watched at home", true, downloads.entry("e1")!!.item.userData?.played)
        assertEquals("stopped part-way elsewhere", 60_000L, downloads.entry("e2")!!.positionMs)
        assertEquals("the phone's own progress, not yet sent, is kept", e3Before, downloads.entry("e3")!!.item.userData)
        assertTrue(server.seen.any { it.path == "/v1/items" && "parent=konosuba" in it.query })
    }

    /** Saved while the server had the season's names one off (The Apothecary Diaries, 2026-12-24): the name put right there reaches the phone. */
    @Test fun aNamePutRightOnTheServerReachesTheDownload() {
        val wrong = episode("e2", 2).copy(title = "Eleven", overview = "What happens in eleven.", airDate = "2026-12-11", images = mapOf("thumb" to "/v1/items/e2/images/thumb?v=a"))
        downloads.enqueue(listOf(wrong), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        downloads.imageFile("e2", "thumb").run { parentFile!!.mkdirs(); writeText("the old picture") }
        downloads.update("e2") { it.copy(images = listOf("thumb")) }
        // Watched away and not sent yet: the phone's own progress stays, the name does not.
        downloads.recordProgress("e2", 900_000, reportedToServer = false)
        runBlocking { downloads.learnFromServer(api) }
        val e = downloads.entry("e2")!!
        assertEquals("Two", e.item.title)
        assertEquals("What happens in two.", e.item.overview)
        assertEquals("2026-10-23", e.item.airDate)
        assertEquals(900_000L, e.positionMs)
        assertEquals("the file is the one that was saved", "src-e2", e.sourceId)
        assertEquals("the picture of the right episode", "the new picture", downloads.imageFile("e2", "thumb").readText())

        // Looked at again with nothing changed: the picture is not fetched a second time.
        runBlocking { downloads.learnFromServer(api) }
        assertEquals(1, server.seen.count { it.path == "/v1/items/e2/images/thumb" })
    }

    /** A new picture that does not come leaves the old one, and is asked for again at the next look. */
    @Test fun aPictureThatDoesNotComeLeavesTheOldOne() {
        downloads.enqueue(listOf(episode("e2", 2).copy(images = mapOf("thumb" to "/v1/items/e2/images/thumb?v=a"))), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        downloads.imageFile("e2", "thumb").run { parentFile!!.mkdirs(); writeText("the old picture") }
        downloads.update("e2") { it.copy(images = listOf("thumb")) }
        pictureAway = true
        runBlocking { downloads.learnFromServer(api) }
        assertEquals("the old picture", downloads.imageFile("e2", "thumb").readText())
        pictureAway = false
        runBlocking { downloads.learnFromServer(api) }
        assertEquals("the new picture", downloads.imageFile("e2", "thumb").readText())
    }

    @Test fun aServerThatDoesNotAnswerChangesNothing() {
        server.close()
        downloads.enqueue(listOf(episode("e1", 1)), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        runBlocking { downloads.learnFromServer(api) }
        assertNull(downloads.entry("e1")!!.item.userData)
    }
}
