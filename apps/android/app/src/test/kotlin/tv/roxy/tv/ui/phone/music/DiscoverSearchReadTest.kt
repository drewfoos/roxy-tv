package tv.roxy.tv.ui.phone.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import tv.roxy.tv.api.DiscoverFound
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * When the music's Search asks the music source for what the library lacks (the web's
 * rule, pages/MusicDiscover.tsx `NotInLibrary`): once the words have stood, not at every
 * letter; not for a letter alone; and a source that fails shows nothing, while the
 * library's own results stand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DiscoverSearchReadTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var fails = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            r.path == "/v1/music/search" -> 200 to """{"artists":[],"albums":[],"tracks":[{"id":"t-${r.query.removePrefix("q=")}","title":"A song"}]}"""
            r.path == "/v1/music/discover/search" && fails -> 502 to """{"error":"The music source did not answer. Try again in a moment.","code":"source_away"}"""
            r.path == "/v1/music/discover/search" -> {
                // The answer to "slow" takes its time: longer than the one asked for after it.
                if (r.query == "q=slow") Thread.sleep(500)
                200 to """{"songs":[{"kind":"song","ref":"s-${r.query.removePrefix("q=")}","key":"k","title":"Far away"}],"albums":[],"artists":[]}"""
            }
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val api by lazy { RoxyApi(prefs) }

    /** The page's model on a server with a music source: the library after 40 ms of rest, the source after [rest]. */
    private fun model(rest: Long = 400) = MusicSearchViewModel(api.music, restMs = 40, beyond = { w -> api.music.discoverSearch(w) }, beyondRestMs = rest)

    @Before fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked(path: String = "/v1/music/discover/search") = server.seen.filter { it.path == path }.map { it.query }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the source was asked ${asked()}, the library ${asked("/v1/music/search")}")
            Thread.sleep(10)
        }
    }

    private fun found(vm: MusicSearchViewModel) = (vm.more.value as? Beyond.Results)?.found?.songs?.map { it.ref }

    @Test fun theSourceIsAskedOnceTheWordsHaveStoodNotAtEveryLetter() {
        val vm = model()
        // Typed slowly enough for the library to be searched at every letter; the source waits for the words to stand.
        for (words in listOf("ki", "kit", "kite")) { vm.type(words); Thread.sleep(60) }
        assertEquals("meanwhile the page knows the source is to be asked", Beyond.Asking("kite"), vm.more.value)
        assertTrue("the library was searched as the words were typed: ${asked("/v1/music/search")}", asked("/v1/music/search").size >= 2)
        assertEquals("the source not yet", emptyList<String>(), asked())
        waitFor("the source is asked") { found(vm) != null }
        assertEquals("once, for the words as they stood", listOf("q=kite"), asked())
        assertEquals(listOf("s-kite"), found(vm))
        assertEquals("kite", (vm.more.value as Beyond.Results).words)
    }

    @Test fun aLetterAloneIsNotAskedAboutAndWordsTakenAwayAskNothing() {
        val vm = model(rest = 60)
        vm.type("k")
        assertEquals(Beyond.Nothing, vm.more.value)
        Thread.sleep(300)
        assertEquals("a letter is no words yet", emptyList<String>(), asked())
        vm.type("kite")
        vm.type("")
        assertEquals(Beyond.Nothing, vm.more.value)
        Thread.sleep(300)
        assertEquals(emptyList<String>(), asked())
        assertEquals(2, tv.roxy.tv.music.BEYOND_LEAST)
        assertEquals(600L, tv.roxy.tv.music.BEYOND_WAIT_MS)
    }

    @Test fun aSourceThatFailsShowsNothingAndTheLibrarysResultsStand() {
        fails = true
        val vm = model(rest = 60)
        vm.type("kite")
        waitFor("the source has been asked") { vm.more.value is Beyond.Results }
        assertEquals("nothing beyond the library, and no failure said", Beyond.Results("kite", DiscoverFound()), vm.more.value)
        waitFor("the library's own results are there") { vm.found.value is Found.Results }
        assertEquals(listOf("t-kite"), (vm.found.value as Found.Results).found.tracks.map { it.id })
    }

    @Test fun anAnswerToWordsThatChangedMeanwhileIsNotShown() {
        val vm = model(rest = 40)
        vm.type("slow")
        waitFor("the slow asking is on its way") { asked() == listOf("q=slow") }
        vm.type("fast")
        waitFor("the second is answered") { found(vm) == listOf("s-fast") }
        Thread.sleep(600) // the slow one's answer has come by now
        assertEquals("still the words in the field", listOf("s-fast"), found(vm))
    }

    @Test fun theSearchKeyAsksTheSourceAtOnce() {
        val vm = model(rest = 60_000)
        vm.type("kite")
        vm.again()
        waitFor("the source is asked without the wait") { found(vm) == listOf("s-kite") }
    }

    @Test fun onAServerWithNoMusicSourceNothingIsAskedBeyondTheLibrary() {
        val vm = MusicSearchViewModel(api.music, restMs = 40)
        vm.type("kite")
        waitFor("the library is searched") { vm.found.value is Found.Results }
        Thread.sleep(200)
        assertEquals(Beyond.Nothing, vm.more.value)
        assertEquals(emptyList<String>(), asked())
    }
}
