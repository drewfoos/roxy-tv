package tv.roxy.tv.ui.phone

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.nav.Route

/**
 * Each side of the app has pages of its own (Sides.kt). A side's Home is its first page,
 * so Back there leaves the app whichever side the app opened on; a side that is left keeps
 * its pages, and nothing done on another side reaches them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SidePagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navs: Map<Side, NavHostController>
    private var side by mutableStateOf(Side.Video)

    /** The app's pages as the shell makes them: the same pages for every side, each side starting on its Home. */
    private fun app(start: Side = Side.Video) {
        side = start
        compose.setContent {
            navs = rememberSideNavs()
            SidePages(side, navs) { shown, pagesOf ->
                NavHost(pagesOf, startDestination = shown.home.route) {
                    composable<Route.Home> {
                        // Something the page remembers of itself, as a list remembers how far it was scrolled.
                        var taps by rememberSaveable { mutableIntStateOf(0) }
                        Text("home tapped $taps", modifier = Modifier.clickable { taps++ }.testTag("home-taps"))
                    }
                    composable<Route.Browse> { Text("browse page") }
                    composable<Route.Account> { Text("account page") }
                    composable<Route.MusicHome> { Text("music page") }
                    composable<Route.Series> { Text("a show's page") }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun nav() = navs.getValue(side)

    private fun go(block: NavHostController.() -> Unit) {
        compose.runOnUiThread { nav().block() }
        compose.waitForIdle()
    }

    private fun open(tab: Tab) = go { openTab(tab, side) }

    private fun switchTo(to: Side) {
        compose.runOnUiThread { side = to }
        compose.waitForIdle()
    }

    private fun name(e: NavBackStackEntry?): String = when {
        e == null -> "(nothing)"
        e.destination.hasRoute<Route.Home>() -> "home"
        e.destination.hasRoute<Route.Browse>() -> "browse"
        e.destination.hasRoute<Route.Account>() -> "account"
        e.destination.hasRoute<Route.MusicHome>() -> "music"
        e.destination.hasRoute<Route.Series>() -> "series"
        else -> "?"
    }

    private fun front(of: Side = side) = name(navs.getValue(of).currentBackStackEntry)

    /** What is under the page in front; "(nothing)" = it is the side's first page. */
    private fun under(of: Side = side) = name(navs.getValue(of).previousBackStackEntry)

    /** The Back button. False = nothing of the app took it: the system does, and the app is left. */
    private fun back(): Boolean {
        var taken = false
        compose.runOnUiThread {
            val presses = compose.activity.onBackPressedDispatcher
            taken = presses.hasEnabledCallbacks()
            if (taken) presses.onBackPressed()
        }
        compose.waitForIdle()
        return taken
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test fun aSidesHomeStaysUnderItsOtherTabs() {
        app()
        open(Tab.Browse)
        assertEquals("browse over home", "browse" to "home", front() to under())
        open(Tab.Account)
        assertEquals("the tabs do not pile up", "account" to "home", front() to under())
        open(Tab.Browse)
        assertEquals("browse" to "home", front() to under())
        assertTrue("Back on a tab is the app's", back())
        assertEquals("and comes to Home", "home" to "(nothing)", front() to under())
        assertFalse("Back on Home leaves the app", back())
    }

    @Test fun theOtherSideStartsOnItsOwnHomeWithNothingUnderIt() {
        app()
        open(Tab.Browse)
        switchTo(Side.Music)
        assertEquals("music" to "(nothing)", front() to under())
        assertEquals("its page is the one on screen", 1 to 0, shown("music page") to shown("browse page"))
    }

    @Test fun backOnTheOtherSidesHomeLeavesTheAppWhateverTheSideLeftHasOpen() {
        app()
        open(Tab.Browse)
        go { navigate(Route.Series("s1", "A show")) }
        switchTo(Side.Music)
        assertFalse("nothing of the app takes Back: not the music's Home, and not the shows' pages, which are not on screen", back())
        assertEquals("the shows' pages are as they were left", "series" to "browse", front(Side.Video) to under(Side.Video))
    }

    @Test fun aSideComesBackAsItWasLeft() {
        app()
        open(Tab.Browse)
        go { navigate(Route.Series("s1", "A show")) }
        switchTo(Side.Music)
        open(Tab.Account)
        assertEquals("Account on the music side lies over the music's Home", "account" to "music", front() to under())
        switchTo(Side.Video)
        assertEquals("the show's page, over Browse", "series" to "browse", front() to under())
        assertEquals(1, shown("a show's page"))
        assertTrue(back())
        assertEquals("browse" to "home", front() to under())
        switchTo(Side.Music)
        assertEquals("and the music where it was", "account" to "music", front() to under())
        assertTrue(back())
        assertEquals("music" to "(nothing)", front() to under())
    }

    @Test fun whatAPageRemembersOfItselfIsKeptWhileAnotherSideIsShown() {
        app()
        compose.onNodeWithTag("home-taps").performClick()
        compose.onNodeWithTag("home-taps").performClick()
        compose.onAllNodes(hasText("home tapped 2")).assertCountEquals(1)
        switchTo(Side.Music)
        compose.onAllNodes(hasText("home tapped 2")).assertCountEquals(0)
        switchTo(Side.Video)
        compose.onAllNodes(hasText("home tapped 2")).assertCountEquals(1)
    }

    @Test fun anAppThatOpensOnMusicHasMusicAsItsFirstPage() {
        app(start = Side.Music)
        assertEquals("music" to "(nothing)", front() to under())
        assertFalse("Back leaves the app", back())
        switchTo(Side.Video)
        assertEquals("the shows start on their Home", "home" to "(nothing)", front() to under())
        assertFalse(back())
    }

    // Every page is on both sides (Account leads to the server's settings, a docked video to
    // its title's page): one opened on the music side lies over the music's pages.
    @Test fun aPageOfTheShowsOpenedOnTheMusicSideLiesOverTheMusicsPages() {
        app()
        switchTo(Side.Music)
        go { navigate(Route.Series("s1", "A show")) }
        assertEquals("series" to "music", front() to under())
        assertTrue(back())
        assertEquals("music" to "(nothing)", front() to under())
        assertEquals("the shows' own pages were not touched", "home" to "(nothing)", front(Side.Video) to under(Side.Video))
    }
}
