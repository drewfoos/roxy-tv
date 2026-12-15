package tv.roxy.tv.ui.nav

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.phone.playerTitle
import java.io.File

/**
 * "All Episodes" on the player's page was the Back button under another name: with the
 * player opened from Home (a Continue Watching card) it went to Home, not to the show.
 * It leads to the title's own page from wherever the player was opened: the player is a
 * layer over the app's pages, the link docks it, and the page in front under it is made
 * the title's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerLinksTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var nav: NavHostController

    private val show = Item(id = "show", type = "series", title = "Show")
    private val other = Item(id = "other", type = "series", title = "Other")
    private val film = Item(id = "film", type = "movie", title = "Film")

    @Before fun setUp() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Route.Home) {
                composable<Route.Home> { }
                composable<Route.Downloads> { }
                composable<Route.DownloadedTitle> { }
                composable<Route.Series> { }
                composable<Route.Movie> { }
            }
        }
        compose.waitForIdle()
    }

    /** The pages under the player, as they were when it was opened. */
    private fun go(vararg routes: Route) {
        compose.runOnUiThread { routes.forEach { nav.navigate(it) } }
        compose.waitForIdle()
    }

    private fun link(title: Item, online: Boolean = true, downloaded: Boolean = false) {
        compose.runOnUiThread { nav.openTitleUnderPlayer(title, online, downloaded) }
        compose.waitForIdle()
    }

    private fun name(e: NavBackStackEntry): String = when {
        e.destination.hasRoute<Route.Home>() -> "home"
        e.destination.hasRoute<Route.Downloads>() -> "downloads"
        e.destination.hasRoute<Route.DownloadedTitle>() -> "downloaded:" + e.toRoute<Route.DownloadedTitle>().id
        e.destination.hasRoute<Route.Series>() -> "series:" + e.toRoute<Route.Series>().id
        e.destination.hasRoute<Route.Movie>() -> "movie:" + e.toRoute<Route.Movie>().id
        else -> "?"
    }

    /** The pages from the one in front down to Home, read by going back through them. */
    private fun pages(): List<String> {
        val out = mutableListOf<String>()
        compose.runOnUiThread {
            while (true) {
                out += name(nav.currentBackStackEntry ?: break)
                if (nav.previousBackStackEntry == null) break
                nav.popBackStack()
            }
        }
        return out
    }

    @Test fun fromHomeItOpensTheShowAndBackFromThereIsHome() {
        // The player was opened from Home (a Continue Watching card): Home is in front under it.
        link(show)
        assertEquals(listOf("series:show", "home"), pages())
    }

    @Test fun openedFromTheShowsPageThatPageIsItAlready() {
        go(Route.Series("show", "Show"))
        link(show)
        assertEquals("not a second page of the same show on top of the first", listOf("series:show", "home"), pages())
    }

    @Test fun anotherShowsPageUnderThePlayerIsNotIt() {
        go(Route.Series("other", "Other")) // the episode is of "show": opened from a suggestion
        link(show)
        assertEquals(listOf("series:show", "series:other", "home"), pages())
    }

    @Test fun aFilmsLinkLeadsToTheFilmsPage() {
        link(film)
        assertEquals(listOf("movie:film", "home"), pages())
    }

    @Test fun aFilmOpenedFromItsPageStaysOnIt() {
        go(Route.Movie("film", "Film"))
        link(film)
        assertEquals(listOf("movie:film", "home"), pages())
    }

    /** A show and a film may share nothing but an id's text: the kind is part of "that very page". */
    @Test fun aSeriesPageIsNotAFilmsPage() {
        go(Route.Series("film", "A show whose id reads the same"))
        link(film)
        assertEquals(listOf("movie:film", "series:film", "home"), pages())
    }

    @Test fun fromTheDownloadedShowsPageItStaysOnThat() {
        go(Route.Downloads, Route.DownloadedTitle("show"))
        link(show, online = true, downloaded = true)
        assertEquals("the list the player was opened from", listOf("downloaded:show", "downloads", "home"), pages())
    }

    @Test fun withTheServerAwayItIsTheDownloadedShowsPage() {
        // From Home's offline shelf.
        link(show, online = false, downloaded = true)
        assertEquals(listOf("downloaded:show", "home"), pages())
    }

    @Test fun withTheServerAwayAndNothingDownloadedThePageInFrontStays() {
        go(Route.Downloads)
        link(show, online = false, downloaded = false)
        assertEquals("no page there to open", listOf("downloads", "home"), pages())
    }

    @Test fun theTitleOfAPlayerPage() {
        val episode = Item(id = "e1", type = "episode", title = "One", seriesId = "show", seriesTitle = "Show")
        assertEquals("the series as read", show.copy(overview = "Read."), playerTitle(episode, show.copy(overview = "Read.")))
        assertEquals("not yet read: what the episode says of it", Item(id = "show", type = "series", title = "Show"), playerTitle(episode, null))
        assertEquals("another show's page left in memory is not this one's", "show", playerTitle(episode, other)?.id)
        assertEquals("a film is its own title", film, playerTitle(film, null))
        assertEquals(null, playerTitle(Item(id = "x", type = "episode", title = "Loose file"), null))
    }

    /**
     * The player's own arrow goes BACK to the page it was opened from (the owner's word: an arrow that
     * left a small player over the episode list was weird); Back and a swipe down still dock it.
     */
    @Test fun thePlayersArrowGoesBackAndBackItselfDocks() {
        val src = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "src/main/kotlin/tv/roxy/tv/ui/phone") }.first { it.isDirectory }
        val page = File(src, "PhoneEpisode.kt").readText()
        assertTrue("the arrow closes the player", "host.back = { dock.close() }" in page)
        assertTrue("Back docks it", "BackHandler(enabled = !mini && !landscape) { leave() }" in page)
        assertTrue("fun leave() { if (session == null && error != null) dock.close() else dock.minimize() }" in page)
    }

    /** The page's link asks for the title's page; the phone's navigation answers with [openTitleUnderPlayer] and docks the player over it. */
    @Test fun theLinkIsWiredToIt() {
        val src = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "src/main/kotlin/tv/roxy/tv/ui/phone") }.first { it.isDirectory }
        val page = File(src, "PhoneEpisode.kt").readText()
        assertTrue("\"All Episodes\" opens the title", ".testTag(\"to-title\").clickable { if (title != null) onOpenTitle(title) else leave() }" in page)
        val root = File(src, "PhoneRoot.kt").readText()
        assertTrue("onOpenTitle = { t -> app.items.put(t); nav.openTitleUnderPlayer(t, online = app.server.online.value, downloaded = app.downloads.title(t.id) != null); dock.minimize() }" in root)
    }
}
