package tv.roxy.tv.ui.phone

import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session

/**
 * The phone app as it is put together ([PhoneRoot]) on a tablet: its tabs at the side and no
 * bar at the foot, a tab's page beside them, a page opened from it over them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class TabletShellTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val film = """{"id":"m1","type":"movie","title":"Film One","year":2021,"overview":"What it is about.","dateCreated":"2026-12-01T00:00:00Z","images":{"backdrop":"/b?v=1","hero":"/h?v=1"}}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/home" -> 200 to """{"rows":[{"key":"recentMovies","title":"","items":[$film]},{"key":"movies","title":"Movies","items":[$film]}]}"""
            "/v1/items/m1/page" -> 200 to """{"item":$film,"partOf":[],"extras":[],"similar":[],"details":{"item":$film,"directors":["A Director"]}}"""
            "/v1/music" -> 200 to """{"counts":{"tracks":3,"albums":1,"artists":1}}"""
            "/v1/music/artists" -> 200 to """{"artists":[{"id":"ar1","name":"Kite Band","trackCount":3}]}"""
            "/v1/music/artists/ar1" -> 200 to """{"artist":{"id":"ar1","name":"Kite Band","trackCount":3}}"""
            else -> 200 to "{}"
        }
    }

    @After fun stop() {
        server.close()
        // As found: the store is one per process, and other classes read it.
        runBlocking { app.prefs.setSide("video"); app.prefs.setHasMusic(false); app.prefs.clearSession() }
        tv.roxy.tv.ui.detail.movieSides.clear()
    }

    private fun all(which: SemanticsMatcher) = compose.onAllNodes(which, useUnmergedTree = true)
    private fun count(which: SemanticsMatcher) = all(which).fetchSemanticsNodes().size
    private fun at(which: SemanticsMatcher): DpRect = all(which)[0].getUnclippedBoundsInRoot()
    private val rail = hasTestTag("tab-rail")
    private fun tab(tab: Tab) = hasText(tab.label) and hasAnyAncestor(rail)

    /** What a screen reader finds on the rail. (The merged tree is what it is given; the other still has what is taken out of it.) */
    private fun readOut(on: SemanticsMatcher) = compose.onAllNodes(hasAnyAncestor(on)).fetchSemanticsNodes().size

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            // The clock is the test's (the app's pages have animations that never end).
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
            if (runCatching(condition).getOrDefault(false)) return
            if (System.currentTimeMillis() > end) fail("waited in vain for: $what; on the screen: " + all(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes().mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString() }.take(40))
            Thread.sleep(5)
        }
    }

    private fun start(side: String) {
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1"))
            app.prefs.setHasMusic(true)
            app.prefs.setSide(side)
        }
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneRoot(onUnauthorized = {}) }
    }

    @Test fun theTabsAreAtTheSideAndATitleOpensOverThem() {
        start("video")
        until("Home's slide") { count(hasTestTag("home-hero")) == 1 && count(hasText("Film One")) > 0 }
        assertEquals("a rail down the left", DpRect(0.dp, 0.dp, 80.dp, 800.dp), at(rail))
        Side.Video.tabs.forEach { assertEquals("${it.label} once, and on the rail", listOf(1, 1), listOf(count(hasText(it.label)), count(tab(it)))) }
        assertEquals("one hat", 1, count(hasTestTag("side-hat")))
        val slide = at(hasTestTag("home-hero"))
        assertEquals("Home begins where the rail ends", 80.dp to 1280.dp, slide.left to slide.right)
        // The slide is the title's own page in small: the picture at the right, an ordinary Play at the left.
        assertEquals(1280.dp, at(hasTestTag("title-banner")).right)
        val play = at(hasText("Start watching"))
        assertTrue("Play on the slide: $play in $slide", play.left < 300.dp && play.bottom < slide.bottom)

        // A title lies over the rail, the whole screen wide.
        all(hasTestTag("home-hero") or hasText("Film One"))[1].performClick()
        until("the film's page") { count(hasText("Director: A Director")) > 0 && at(hasTestTag("title-wide")).width == 1280.dp }
        compose.mainClock.advanceTimeBy(600)
        assertEquals("the tabs under it are not there to press or to read out", 0, readOut(rail))

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        until("Home again, its tab marked") { count(hasTestTag("home-hero")) == 1 && readOut(rail) > 0 }

        compose.mainClock.advanceTimeBy(600) // the page that goes is over the rail until it is gone
        // Another tab, pressed on the rail.
        all(tab(Tab.Account))[0].performClick()
        until("the account's page") { count(hasText("Sign out", substring = true)) > 0 || count(hasText("Downloads")) > 0 }
        assertTrue("the rail is still there", readOut(rail) > 0)
    }

    private fun marked() = Side.Music.tabs.filter { t -> all(hasTestTag("music-tab-" + t.name)).fetchSemanticsNodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true } }

    @Test fun theMusicsPagesKeepTheRailBesideThem() {
        start("music")
        until("the music's Home") { marked() == listOf(Tab.MusicHome) && count(hasTestTag("music-home")) == 1 }
        assertEquals(80.dp, at(hasTestTag("music-home")).left)
        assertTrue("its tabs are on the rail", Side.Music.tabs.all { at(hasTestTag("music-tab-" + it.name)).right <= 80.dp })
        all(hasTestTag("music-tab-" + Tab.MusicPlaylists.name))[0].performClick()
        until("the playlists") { marked() == listOf(Tab.MusicPlaylists) && count(hasText("Liked songs")) > 0 }
        all(hasText("Liked songs"))[0].performClick()
        until("the liked songs") { count(hasTestTag("music-liked")) == 1 }
        compose.mainClock.advanceTimeBy(600)
        assertEquals("the page is beside the rail", 80.dp to 1280.dp, at(hasTestTag("music-liked")).let { it.left to it.right })
        assertEquals("and the tab it came from is marked", listOf(Tab.MusicPlaylists), marked())
    }

    @Test @Config(qualifiers = "w384dp-h832dp-port-mdpi") fun aPhoneHasItsBarAtTheFoot() {
        start("video")
        until("Home's slide") { count(hasText("Start watching")) > 0 }
        assertEquals("no rail", 0, count(rail))
        val tabs = Side.Video.tabs.map { at(hasText(it.label)) }
        assertTrue("beside each other: $tabs", tabs.zipWithNext().all { (a, b) -> a.right <= b.left })
        assertTrue("at the foot: ${tabs[0]}", tabs.all { it.top > 760.dp })
        assertEquals("Home is the screen's width", 384.dp, at(hasTestTag("home-hero")).width)
        assertEquals("with a phone's slide", 0, count(hasTestTag("title-wide")))
        assertEquals("and the hat in its head", 1, count(hasTestTag("side-hat")))
    }
}
