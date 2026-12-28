package tv.roxy.tv.ui.tv

import android.os.Looper
import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.CastMember
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.UserData
import tv.roxy.tv.ui.detail.MovieSides
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A film's page on the TV: one page with its buttons and rows, no tabs, and the remote's
 * way through it (from Play down the rows and back, whatever is read late).
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class TvFilmTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun film(at: Long = 0) = Item(
        id = "m1", type = "movie", title = "The Film", year = 2016, runtimeMs = 130 * 60_000L, overview = "What it is about.", genres = listOf("Drama"),
        userData = UserData(positionMs = at),
    )
    private val show = Item(id = "s1", type = "series", title = "The Show")
    private val others = (1..9).map { DiscoverItem(tmdbId = it, type = "movie", title = "Other $it", libraryItemId = if (it == 1) "m9" else null) }
    private val extra = Item(id = "x1", type = "extra", title = "How it was made", extraType = "behindthescenes")
    private val whole = MovieSides(partOf = listOf(show), similar = others, extras = listOf(extra), details = ItemDetails(item = film(), directors = listOf("A Director"), cast = listOf(CastMember(name = "An Actor"))), detailsKnown = true)

    private var movie by mutableStateOf(film())
    private var sides by mutableStateOf(whole)
    private var there by mutableStateOf(true)
    /** Something ahead of the page the remote could go to, as the rail is in the app. */
    private var rail = false
    /** In the app's own frame round every page ([TvShell]). */
    private var shell = false
    private val done = mutableListOf<String>()
    private var left = 0

    @After fun stop() { FocusMemory.muteUntil = 0L }

    private fun page() {
        compose.activity.onBackPressedDispatcher.addCallback(compose.activity, object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { left++ } })
        compose.setContent {
            RoxyTheme {
                if (rail) Box(Modifier.size(1.dp).focusable())
                // (As the navigation keeps a page that another one covers.)
                val holder = rememberSaveableStateHolder()
                val around: @androidx.compose.runtime.Composable (@androidx.compose.runtime.Composable () -> Unit) -> Unit =
                    if (shell) { page -> TvShell(current = null, onSelect = {}, onSwitchProfile = {}) { page() } } else { page -> page() }
                if (there) holder.SaveableStateProvider("film") { around {
                    TvFilmPage(
                        movie, app.api, sides,
                        onPlay = { done += "play" }, onStartOver = { done += "restart" }, onWatchlist = { done += "watchlist" }, onMenu = { done += "more" },
                        onOpen = { done += "open:" + (it.item?.title ?: it.found?.title) }, onHold = { done += "hold:" + it.title }, onPlayExtra = { done += "extra:" + it.id },
                    )
                } }
            }
        }
        settle()
    }

    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle() }
    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; settle() } }
    /** Through the activity, as the remote's comes: what the page leaves alone is the system's Back. */
    private fun back() {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) compose.runOnUiThread { compose.activity.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)) }
        settle()
    }
    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun words(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::words)
    private fun on(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull()?.let { words(it).firstOrNull() ?: "?" } ?: "nothing"

    @Test fun oneFilmIsOnePageAndNotAListOfOne() {
        page()
        assertEquals("the remote begins on Play", "Play", on())
        assertTrue("2016, its length, who made it", has("2016") && has("2h 10m") && has("Starring: An Actor") && has("Director: A Director"))
        assertFalse("no tabs", has("Details") || compose.onAllNodes(hasText("Movie")).fetchSemanticsNodes().isNotEmpty())
        assertEquals("the film's name (it has no logo) is there once, not again on a row of its own", 1, compose.onAllNodes(hasText("The Film"), useUnmergedTree = true).fetchSemanticsNodes().size)
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf("play"), done)
    }

    @Test fun aFilmBegunGoesOnOrStartsOver() {
        movie = film(at = 67 * 60_000L)
        page()
        assertEquals("Resume", on())
        assertTrue(has("1h 3m left"))
        press(listOf(Key.DirectionRight))
        assertEquals("Start over", on())
        press(listOf(Key.DirectionCenter, Key.DirectionRight, Key.DirectionCenter, Key.DirectionRight, Key.DirectionCenter))
        assertEquals(listOf("restart", "watchlist", "more"), done)
    }

    @Test fun startOverGoingAwayLeavesTheRemoteOnPlay() {
        movie = film(at = 67 * 60_000L)
        rail = true
        page()
        press(listOf(Key.DirectionRight))
        assertEquals("Start over", on())
        movie = film() // (watched to its end)
        settle()
        assertEquals("Play", on())
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf("play"), done)
    }

    @Test fun downAndUpGoThroughTheRowsAndComeBackToTheirCards() {
        page()
        press(listOf(Key.DirectionDown))
        assertEquals("what it belongs to is first", "The Show", on())
        press(listOf(Key.DirectionRight, Key.DirectionRight))
        assertEquals("Other 2", on())
        press(listOf(Key.DirectionDown))
        assertEquals("How it was made", on())
        assertTrue(has("Behind the scenes"))
        press(listOf(Key.DirectionDown))
        assertEquals("About The Film", on())
        press(listOf(Key.DirectionDown))
        assertEquals("nothing below: the remote stays", "About The Film", on())
        press(listOf(Key.DirectionUp, Key.DirectionUp))
        assertEquals("the card it was on", "Other 2", on())
        press(listOf(Key.DirectionCenter, Key.DirectionUp))
        assertEquals("Play", on())
        assertEquals(listOf("open:Other 2"), done)
        // Also with the row's first card still on the screen beside it.
        press(listOf(Key.DirectionDown, Key.DirectionLeft))
        assertEquals("Other 1", on())
        press(listOf(Key.DirectionDown, Key.DirectionUp))
        assertEquals("Other 1", on())
    }

    @Test fun backGoesUpToTheButtonsBeforeItLeaves() {
        page()
        press(listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown))
        assertEquals("About The Film", on())
        back()
        assertEquals("Play", on())
        assertEquals("the page is still there", 0, left)
        back()
        assertEquals(1, left)
    }

    @Test fun whatIsReadLateHoldsItsPlaceAndIsPassedOver() {
        sides = MovieSides()
        page()
        assertTrue("the credits' and the row's places are held", compose.onAllNodes(hasTestTag("film-credits-pending")).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodes(hasTestTag("film-row-pending")).fetchSemanticsNodes().isNotEmpty())
        val play = top("Play")
        press(listOf(Key.DirectionDown))
        assertEquals("past the row that has nothing yet", "About The Film", on())
        press(listOf(Key.DirectionUp))
        assertEquals("Play", on())
        // Half of the row's answer is not shown: the other half would push its cards along.
        sides = MovieSides(similar = others)
        settle()
        assertFalse(has("Other 1"))
        sides = whole
        settle()
        assertEquals("the remote stays where it was", "Play", on())
        assertEquals("and the button did not move", play, top("Play"), 0.5f)
        press(listOf(Key.DirectionDown))
        assertEquals("The Show", on())
    }

    @Test fun aFilmWithNothingLikeItHasNoEmptyRow() {
        sides = MovieSides(partOf = emptyList(), similar = emptyList(), detailsKnown = true)
        page()
        assertFalse(has("More like this") || has("Extras"))
        press(listOf(Key.DirectionDown))
        assertEquals("About The Film", on())
    }

    @Test fun comingBackFromATitleLandsOnItsCard() {
        page()
        press(listOf(Key.DirectionDown, Key.DirectionRight, Key.DirectionRight, Key.DirectionRight, Key.DirectionCenter))
        assertEquals("Other 3", on())
        there = false
        settle()
        there = true
        settle()
        assertEquals("Other 3", on())
        press(listOf(Key.DirectionUp))
        assertEquals("Play", on())
    }

    private fun top(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first().positionInRoot.y

    /** The first Back only took the highlight off the button, and it took a second to leave. */
    @Test fun oneBackLeavesThePageInTheAppsOwnFrame() {
        shell = true
        page()
        assertEquals("Play", on())
        back()
        assertEquals("the page is left at the first Back", 1, left)
    }
}
