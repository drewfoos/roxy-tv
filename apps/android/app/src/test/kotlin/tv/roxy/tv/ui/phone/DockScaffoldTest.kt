package tv.roxy.tv.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The player as a layer over the app ([DockScaffold]): where its parts are open, docked
 * and as the whole window, what a finger does to it, and that the app under a docked
 * player is touched as if the player were not there.
 *
 * The screen here is 400 by 800 with a pixel to the dp and no bars: the open picture is
 * the top 400 x 225, the docked one 192 x 108 with 8 around it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class DockScaffoldTest {
    @get:Rule val compose = createComposeRule()

    private var mini by mutableStateOf(false)
    private var full by mutableStateOf(false)
    private var canDock by mutableStateOf(true)
    private var foot by mutableIntStateOf(0)
    private var rail by mutableIntStateOf(0)
    private val settled = mutableListOf<Boolean>()
    private var underTaps = 0
    private var pageTaps = 0
    private var plays = 0
    private var closes = 0
    private var closing by mutableStateOf(false)
    private var leftScreen = false
    private lateinit var motion: DockMotion

    private val openBox = Rect(0f, 0f, 400f, 225f)
    private fun corner(left: Boolean, top: Boolean, foot: Float = 0f): Rect {
        val x = if (left) 8f else 200f
        val y = if (top) 8f else 800f - foot - 8f - 108f
        return Rect(x, y, x + 192f, y + 108f)
    }

    private fun show(startMini: Boolean = false, rising: Boolean = false, idle: Boolean = true) {
        mini = startMini
        compose.setContent {
            motion = remember { DockMotion(mini = startMini, rising = rising) }
            // The card's close button: off the screen first, then closed (the page does the closing).
            androidx.compose.runtime.LaunchedEffect(closing) { if (closing) { motion.leave(); leftScreen = true } }
            Box(Modifier.fillMaxSize()) {
                // The app's page under the player.
                Box(Modifier.fillMaxSize().testTag("under").clickable { underTaps++ })
                DockScaffold(
                    motion = motion, mini = mini, full = full, aspect = 16f / 9f, ground = Color.Black,
                    bottomInset = { foot }, startInset = { rail }, canDock = canDock,
                    onMini = { settled += it; mini = it },
                    page = { Box(Modifier.fillMaxSize().testTag("page").clickable { pageTaps++ }) },
                    video = { Box(Modifier.fillMaxSize().testTag("video")) },
                    card = { DockCardParts(paused = false, fraction = 0.25f, onPlayPause = { plays++ }, onClose = { closes++ }) },
                )
            }
        }
        if (idle) compose.waitForIdle()
    }

    private fun video(): Rect { compose.waitForIdle(); return compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot }
    private fun assertAt(expected: Rect, why: String = "") {
        val at = video()
        for ((want, got) in listOf(expected.left to at.left, expected.top to at.top, expected.right to at.right, expected.bottom to at.bottom)) {
            assertEquals("$why: the video is at $at, not $expected", want, got, 1f)
        }
    }

    /** A slow drag (no fling in it) of the node [tag] by ([dx], [dy]) from its middle. */
    private fun drag(tag: String, dx: Float, dy: Float, ms: Long = 2_000) {
        compose.onNodeWithTag(tag).performTouchInput { swipe(center, center + Offset(dx, dy), durationMillis = ms) }
        compose.waitForIdle()
    }

    private fun tapScreen(x: Float, y: Float) {
        compose.onRoot().performTouchInput { click(Offset(x, y)) }
        compose.waitForIdle()
    }

    @Test fun openItCoversTheAppWithTheVideoOnTopAndItsPageUnderIt() {
        show()
        assertAt(openBox)
        compose.onNodeWithTag("dock-ground").assertIsDisplayed()
        val page = compose.onNodeWithTag("dock-page").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("the page starts where the video ends", 225f, page.top, 1f)
        assertEquals("and has the rest of the screen", 800f, page.bottom, 1f)
        assertEquals("no card over an open player", 0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag("dock-card")).fetchSemanticsNodes().size)
        // Nothing of the app under it is touched: not through the page, not through the video.
        tapScreen(200f, 500f)
        tapScreen(200f, 100f)
        assertEquals(0, underTaps)
        assertEquals("the page has its own touches", 1, pageTaps)
    }

    @Test fun dockedItIsASmallPictureInTheLowerCornerAndTheAppIsTouchedAsUsual() {
        show(startMini = true)
        assertAt(corner(left = false, top = false))
        compose.onNodeWithTag("dock-ground").assertIsNotDisplayed()
        compose.onNodeWithTag("dock-page").assertIsNotDisplayed()
        compose.onNodeWithTag("dock-card").assertIsDisplayed()
        tapScreen(100f, 300f)
        tapScreen(100f, 780f) // beside the card, at the foot of the screen
        tapScreen(300f, 797f) // in the margin under the card
        assertEquals("the app has every touch that is not on the card", 3, underTaps)
        assertTrue("and none of them opened the player", settled.isEmpty())
        // The player's page is not lying unseen under the card, taking touches meant for the app:
        // not below a card at the foot of the screen, and not below one in an upper corner,
        // where it would cover most of the screen.
        assertEquals(0, pageTaps)
        drag("dock-card", 0f, -500f)
        assertAt(corner(left = false, top = true))
        tapScreen(300f, 300f)
        tapScreen(300f, 700f)
        assertEquals(5, underTaps)
        assertEquals("nor after the card was moved up", 0, pageTaps)
    }

    @Test fun whatStandsAtTheBottomLiftsTheDockedPicture() {
        show(startMini = true)
        foot = 120 // the app's bottom bar
        assertAt(corner(left = false, top = false, foot = 120f))
        foot = 0 // a page without it
        assertAt(corner(left = false, top = false))
    }

    /** The app's tabs along the left (a tablet's rail): docked at that side, the picture rests beside them; open, it covers them. */
    @Test fun itRestsBesideARailOfTabs() {
        rail = 80
        show()
        assertAt(openBox, "open")
        drag("dock-video", -60f, 420f)
        drag("dock-card", -250f, 0f)
        assertAt(Rect(88f, 684f, 280f, 792f), "docked at the left")
        rail = 0 // a page pushed over the tabs
        assertAt(corner(left = true, top = false), "over a page without them")
    }

    @Test fun aDragDownPastHalfWayDocksIt() {
        show()
        drag("dock-video", 0f, 420f) // of the 684 between the two places
        assertEquals(listOf(true), settled)
        assertAt(corner(left = false, top = false))
        compose.onNodeWithTag("dock-ground").assertIsNotDisplayed()
    }

    @Test fun aShortDragGoesBack() {
        show()
        drag("dock-video", 0f, 150f)
        assertEquals("let go near the top: it is open still", listOf(false), settled)
        assertAt(openBox)
        compose.onNodeWithTag("dock-page").assertIsDisplayed()
    }

    @Test fun aFlingDownDocksItFromNearTheTop() {
        show()
        drag("dock-video", 0f, 150f, ms = 60)
        assertEquals(listOf(true), settled)
        assertAt(corner(left = false, top = false))
    }

    /** Half way down: half way in size, the page gone already, the ground still there (the app under it is not yet to be touched). */
    @Test fun onTheWayThePictureFollowsTheFinger() {
        show()
        compose.onNodeWithTag("dock-video").performTouchInput { down(center); moveBy(Offset(0f, 60f)); moveBy(Offset(0f, 342f - 60f + viewConfiguration.touchSlop)) }
        val at = video()
        assertEquals("half way between 400 and 192 wide: $at", 296f, at.width, 6f)
        assertEquals("its shape kept", 16f / 9f, at.width / at.height, 0.02f)
        compose.onNodeWithTag("dock-page").assertIsNotDisplayed()
        compose.onNodeWithTag("dock-ground").assertIsDisplayed()
        compose.onNodeWithTag("dock-video").performTouchInput { up() }
    }

    /** Until it is docked the ground is there, thin as it may be: a tap beside the picture on its way is not the app's. */
    @Test fun onTheWayTheAppUnderItIsNotYetTouched() {
        compose.mainClock.autoAdvance = false
        show(idle = false)
        compose.mainClock.advanceTimeByFrame()
        mini = true // Back: it goes to the dock by itself
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() // (the clock is the test's: the change has to be announced)
        compose.mainClock.advanceTimeBy(120)
        val at = compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot
        assertTrue("on its way: $at", at.width < 400f && at.width > 192f)
        compose.onRoot().performTouchInput { click(Offset(20f, 780f)) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, underTaps)
        compose.mainClock.advanceTimeBy(3_000)
        compose.onRoot().performTouchInput { click(Offset(20f, 780f)) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("docked, it is", 1, underTaps)
    }

    @Test fun withNothingToDockTheVideoDoesNotFollowAFinger() {
        canDock = false
        show()
        drag("dock-video", 0f, 420f)
        assertTrue(settled.isEmpty())
        assertAt(openBox)
    }

    @Test fun aTapOnTheCardOpensIt() {
        show(startMini = true)
        compose.onNodeWithTag("dock-card").performTouchInput { click(Offset(width / 2f, height * 0.7f)) }
        compose.waitForIdle()
        assertEquals(listOf(false), settled)
        assertAt(openBox)
        assertEquals(0, plays + closes)
    }

    @Test fun theCardsButtonsAreNotATapOnTheCard() {
        show(startMini = true)
        compose.onNodeWithTag("dock-play").performClick()
        compose.onNodeWithTag("dock-close").performClick()
        compose.waitForIdle()
        assertEquals(1, plays)
        assertEquals(1, closes)
        assertTrue("neither opened the player", settled.isEmpty())
        // Pause at the upper left, close at the upper right, each sign's middle 24 in from the card's edges.
        val card = corner(left = false, top = false)
        val play = compose.onNodeWithTag("dock-play").fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithTag("dock-close").fetchSemanticsNode().boundsInRoot
        assertEquals(Offset(card.left + 24f, card.top + 24f), play.center)
        assertEquals(Offset(card.right - 24f, card.top + 24f), close.center)
    }

    @Test fun theLineAlongTheCardsFootSaysHowFarTheVideoIs() {
        show(startMini = true)
        val line = compose.onNodeWithTag("dock-progress").fetchSemanticsNode().boundsInRoot
        val card = corner(left = false, top = false)
        assertEquals("a quarter of the card's width", 48f, line.width, 1f)
        assertEquals(card.left, line.left, 1f)
        assertEquals(card.bottom, line.bottom, 1f)
    }

    @Test fun draggedTheCardRestsInTheCornerItWasTakenTo() {
        show(startMini = true)
        drag("dock-card", -150f, 0f)
        assertAt(corner(left = true, top = false), "taken left")
        drag("dock-card", 0f, -500f)
        assertAt(corner(left = true, top = true), "then up")
        drag("dock-card", 150f, 0f)
        assertAt(corner(left = false, top = true), "then right")
        drag("dock-card", 0f, 500f)
        assertAt(corner(left = false, top = false), "and down again")
        assertTrue("moving it never opened it", settled.isEmpty())
        assertEquals(0, underTaps)
    }

    @Test fun pulledDownOrBarelyMovedTheCardComesBack() {
        show(startMini = true)
        drag("dock-card", 0f, 90f) // most of its own height below the screen's foot
        assertAt(corner(left = false, top = false), "pulled down")
        drag("dock-card", -40f, -30f)
        assertAt(corner(left = false, top = false), "barely moved")
        assertTrue(settled.isEmpty())
    }

    @Test fun aFlickSendsTheCardAcrossTheScreen() {
        show(startMini = true)
        drag("dock-card", -60f, 0f, ms = 40)
        assertAt(corner(left = true, top = false))
    }

    @Test fun whileItIsDraggedTheCardIsUnderTheFinger() {
        show(startMini = true)
        compose.onNodeWithTag("dock-card").performTouchInput { down(center); moveBy(Offset(-30f, 0f)); moveBy(Offset(-70f, -40f)) }
        val at = video()
        val rest = corner(left = false, top = false)
        // (The first few pixels are the finger's slop: the card is behind it by no more than that.)
        assertEquals("$at", rest.left - 100f, at.left, 20f)
        assertEquals("$at", rest.top - 40f, at.top, 20f)
        compose.onNodeWithTag("dock-card").performTouchInput { up() }
    }

    /** As YouTube's does: taken to another corner, opened and docked again, it is in the lower corner. */
    @Test fun backOpenTheNextDockingStartsFromTheLowerCorner() {
        show(startMini = true)
        drag("dock-card", -150f, -500f)
        assertAt(corner(left = true, top = true))
        mini = false
        assertAt(openBox)
        mini = true
        assertAt(corner(left = false, top = false))
    }

    @Test fun asTheWholeWindowItIsNothingButTheVideo() {
        show()
        full = true // fullscreen, or the picture-in-picture window
        assertAt(Rect(0f, 0f, 400f, 800f))
        compose.onNodeWithTag("dock-page").assertIsNotDisplayed()
        compose.onNodeWithTag("dock-ground").assertIsDisplayed()
        // The same from the dock: the small window is the picture, not a card in a corner of it.
        full = false; mini = true
        assertAt(corner(left = false, top = false))
        full = true
        assertAt(Rect(0f, 0f, 400f, 800f))
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag("dock-card")).fetchSemanticsNodes().size)
        tapScreen(200f, 600f)
        assertEquals("and the app is under all of it", 0, underTaps)
        full = false
        assertAt(corner(left = false, top = false), "out of the small window it is docked as it was")
    }

    @Test fun openedOverPagesInUseItComesUpFromBelow() {
        compose.mainClock.autoAdvance = false
        show(rising = true, idle = false)
        compose.mainClock.advanceTimeByFrame()
        val first = compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot
        assertTrue("it starts below the screen: $first", first.top > 600f)
        compose.mainClock.advanceTimeBy(150)
        val mid = compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot
        assertTrue("on its way up: $mid", mid.top > 0f && mid.top < first.top)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(0f, compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun aPlayerThatTakesAnOpenOnesPlaceIsSimplyThere() {
        compose.mainClock.autoAdvance = false
        show(rising = false, idle = false)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0f, compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun aClosedCardLeavesTheScreenFirst() {
        show(startMini = true)
        closing = true
        compose.waitForIdle()
        assertTrue("its way out was run to the end", leftScreen)
        val at = compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot
        assertTrue("it is below the screen's foot: $at", at.top >= 799f)
    }

    /** From an upper corner the way out is up. */
    @Test fun fromAnUpperCornerItLeavesUpwards() {
        show(startMini = true)
        drag("dock-card", 0f, -500f)
        closing = true
        compose.waitForIdle()
        val at = compose.onNodeWithTag("video").fetchSemanticsNode().boundsInRoot
        assertTrue("it is above the screen's top: $at", at.bottom <= 1f)
    }

    // The phone turned (or the app left for the small window) with the finger still on the
    // way down: the video is the whole window then, and what the finger did is over.
    @Test fun aDragThatTheTurningPhoneBreaksOffLeavesThePlayerOpen() {
        show()
        compose.onNodeWithTag("dock-video").performTouchInput { down(center); repeat(10) { moveBy(Offset(0f, 25f), delayMillis = 30) } }
        compose.runOnIdle { assertTrue("on its way: ${motion.progress.value}", motion.progress.value in 0.1f..0.6f) }
        full = true
        compose.waitForIdle()
        compose.onNodeWithTag("dock-video").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals("nothing of the way is left: the controls are kept off while there is", 0f, motion.progress.value)
        full = false
        assertAt(openBox, "upright again")
        assertTrue("and it was not docked", !mini)
    }
}
