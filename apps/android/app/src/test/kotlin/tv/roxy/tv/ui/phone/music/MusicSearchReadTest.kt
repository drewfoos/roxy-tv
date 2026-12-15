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
 * What the music side's Search asks the server, and when: once the typing has rested, for
 * the words as they stand, and never showing an answer to words that have changed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicSearchReadTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var fails = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            r.path == "/v1/music/search" && fails -> 500 to """{"error":"Something went wrong.","ref":"abc"}"""
            r.path == "/v1/music/search" -> {
                // The answer to "slow" takes its time: longer than the one asked for after it.
                if (r.query == "q=slow") Thread.sleep(400)
                200 to """{"artists":[],"albums":[],"tracks":[{"id":"t-${r.query.removePrefix("q=")}","title":"A song"}]}"""
            }
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val vm by lazy { MusicSearchViewModel(RoxyApi(prefs).music, restMs = 80) }

    @Before fun start() {
        // The page's own clock: the rest after typing is real time here.
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        // Signed out again: the store a sign-in is kept in outlives this class (one per process).
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked() = server.seen.filter { it.path == "/v1/music/search" }.map { it.query }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the page has ${vm.found.value}; the server was asked ${asked()}")
            Thread.sleep(10)
        }
    }

    private fun results() = (vm.found.value as? Found.Results)?.found?.tracks?.map { it.id }

    @Test fun theServerIsAskedOnceTheTypingHasRested() {
        // Typed as a person types: a letter every 30 ms, less than the rest the search waits for.
        vm.type("m"); Thread.sleep(30); vm.type("ma"); Thread.sleep(30); vm.type("mar")
        assertEquals("placeholders meanwhile", Found.Searching, vm.found.value)
        waitFor("the words are searched for") { results() != null }
        assertEquals("once, for the words as they stood", listOf("q=mar"), asked())
        assertEquals(listOf("t-mar"), results())
    }

    @Test fun anAnswerToWordsThatChangedMeanwhileIsNotShown() {
        vm.type("slow")
        waitFor("the slow search is on its way") { asked() == listOf("q=slow") }
        vm.type("fast")
        waitFor("the second is answered") { results() == listOf("t-fast") }
        Thread.sleep(500) // the slow one's answer has come by now
        assertEquals("still the words in the field", listOf("t-fast"), results())
    }

    @Test fun wordsTakenAwayEmptyThePageAtOnceAndAskNothing() {
        vm.type("mar")
        waitFor("the words are searched for") { results() != null }
        vm.type("")
        assertEquals(Found.Nothing, vm.found.value)
        vm.type("   ")
        assertEquals("spaces are no words", Found.Nothing, vm.found.value)
        Thread.sleep(200)
        assertEquals(listOf("q=mar"), asked())
    }

    @Test fun theWordsGoToTheServerWithoutTheSpacesAroundThem() {
        vm.type("  mara voss ")
        waitFor("the words are searched for") { results() != null }
        assertEquals(listOf("q=mara+voss"), asked())
        assertEquals("mara voss", (vm.found.value as Found.Results).words)
    }

    @Test fun aSearchThatFailsSaysSoAndIsAskedAgainAtOnceWhenTold() {
        fails = true
        vm.type("mar")
        waitFor("it says so") { vm.found.value is Found.Failed }
        fails = false
        vm.again()
        waitFor("the words are searched for again") { results() == listOf("t-mar") }
        assertEquals(listOf("q=mar", "q=mar"), asked())
    }
}
