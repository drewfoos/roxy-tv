package tv.roxy.tv.ui.detail

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/** What is read beside a film: each part by itself, once a page, and again when it failed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MovieSidesTest {
    @Volatile private var similarFails = false
    @Volatile private var heldRelations = false
    private val gate = java.util.concurrent.Semaphore(0)
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/items/m1" -> 200 to """{"id":"m1","type":"movie","title":"The Film"}"""
            "/v1/items/m1/related" -> { if (heldRelations) gate.acquire(); 200 to """{"partOf":[{"id":"s1","type":"series","title":"The Show"}]}""" }
            "/v1/items/m1/similar" -> if (similarFails) 500 to "{}" else 200 to """{"items":[{"tmdbId":1,"type":"movie","title":"Other"}]}"""
            "/v1/items/m1/extras" -> 200 to """{"items":[{"id":"x1","type":"extra","title":"X"}]}"""
            "/v1/items/m1/details" -> 200 to """{"item":{"id":"m1","type":"movie","title":"The Film"},"directors":["A Director"]}"""
            else -> 404 to "{}"
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<android.app.Application>(), scope)
    private val api = RoxyApi(prefs)

    // One thread, as the app's main thread is: the answers come at the same moment, and each is
    // laid into what the last one left. On threads of their own (Unconfined) one of them was
    // lost in a third of the rounds, which is the test's doing and not the page's.
    private val main = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Before fun start() {
        Dispatchers.setMain(main.asCoroutineDispatcher())
        movieSides.clear()
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        gate.release(100)
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); main.shutdown(); server.close(); scope.cancel(); movieSides.clear()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${server.seen.map { it.path }}"); Thread.sleep(10) }
    }
    private fun asked(path: String) = server.seen.count { it.path == path }

    @Test fun whatIsLikeItWaitsForWhatItBelongsTo() {
        heldRelations = true
        val vm = MovieViewModel(api, "m1")
        vm.load()
        waitFor("what is like it is read") { vm.state.value.sides.similar != null && vm.state.value.sides.detailsKnown }
        assertNull("half a list is not shown", vm.state.value.sides.alike)
        gate.release()
        waitFor("the list") { vm.state.value.sides.alike != null }
        assertEquals(listOf("s1", "tmdb:movie:1"), vm.state.value.sides.alike!!.map { it.key })
        assertEquals("The Film", vm.state.value.movie?.title)
        waitFor("extras") { vm.state.value.sides.extras.isNotEmpty() }
        assertEquals(listOf("A Director"), vm.state.value.sides.details?.directors)
    }

    @Test fun theyAreReadOnceAPageAndTheNextPageOpensWithThem() {
        val vm = MovieViewModel(api, "m1")
        vm.load()
        waitFor("all of it") { vm.state.value.sides.let { it.alike != null && it.detailsKnown && it.extras.isNotEmpty() } }
        vm.load()
        waitFor("the film again") { asked("/v1/items/m1") == 2 && !vm.state.value.loading }
        Thread.sleep(150)
        for (p in listOf("related", "similar", "extras", "details")) assertEquals("$p at a return from the player", 1, asked("/v1/items/m1/$p"))
        val again = MovieViewModel(api, "m1").state.value
        assertEquals("the page opened again has them before it asks", 2, again.sides.alike?.size)
        assertTrue(again.sides.detailsKnown)
    }

    @Test fun aListThatCouldNotBeReadSaysSoAndIsAskedForAgain() {
        similarFails = true
        val vm = MovieViewModel(api, "m1")
        vm.load()
        waitFor("the failure") { vm.state.value.sides.similarFailed && vm.state.value.sides.alike != null }
        assertEquals("what it belongs to is there all the same", listOf("s1"), vm.state.value.sides.alike!!.map { it.key })
        similarFails = false
        vm.load()
        waitFor("the list") { vm.state.value.sides.alike?.size == 2 }
        assertFalse(vm.state.value.sides.similarFailed)
    }
}
