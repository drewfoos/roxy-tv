package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Episodes downloaded from their own page were filed under the episode itself as their show:
 * the Downloads page listed each as a show of its own, and "Find more episodes" asked the
 * server for a series by an episode's id, "not found" (Drew 2026-12-20, KonoSuba). Such
 * downloads are filed under their series again, and the series is read from the server (its
 * pictures saved for offline) while it answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FiledUnderSeriesTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { s ->
        when (s.path) {
            "/v1/items/konosuba" -> 200 to """{"id":"konosuba","type":"series","title":"KONOSUBA","images":{"poster":"/v1/items/konosuba/images/poster","backdrop":"/v1/items/konosuba/images/backdrop"}}"""
            else -> 200 to "picture"
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private lateinit var downloads: Downloads

    private fun episode(id: String) = Item(
        id = id, type = "episode", title = id, seriesId = "konosuba", seriesTitle = "KONOSUBA", seasonAired = 1, hasMedia = true,
        mediaSources = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000, isPrimary = true)),
    )
    private val film = Item(id = "film", type = "movie", title = "Film", hasMedia = true, mediaSources = listOf(Item.Source(id = "src-film", container = "mkv", size = 5_000, isPrimary = true)))

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p")) }
        downloads = Downloads(context, prefs, scope)
    }

    @After fun stop() { downloads.deleteAll(); server.close(); scope.cancel() }

    @Test fun episodesFiledUnderThemselvesGoUnderTheirSeries() {
        // As the episode page filed them: each episode its own "show".
        downloads.enqueue(listOf(episode("e1")), episode("e1"))
        downloads.enqueue(listOf(episode("e2")), episode("e2"))
        downloads.enqueue(listOf(film), film)
        val mended = filedUnderTheirSeries(downloads.index.value)
        assertEquals("both episodes under the series", setOf("konosuba"), mended.entries.filterKeys { it != "film" }.values.map { it.titleId }.toSet())
        assertEquals("the film untouched", "film", mended.entries.getValue("film").titleId)
        assertEquals("no show named after an episode is left", setOf("konosuba", "film"), mended.titles.keys)
        assertEquals("the series named as the episode names it", "KONOSUBA", mended.titles.getValue("konosuba").item.title)
        assertTrue(mended.titles.getValue("konosuba").item.isSeries)
        // Filed right already: nothing to do.
        assertTrue(filedUnderTheirSeries(mended) === mended)
    }

    @Test fun aSeriesKnownOnlyByItsNameIsReadAndItsPicturesSaved() {
        downloads.enqueue(listOf(episode("e1")), Item(id = "konosuba", type = "series", title = "KONOSUBA"))
        runBlocking { downloads.mendTitles(api) }
        val title = downloads.index.value.titles.getValue("konosuba")
        assertEquals("/v1/items/konosuba/images/poster", title.item.images["poster"])
        assertEquals(setOf("poster", "backdrop"), title.images.toSet())
        assertTrue(downloads.imageFile("konosuba", "poster").length() > 0)
        // Read once: a full snapshot is not asked for again.
        val asked = server.seen.count { it.path == "/v1/items/konosuba" }
        runBlocking { downloads.mendTitles(api) }
        assertEquals(asked, server.seen.count { it.path == "/v1/items/konosuba" })
    }
}
