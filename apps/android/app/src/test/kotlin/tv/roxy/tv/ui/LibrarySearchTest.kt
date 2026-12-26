package tv.roxy.tv.ui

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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.FoundBy
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.SearchFound
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.LibrarySearch.Answer

/** What the library's search asks the server and when, and what its page shows before, with and without an answer. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LibrarySearchTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var status = 200
    private val server = RecordingServer { r ->
        when {
            r.path != "/v1/search" -> 200 to """{"product":"roxy","id":"srv1"}"""
            status != 200 -> status to """{"error":"no"}"""
            else -> {
                if (r.query == "q=slow") Thread.sleep(400)
                200 to """{"titles":[{"id":"s-${r.query.removePrefix("q=")}","type":"series","title":"A show"}],"episodes":[{"id":"e1","type":"episode"}],"why":{"x":{"by":"otherName","text":"Kusuriya"}},"corrected":"a word"}"""
            }
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private val vm by lazy { LibrarySearch(restMs = 80, waitMs = 1_500) { api.search(it) } }

    @Before fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked() = server.seen.filter { it.path == "/v1/search" }.map { it.query }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the answer is ${vm.answer.value}; asked ${asked()}")
            Thread.sleep(10)
        }
    }

    private fun titles() = vm.answer.value?.found?.titles?.map { it.id }

    @Test fun theServerIsAskedOnceTheTypingHasRestedAndItsWholeAnswerIsRead() {
        vm.look("f"); Thread.sleep(30); vm.look("fr"); Thread.sleep(30); vm.look("fri "); vm.look("fri")
        waitFor("it is answered") { vm.answer.value != null }
        assertEquals(listOf("q=fri"), asked())
        val found = vm.answer.value!!.found!!
        assertEquals(listOf("s-fri"), found.titles.map { it.id })
        assertEquals(listOf("e1"), found.episodes.map { it.id })
        assertEquals(mapOf("x" to FoundBy("otherName", "Kusuriya")), found.why)
        assertEquals("a word", found.corrected)
        vm.look("")
        assertNull("no words, no answer", vm.answer.value)
    }

    @Test fun anAnswerToWordsThatChangedMeanwhileIsNotShown() {
        vm.look("slow")
        waitFor("the slow one is on its way") { asked() == listOf("q=slow") }
        vm.look("fast")
        waitFor("the second is answered") { titles() == listOf("s-fast") }
        Thread.sleep(500)
        assertEquals("fast", vm.answer.value?.words)
    }

    @Test fun anOlderServerOrAFailureLeavesTheSearchToTheTitlesHere() {
        status = 404
        vm.look("fri")
        waitFor("it is known that there is no answer") { vm.answer.value == Answer("fri", null) }
        // To the app's own calls it is an answer ("this server has no such search"), not an error.
        runBlocking { assertEquals(null, api.search("fri")) }
        status = 500
        vm.look("frie")
        waitFor("and for a failure") { vm.answer.value == Answer("frie", null) }
        // The server is back: the same words are asked again, without another letter.
        status = 200
        vm.again()
        waitFor("the words are asked again") { titles() == listOf("s-frie") }
        // What was found for these words is not thrown away for a server that went.
        status = 500
        val before = asked().size
        vm.again()
        waitFor("asked once more") { asked().size > before }
        Thread.sleep(200)
        assertEquals(listOf("s-frie"), titles())
    }

    @Test fun aServerThatNeverAnswersIsWaitedForOnlySoLong() {
        val held = LibrarySearch(restMs = 10, waitMs = 150) { kotlinx.coroutines.delay(60_000); null }
        held.look("fri")
        val until = System.currentTimeMillis() + 3_000
        while (held.answer.value == null && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(Answer("fri", null), held.answer.value)
    }

    // ---- what the page shows ----

    private val frieren = Item("f", "series", "Frieren: Beyond Journey's End", genres = listOf("Fantasy"))
    private val vinland = Item("v", "series", "Vinland Saga", genres = listOf("Action"))
    private val diaries = Item("a", "series", "The Apothecary Diaries", genres = listOf("Drama"))
    private val all = listOf(frieren, vinland, diaries)

    @Test fun withNoWordsThereIsNothingToShow() {
        assertNull(searched("  ", all, null))
    }

    @Test fun beforeAnyAnswerTheTitlesThatHaveTheWordsAreShown() {
        assertEquals(Searched(listOf(vinland), over = false), searched("saga vinland", all, null))
        assertEquals("nothing yet, and it is not over", Searched(emptyList(), over = false), searched("apothacary", all, null))
        assertEquals("the library is not read yet", Searched(null, over = false), searched("saga", null, null))
    }

    @Test fun theServersAnswerTakesTheirPlaceAsItIsOrdered() {
        val found = SearchFound(listOf(diaries, vinland), why = mapOf("v" to FoundBy("person", "Somebody")), corrected = "apothecary")
        assertEquals(Searched(listOf(diaries, vinland), why = found.why, corrected = "apothecary", over = true), searched(" apothacary ", all, Answer("apothacary", found)))
        assertEquals("found by it before the library is read", listOf(diaries, vinland), searched("apothacary", null, Answer("apothacary", found))?.titles)
        assertEquals("nothing found is an answer", Searched(emptyList(), over = true), searched("zzz", all, Answer("zzz", SearchFound())))
    }

    /** A letter more or less: what is shown changes once, when the server has answered, and not to the titles here and back. */
    @Test fun whileTheNextLetterIsAskedAboutTheLastAnswerStands() {
        val last = Answer("apothacar", SearchFound(listOf(diaries), corrected = "apothecar"))
        assertEquals(listOf(diaries), searched("apothacary", all, last)?.titles)
        assertEquals("a letter taken away", listOf(diaries), searched("apothaca", all, last)?.titles)
        assertEquals("not over: the page does not say nothing was found", false, searched("apothacary", all, last)?.over)
        assertEquals("other words have nothing to do with it", listOf(vinland), searched("vinland", all, last)?.titles)
        assertEquals("nor does an answer that found nothing", listOf(frieren), searched("frieren", all, Answer("fri", SearchFound()))?.titles)
    }

    @Test fun withNobodyToAskTheTitlesHereAreTheAnswer() {
        assertEquals(Searched(listOf(frieren), over = true), searched("fantasy", all, Answer("fantasy", null)))
    }

    @Test fun whyATitleWasFoundIsSaidInWords() {
        assertEquals("Also called Kusuriya no Hitorigoto", whyLine(FoundBy("otherName", "Kusuriya no Hitorigoto")))
        assertEquals("With Maomao", whyLine(FoundBy("character", "Maomao")))
        assertEquals("With Aoi Yuki", whyLine(FoundBy("person", "Aoi Yuki")))
        assertNull(whyLine(FoundBy("something newer", "x")))
        assertNull(whyLine(null))
    }
}
