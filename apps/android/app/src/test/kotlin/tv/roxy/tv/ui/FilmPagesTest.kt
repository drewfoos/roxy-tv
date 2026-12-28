package tv.roxy.tv.ui

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.detail.movieSides

/** A film's page is read before it opens, once, and never handed over when it says what is no longer so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FilmPagesTest {
    @Volatile private var lacks = false
    @Volatile private var slow = 0L
    private val server = RecordingServer { r ->
        val id = r.path.split("/").getOrNull(3)
        when {
            r.path.endsWith("/page") && !lacks -> { if (slow > 0) Thread.sleep(slow); 200 to """{"item":{"id":"$id","type":"movie","title":"Film $id","images":{"backdrop":"/b"}},"partOf":[],"similar":[],"extras":[]}""" }
            else -> 404 to "{}"
        }
    }
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<android.app.Application>(), prefsScope)
    private val api = RoxyApi(prefs)
    private val items = ItemCache()
    // One thread, as the app's main thread is.
    private val main = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    @Volatile private var clock = 0L
    @Volatile private var profile = "p"
    private val disk = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val memory = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val pages = FilmPages(
        api, items, scope,
        pictures = { listOf(PictureAsk("banner/${it.id}", 1, 1)) }, posters = { listOf(PictureAsk("poster/${it.item.id}", 1, 1)) },
        toDisk = { disk += it.url }, toMemory = { memory += it.url }, profile = { profile }, now = { clock },
    )

    @Before fun start() { movieSides.clear(); runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) } }
    @After fun stop() {
        runBlocking { prefs.clearSession() }
        scope.cancel(); prefsScope.cancel(); main.shutdown(); server.close(); movieSides.clear()
    }

    private fun film(id: String) = Item(id = id, type = "movie", title = "Film $id", images = mapOf("backdrop" to "/b"))
    private fun <T> onMain(what: suspend () -> T): T = runBlocking { withContext(scope.coroutineContext) { what() } }
    private fun asked(id: String) = server.seen.count { it.path == "/v1/items/$id/page" }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${server.seen.map { it.path }}"); Thread.sleep(5) }
    }
    private fun open(id: String): FilmPage? = onMain { pages.opening(film(id)); pages.read(id, first = true) }

    @Test fun theRemoteRestingOnAFilmReadsItsPageAndPictures() {
        onMain { pages.rest(film("m1")) }
        waitFor("the page is read") { asked("m1") == 1 }
        waitFor("its pictures come") { disk.toList() == listOf("banner/m1", "poster/m1") }
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals("it opens with what was read", 1, asked("m1"))
        assertEquals("and its pictures are made ready", listOf("banner/m1", "poster/m1"), memory.toList())
    }

    @Test fun aRemoteOnItsWayThroughARowReadsNothing() {
        for (i in 1..6) { onMain { pages.rest(film("m$i")) }; Thread.sleep(30) }
        onMain { pages.rest(Item(id = "s1", type = "series", title = "A show")) }
        Thread.sleep(FilmPages.REST_MS + 200)
        assertEquals("nothing is asked for", emptyList<String>(), server.seen.map { it.path })
    }

    @Test fun awayFromHomeOnlyTheWordsAreReadAhead() {
        // (An address no home has; nobody answers there, and the page's words are all that is asked for.)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val far = FilmPages(api, items, scope, pictures = { asked.incrementAndGet(); emptyList() })
        runBlocking { prefs.saveSession(Session(serverUrl = "http://roxy.example.com:1", token = "t", profileId = "p", serverId = "srv1")) }
        onMain { far.touch(film("m1")) }
        assertEquals(0, asked.get())
    }

    @Test fun thePressAndThePageAskOnce() {
        slow = 150
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals(1, asked("m1"))
        onMain { pages.read("m1", first = false) }
        assertEquals("a return from the player reads it again", 2, asked("m1"))
        onMain { pages.touch(film("m1")); pages.read("m1", first = false) }
        assertEquals("whatever was begun before it", 4, asked("m1"))
    }

    @Test fun whatIsNoLongerSoIsReadAgain() {
        fun touched(id: String) { onMain { pages.touch(film(id)) }; waitFor("read") { asked(id) == 1 && movieSides.get(id) != null } }
        touched("m1")
        clock += FilmPages.YOUNG_MS
        open("m1")
        assertEquals("old", 2, asked("m1"))
        touched("m2")
        items.userDataChanged()
        open("m2")
        assertEquals("something was marked watched", 2, asked("m2"))
        touched("m3")
        profile = "other"
        open("m3")
        assertEquals("another profile's", 2, asked("m3"))
    }

    @Test fun aMarkMadeWhileThePageWasOnItsWayIsNotTakenBack() {
        slow = 200
        onMain { pages.touch(film("m1")) }
        waitFor("under way") { asked("m1") == 1 }
        items.userDataChanged()
        items.put(film("m1").copy(title = "As marked"))
        waitFor("answered") { !server.answering }
        Thread.sleep(100)
        assertEquals("As marked", items["m1"]?.title)
    }

    @Test fun aServerWithoutItIsAskedOnce() {
        lacks = true
        assertNull(open("m1"))
        onMain { pages.lacking() }
        assertNull(onMain { pages.read("m2", first = true) })
        assertEquals(0, asked("m2"))
        clock += 2 * 60 * 60_000L
        lacks = false
        assertTrue("an updated server is found within hours", onMain { pages.read("m2", first = true) } != null)
    }

    @Test fun aServerWithoutItIsNotAskedAheadEither() {
        lacks = true
        open("m1")
        onMain { pages.lacking() }
        onMain { pages.touch(film("m2")); pages.opening(film("m3")); pages.rest(film("m4")) }
        Thread.sleep(FilmPages.REST_MS + 200)
        assertEquals(listOf("/v1/items/m1/page"), server.seen.map { it.path })
    }

    @Test fun onlySoManyAreKept() {
        for (i in 1..9) onMain { pages.touch(film("m$i")) }
        waitFor("all asked for") { server.seen.size == 9 }
        open("m9")
        assertEquals(1, asked("m9"))
        open("m1")
        assertEquals("the oldest went", 2, asked("m1"))
    }
}
