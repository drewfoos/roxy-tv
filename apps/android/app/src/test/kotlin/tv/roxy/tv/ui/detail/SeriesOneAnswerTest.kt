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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.Pages

/**
 * A series' page in one answer: the seasons and how many episodes each has, the season it
 * opens on with its episodes, what Play plays, and what its other tabs say. Another season is
 * asked for alone, and the page read again brings the season that is on the screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SeriesOneAnswerTest {
    @Volatile private var old = false
    @Volatile private var title = "The Show"
    private fun episode(season: Int, n: Int) = """{"id":"s$season-e$n","type":"episode","title":"S$season E$n","parentId":"s$season","seasonAired":$season,"indexAired":$n}"""
    private fun season(n: Int) = """{"id":"s$n","type":"season","title":"Season $n","indexAired":$n}"""
    private fun page(shown: Int) = """{"item":{"id":"show","type":"series","title":"$title"},"seasons":[${season(1)},${season(2)}],
        "sections":[{"kind":"season","seasonId":"s1","title":"Season 1"},{"kind":"season","seasonId":"s2","title":"Season 2"}],
        "counts":{"s1":2,"s2":1},"next":${episode(2, 1)},
        "episodes":{"parent":"s$shown","recursive":false,"items":[${if (shown == 2) episode(2, 1) else episode(1, 1) + "," + episode(1, 2)}],"total":${if (shown == 2) 1 else 2}},
        "related":[],"partOf":[],"extras":[{"id":"x1","type":"extra","title":"X"}],"similar":[{"tmdbId":1,"type":"tv","title":"Other"}],
        "details":{"item":{"id":"show","type":"series","title":"$title"},"directors":["A Director"]},"discover":{"tmdbId":9,"type":"tv","seasonCount":3}}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/items/show/page" -> if (old) 404 to "{}" else 200 to page(if ("episodes=s1" in r.query) 1 else 2)
            "/v1/items/show" -> 200 to """{"id":"show","type":"series","title":"$title"}"""
            "/v1/items" -> 200 to when {
                "type=season" in r.query -> """{"items":[${season(1)},${season(2)}],"total":2}"""
                "parent=s1" in r.query -> """{"items":[${episode(1, 1)},${episode(1, 2)}],"total":2}"""
                else -> """{"items":[${episode(2, 1)}],"total":1}"""
            }
            "/v1/items/show/next" -> 200 to """{"item":${episode(2, 1)}}"""
            else -> 404 to "{}"
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<android.app.Application>(), scope)
    private val api = RoxyApi(prefs)
    // One thread, as the app's main thread is.
    private val main = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val pages by lazy { Pages(api, ItemCache(), CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher()), profile = { "p" }) }
    private fun page() = SeriesViewModel(api, "show", profile = "p", pages = pages)

    @Before fun start() {
        Dispatchers.setMain(main.asCoroutineDispatcher())
        seriesPages.clear()
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }
    @After fun stop() {
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); main.shutdown(); server.close(); scope.cancel(); seriesPages.clear()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${asked()}"); Thread.sleep(10) }
    }
    private fun asked() = server.seen.map { it.path + if (it.query.isEmpty()) "" else "?" + it.query }
    private fun SeriesViewModel.read(what: String): SeriesUiState {
        load()
        waitFor(what) { state.value.let { !it.loading && !it.episodesLoading && it.upNextKnown && it.episodes.isNotEmpty() } }
        Thread.sleep(150)
        return state.value
    }

    @Test fun allOfItComesInOneAnswer() {
        val s = page().read("the page")
        assertEquals("one request", listOf("/v1/items/show/page"), server.seen.map { it.path })
        assertEquals("it opens on the season of what is next", listOf("s2-e1"), s.episodes.map { it.id })
        assertEquals(1, s.selectedSeason)
        assertEquals("s2-e1", s.upNext?.id)
        assertEquals(mapOf("s1" to 2, "s2" to 1), s.seasonCounts)
        assertEquals(listOf("x1"), s.extras.map { it.id })
        assertEquals(listOf("Other"), s.similar?.map { it.title })
        assertEquals(listOf("A Director"), s.details?.directors)
        assertEquals(3, s.discover?.seasonCount)
        assertEquals("More details opens with what came along", listOf("A Director"), pages.rememberedDetails("show", null)?.directors)
    }

    @Test fun anotherSeasonIsAskedForAloneAndStaysWhenThePageIsReadAgain() {
        val vm = page()
        vm.read("the page")
        vm.selectSeason(0)
        waitFor("its episodes") { vm.state.value.episodes.size == 2 }
        assertEquals("the season alone", 1, server.seen.count { it.path == "/v1/items" })
        title = "The Show, renamed"
        val s = vm.read("the page again")
        assertEquals("The Show, renamed", s.series?.title)
        assertTrue("with the season on the screen: ${asked().last()}", "episodes=s1" in asked().last())
        assertEquals(listOf("s1-e1", "s1-e2"), s.episodes.map { it.id })
        assertEquals("and nothing beside it", 1, server.seen.count { it.path == "/v1/items" })
    }

    @Test fun anOlderServerIsAskedForThePartsAndNotForThePageOfEverySeries() {
        old = true
        val vm = page()
        val s = vm.read("the page, in its parts")
        assertEquals(listOf("s2-e1"), s.episodes.map { it.id })
        assertTrue("each season's count is asked for where it is shown", s.seasonCounts.isEmpty())
        assertNull(s.similar)
        vm.read("again")
        assertEquals("the page is not asked for a second time", 1, server.seen.count { it.path == "/v1/items/show/page" })
    }
}
