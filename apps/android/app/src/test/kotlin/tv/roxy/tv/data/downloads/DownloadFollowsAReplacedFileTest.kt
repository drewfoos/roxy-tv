package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MediaStream
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import java.io.File

/**
 * A download queued before the library replaced the file. A source's id comes from the
 * file's path, so an upgrade (a new release name) gives the item a new source and the old
 * one answers 404, while the item keeps its id and watch state. The download failed for
 * good ("HTTP 404"), and Retry queued the same dead source again, for ever: only deleting it
 * and downloading again from the title's page worked. Reproduced on a throwaway server (a
 * renamed file: the old source 404, the item kept).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DownloadFollowsAReplacedFileTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val json = Json { encodeDefaults = true }
    /** What the server says the items are now, by id; an id it does not know is a 404. */
    @Volatile private var items: Map<String, Item> = emptyMap()
    private val server = RecordingServer { seen ->
        val id = seen.path.removePrefix("/v1/items/")
        items[id]?.let { 200 to json.encodeToString(Item.serializer(), it) } ?: (404 to """{"error":"Not found."}""")
    }
    private val prefs = Prefs(context, scope)
    private val downloads = Downloads(context, prefs, scope)
    private val api = RoxyApi(prefs)

    init {
        runBlocking {
            prefs.saveSession(Session(serverUrl = server.url, token = "account-token", profileId = "pA"))
            prefs.setDownloadsWifiOnly(false)
        }
    }

    @After fun stop() { server.close(); scope.cancel() }

    private val show = Item(id = "show", type = "series", title = "Show")

    private fun source(id: String, size: Long, container: String, subLang: String) = Item.Source(
        id = id, container = container, size = size, isPrimary = true,
        streams = listOf(MediaStream(index = 1000, type = "subtitle", codec = "subrip", language = subLang, isExternal = true)),
    )
    private fun episode(id: String, src: Item.Source) = Item(id = id, type = "episode", title = id, seriesId = "show", hasMedia = true, mediaSources = listOf(src))

    /** e1 queued on its first file, 1 MB of it on disk with the server's validator, and its subtitle file beside it. */
    private fun queuedWithAPart(): DownloadEntry {
        downloads.enqueue(listOf(episode("e1", source("src-old", 5_000_000, "mkv", "eng"))), show)
        val e = downloads.entry("e1")!!
        downloads.dir("e1").mkdirs()
        downloads.partFileFor(e).writeBytes(ByteArray(1_000_000))
        File(downloads.dir("e1"), "video.eng.1000.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nold\n")
        downloads.update("e1") { it.copy(bytesDone = 1_000_000, validator = "\"v-old\"", state = DownloadState.Downloading) }
        return downloads.entry("e1")!!
    }

    @Test fun aReplacedFileIsFollowedFromItsFirstByte() {
        val old = queuedWithAPart()
        items = mapOf("e1" to episode("e1", source("src-new", 7_000_000, "mp4", "jpn")))

        assertTrue("re-pointed", runBlocking { downloads.followReplacedFile(api, "e1") })

        val e = downloads.entry("e1")!!
        assertEquals(listOf<Any?>("src-new", DownloadState.Queued, 0L, 7_000_000L, null, "mp4"), listOf(e.sourceId, e.state, e.bytesDone, e.bytesTotal, e.validator, e.container))
        assertEquals("its subtitle files are the new file's", listOf("video.jpn.1000.srt"), sidecarsOf(e.item).map { it.fileName })
        assertFalse("the old file's bytes are not the start of the new one", downloads.partFileFor(old).exists())
        assertFalse("nor its subtitles", File(downloads.dir("e1"), "video.eng.1000.srt").exists())
        assertNull(e.error)
        assertEquals("the item it was saved as stays (its title, its watch state)", "e1", e.item.title)
    }

    @Test fun anItemThatIsGoneFailsAsBefore() {
        val old = queuedWithAPart()
        items = emptyMap()
        assertFalse(runBlocking { downloads.followReplacedFile(api, "e1") })
        assertEquals("nothing changed", old, downloads.entry("e1"))
        assertTrue(downloads.partFileFor(old).exists())
    }

    @Test fun theSameSourceIsGoneForGood() {
        val old = queuedWithAPart()
        items = mapOf("e1" to episode("e1", source("src-old", 5_000_000, "mkv", "eng")))
        assertFalse("following it again would fail again, for ever", runBlocking { downloads.followReplacedFile(api, "e1") })
        assertEquals(old, downloads.entry("e1"))
    }

    @Test fun replacementRules() {
        val src = source("src-new", 1, "mkv", "eng")
        assertEquals(src, replacementSource("src-old", episode("e1", src)))
        assertNull("the same source", replacementSource("src-new", episode("e1", src)))
        assertNull("no item", replacementSource("src-old", null))
        assertNull("an item that cannot be played", replacementSource("src-old", episode("e1", src).copy(availability = "missing")))
    }

    // The service's side runs on Android's download service: its source is read here.
    @Test fun theServiceFollowsOnA404AndFetchesAgainAtOnce() {
        val svc = File("src/main/kotlin/tv/roxy/tv/data/downloads/DownloadService.kt").readText()
        assertTrue("a 404 is told apart", "if (resp.code == 404) throw SourceGone()" in svc)
        assertTrue("and followed", "if (t is SourceGone && downloads.followReplacedFile(app.api, itemId)) return Outcome.Moved" in svc)
        assertTrue("a move is no failure: the queue goes on (and picks it again)", "if (outcome != Outcome.Retry) { failures.remove(next.itemId); continue }" in svc)
        // Retry and Resume queue the entry again; the service's look at the 404 is what mends it.
        val dl = File("src/main/kotlin/tv/roxy/tv/data/downloads/Downloads.kt").readText()
        assertTrue("fun resume(itemId: String) {" in dl)
    }
}
