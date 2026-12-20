package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import java.io.File

/**
 * A whole show's downloads deleted at once (Drew 2026-12-20: "we need to be able to delete
 * entire shows at once all we have is delete all"): every episode of that show and its
 * folders go in one change of the index; another show's downloads and a movie stay.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DeleteTitleTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)
    private lateinit var downloads: Downloads

    private fun source(id: String) = listOf(Item.Source(id = "src-$id", container = "mkv", size = 5_000, isPrimary = true))
    private fun episode(id: String, show: String) = Item(id = id, type = "episode", title = id, seriesId = show, hasMedia = true, mediaSources = source(id))
    private val showA = Item(id = "showA", type = "series", title = "Show A")
    private val showB = Item(id = "showB", type = "series", title = "Show B")
    private val film = Item(id = "film", type = "movie", title = "Film", hasMedia = true, mediaSources = source("film"))

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p")) }
        downloads = Downloads(context, prefs, scope)
    }

    @After fun stop() { downloads.deleteAll(); scope.cancel() }

    private fun write(id: String) = File(downloads.dir(id), "video.mkv.part").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64)) }

    @Test fun aShowsDownloadsGoTogetherAndNothingElse() {
        downloads.enqueue(listOf(episode("a1", "showA"), episode("a2", "showA"), episode("a3", "showA")), showA)
        downloads.enqueue(listOf(episode("b1", "showB")), showB)
        downloads.enqueue(listOf(film), film)
        listOf("a1", "a2", "a3", "b1", "film").forEach { write(it) }
        val writes = mutableListOf<Int>()
        val counting = scope.launch { downloads.index.collect { writes += it.entries.size } }

        runBlocking { downloads.deleteTitle("showA").join() }
        counting.cancel()

        assertEquals("only show A's episodes went", setOf("b1", "film"), downloads.index.value.entries.keys)
        assertEquals("the titles left are the others'", setOf("showB", "film"), downloads.titles().map { it.id }.toSet())
        assertEquals("in one change of the index (5 -> 2, never 4 or 3 on the way)", listOf(5, 2), writes)
        listOf("a1", "a2", "a3").forEach { assertFalse("$it's folder is gone", downloads.dir(it).exists()) }
        listOf("b1", "film").forEach { assertTrue("$it's folder stays", downloads.dir(it).exists()) }
    }

    @Test fun aMoviesDownloadGoesTheSameWay() {
        downloads.enqueue(listOf(film), film)
        downloads.enqueue(listOf(episode("b1", "showB")), showB)
        runBlocking { downloads.deleteTitle("film").join() }
        assertEquals(setOf("b1"), downloads.index.value.entries.keys)
    }
}
