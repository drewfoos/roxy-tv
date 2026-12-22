package tv.roxy.tv.ui.home

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Link
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.homeIsAway

/**
 * Home on a plane (Drew 2026-12-22): "even if I refreshed the page it didnt see it", "going
 * from music to series it tries to load it every time so I have to wait for the circle every
 * time". The page went back to its circle at each return, and a refresh nobody answered left
 * the rows as they were without a word.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class HomeAwayTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { seen ->
        when (seen.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            "/v1/home" -> 200 to """{"rows":[{"key":"recentEpisodes","title":"New Episodes","items":[{"id":"m1","type":"movie","title":"A film"}]}]}"""
            else -> 404 to "{}"
        }
    }
    private val prefs = Prefs(context, scope)
    @Volatile private var away = false
    private val api = RoxyApi(prefs).also { it.awayGate = { away } }
    private val vm = HomeViewModel(api, minRefreshMs = 0, away = { away })
    private val seen = java.util.Collections.synchronizedList(ArrayList<HomeUiState>())

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
        var steady = 0
        while (steady < 8) { Thread.sleep(10); steady = if (prefs.session.value.isLoggedIn) steady + 1 else 0 }
        scope.launch { vm.state.collect { seen.add(it) } }
        seen.clear()
    }
    @After fun stop() { Dispatchers.resetMain(); server.close(); scope.cancel() }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("$what: ${vm.state.value}"); Thread.sleep(10) }
    }
    private val offline get() = (vm.state.value as? HomeUiState.Error)?.offline == true

    @Test fun openedAwayItIsTheOfflinePageAtOnce() {
        away = true
        vm.load()
        assertTrue("before anything was asked: ${vm.state.value}", offline)
        Thread.sleep(300)
        assertTrue(offline)
        assertTrue("and never the circle: $seen", seen.none { it is HomeUiState.Loading })
    }

    @Test fun comingBackToItAwayNeverShowsTheCircle() {
        away = true
        vm.load(); waitFor("away") { offline }
        seen.clear()
        repeat(3) { vm.load(); Thread.sleep(100) } // from the music's side, as each return does
        assertTrue("the page stayed as it was: $seen", offline && seen.none { it is HomeUiState.Loading })
    }

    // The server is there again, but the app does not know it yet: the page stays until the rows are in.
    @Test fun theRowsTakeItsPlaceWithoutACircleBetween() {
        away = true
        vm.load(); waitFor("away") { offline }
        seen.clear()
        away = false
        vm.load()
        waitFor("the rows") { vm.state.value is HomeUiState.Ready }
        assertTrue("$seen", seen.none { it is HomeUiState.Loading })
    }

    @Test fun aRefreshNobodyAnsweredIsSaidAndKeepsTheRows() {
        vm.load(); waitFor("the rows") { vm.state.value is HomeUiState.Ready }
        assertFalse(vm.unanswered.value)
        away = true
        vm.refresh()
        waitFor("said") { vm.unanswered.value }
        waitFor("the circle goes") { !vm.refreshing.value }
        assertTrue("the rows are still in hand", vm.state.value is HomeUiState.Ready)
        away = false
        vm.load(silent = true)
        waitFor("answered again") { !vm.unanswered.value }
    }

    @Test fun aSilentReloadThatFailsIsNotARefreshSomebodyAskedFor() {
        vm.load(); waitFor("the rows") { vm.state.value is HomeUiState.Ready }
        away = true
        vm.load(silent = true)
        Thread.sleep(300)
        assertFalse(vm.unanswered.value)
        assertTrue(vm.state.value is HomeUiState.Ready)
    }

    // ---- what the page shows

    private val rows = HomeUiState.Ready(null, emptyList())
    private val none = HomeUiState.Error("Server unreachable", offline = true)
    private fun shown(link: Link, state: HomeUiState, unanswered: Boolean = false, longAway: Boolean = false) = homeIsAway(link, state, unanswered, longAway)

    @Test fun withNoNetworkHomeIsWhatIsOnThePhoneWhateverItHasRead() {
        for (link in listOf(Link.Airplane, Link.NoNetwork, Link.NoInternet)) for (s in listOf(rows, none, HomeUiState.Loading)) assertTrue("$link $s", shown(link, s))
    }

    @Test fun aServerThatOnlyRestartsDoesNotTakeTheRowsAway() {
        assertFalse(shown(Link.ServerAway, rows))
        assertTrue("a refresh found it gone", shown(Link.ServerAway, rows, unanswered = true))
        assertTrue("gone for a while", shown(Link.ServerAway, rows, longAway = true))
        assertTrue("nothing to show in its place", shown(Link.ServerAway, HomeUiState.Loading))
    }

    @Test fun onlineItIsTheRowsTheCircleOrTheError() {
        assertFalse(shown(Link.Online, rows, unanswered = true, longAway = true))
        assertFalse(shown(Link.Online, HomeUiState.Loading))
        assertFalse(shown(Link.Online, HomeUiState.Error("no", offline = false)))
        assertTrue("just back: the page stays until the rows are in", shown(Link.Online, none))
    }

    @Test fun aSessionThatHasEndedIsSaidEvenAway() {
        assertEquals(false, shown(Link.ServerAway, HomeUiState.Error("no", unauthorized = true, offline = false)))
    }
}
