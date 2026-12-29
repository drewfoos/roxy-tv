package tv.roxy.tv.ui.phone.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * How the music side's Home is read: the server's home answer is the page, and the rows
 * asked for beside it (playlists, albums to explore, top artists) may each fail alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicHomeReadTest {

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var homeAnswer = 200 to """{"counts":{"tracks":5,"albums":2,"artists":3},"scanning":false,"recentlyPlayed":[{"id":"t1","title":"One"}]}"""
    @Volatile private var playlistsAnswer = 200 to """{"playlists":[{"id":"p1","name":"Late drives","trackCount":2,"art":[]}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            "/v1/music" -> homeAnswer
            "/v1/music/playlists" -> playlistsAnswer
            "/v1/music/albums" -> 200 to """{"total":1,"albums":[{"id":"al1","title":"Tidelands"}],"seed":77}"""
            "/v1/music/artists" -> 200 to """{"total":1,"artists":[{"id":"ar1","name":"Kite","trackCount":4}]}"""
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val vm by lazy { MusicHomeViewModel(RoxyApi(prefs).music, seed = 4242) }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        // Signed out again: the store a sign-in is kept in outlives this class (one per process).
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked(path: String) = server.seen.filter { it.path == path }.map { it.query }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the page is ${vm.state.value}; the server saw ${server.seen.map { it.path }}")
            Thread.sleep(10)
        }
    }

    private fun ready() = vm.state.value as? MusicHomeState.Ready

    @Test fun thePageIsTheServersHomeAndThreeRowsBesideIt() {
        assertEquals("placeholders until it is read", MusicHomeState.Loading, vm.state.value)
        vm.load()
        waitFor("the page is read") { ready() != null }
        val d = ready()!!.data
        assertEquals(5, d.home.counts.tracks)
        assertEquals(listOf("Late drives"), d.playlists.map { it.name })
        assertEquals(listOf("Tidelands"), d.explore.map { it.title })
        assertEquals(listOf("Kite"), d.topArtists.map { it.name })
        assertEquals("some albums in no order, drawn by this Home's own number", listOf("sort=random&seed=4242&limit=12"), asked("/v1/music/albums"))
        assertEquals("the artists with the most songs", listOf("sort=tracks&limit=12"), asked("/v1/music/artists"))
    }

    /** Read before (its page was open earlier, or the hat's list was): it is there when the page opens, and read again behind that. */
    @Test fun homeOpensWithWhatWasReadOfItLast() {
        vm.load()
        waitFor("the page is read") { ready() != null }
        val was = ready()!!.data
        var kept: MusicHomeData? = null
        val next = MusicHomeViewModel(RoxyApi(prefs).music, seed = 4242, last = was, keep = { kept = it })
        assertEquals("at once", MusicHomeState.Ready(was), next.state.value)
        next.load()
        waitFor("read again") { kept != null }
        assertEquals("with nothing on the page meanwhile but what was there", MusicHomeState.Ready(was), next.state.value)
    }

    @Test fun comingBackShowsTheSameAlbumsToExplore() {
        vm.load()
        waitFor("the page is read") { ready() != null }
        vm.load()
        waitFor("it is read again") { asked("/v1/music/albums").size == 2 }
        assertEquals("the same number both times", listOf("sort=random&seed=4242&limit=12", "sort=random&seed=4242&limit=12"), asked("/v1/music/albums"))
    }

    @Test fun aRowThatCannotBeReadIsLeftOutAndThePageStillComes() {
        playlistsAnswer = 500 to """{"error":"Something went wrong.","ref":"abc"}"""
        vm.load()
        waitFor("the page is read") { ready() != null }
        assertEquals(emptyList<String>(), ready()!!.data.playlists.map { it.name })
        assertEquals("the rest is there", listOf("Tidelands"), ready()!!.data.explore.map { it.title })
    }

    @Test fun withoutTheServersHomeThereIsNoPage() {
        homeAnswer = 500 to """{"error":"Something went wrong.","ref":"abc"}"""
        vm.load()
        waitFor("the page says it could not be read") { vm.state.value is MusicHomeState.Failed }
        assertTrue((vm.state.value as MusicHomeState.Failed).message.isNotBlank())
    }

    @Test fun aPageAlreadyShownStaysWhenReadingItAgainFails() {
        vm.load()
        waitFor("the page is read") { ready() != null }
        homeAnswer = 500 to """{"error":"Something went wrong.","ref":"abc"}"""
        vm.load(pulled = true)
        waitFor("the second read is over") { asked("/v1/music").size == 2 && ready()?.refreshing == false }
        assertEquals("an old page is better than none", 5, ready()!!.data.home.counts.tracks)
    }
}
