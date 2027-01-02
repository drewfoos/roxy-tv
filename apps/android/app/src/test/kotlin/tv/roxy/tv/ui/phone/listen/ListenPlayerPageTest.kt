package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ListenChapter
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.MIN
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.listen.book
import tv.roxy.tv.listen.episode
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetLayer

/** The open player of podcasts and books, and its bar: what each press does, and what a finger on the line does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xhdpi")
class ListenPlayerPageTest {
    @get:Rule val compose = createComposeRule()
    private var now by mutableStateOf(ListenNow(item = episode("e1"), playing = true))
    private var at = 20 * MIN
    private val did = ArrayList<String>()
    private var closed = 0
    private val sheet = SheetHost()
    private val hands = ListenHands(
        play = { id, ms -> did += "play $id $ms" }, pause = { did += "pause" }, toggle = { did += "toggle" }, seek = { did += "seek ${it / 1000}"; at = it }, skip = { did += "skip ${it / 1000}" }, chapter = { did += "chapter $it" },
        position = { at }, length = { 60 * MIN }, setSpeed = { did += "speed $it"; now = now.copy(speed = it) }, makeUsual = { did += "usual" }, skipSilence = { did += "silence $it" },
        sleepIn = { did += "sleep $it" }, setSleep = { did += "sleep $it" }, sleepLeft = { 90_000 }, openShow = { did += "show $it" }, openItem = { did += "item $it" }, openLine = { did += "line" },
    )

    private fun open() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalListen provides hands, LocalListenNow provides now, LocalSheet provides sheet) {
                    Box(Modifier.fillMaxSize()) { ListenPlayerPage(now, 1f, false, onClose = { closed++ }); SheetLayer(sheet) }
                }
            }
        }
        pass(600)
    }
    private fun pass(ms: Long) { compose.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun reads(words: String) = compose.onAllNodesWithText(words, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(tag: String) { compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick); pass(500) }
    private fun entry(words: String) { compose.onNodeWithText(words).performClick(); pass(500) }
    private fun text(tag: String, words: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assertTextEquals(words)

    @Test fun itSaysWhereItIsAndWhatIsLeftAtTheSpeedItIsHeardAt() {
        open()
        text("listen-player-at", "20:00"); text("listen-player-left", "-40:00"); text("listen-player-chapter", "The middle")
        now = now.copy(speed = 2f); pass(300)
        text("listen-player-left", "-20:00")
        assertTrue("its button says it", reads("2×"))
    }

    @Test fun everyButtonDoesItsOwn() {
        open()
        press("listen-back"); press("listen-on"); press("listen-chapter-before"); press("listen-chapter-after"); press("listen-player-show"); press("listen-player-title"); press("listen-line")
        assertEquals(listOf("skip -10", "skip 30", "chapter -1", "chapter 1", "show s1", "item e1", "line"), did)
    }

    @Test fun aDragAlongTheLineShowsTheFingersPlaceAndGoesThereWhenItLifts() {
        open()
        val line = compose.onNodeWithTag("listen-seek")
        line.performTouchInput { down(Offset(width / 3f, height / 2f)) }; pass(50)
        for (x in listOf(0.4f, 0.45f, 0.5f)) { line.performTouchInput { moveTo(Offset(width * x, height / 2f)) }; pass(50) }
        text("listen-player-at", "30:00"); assertEquals("nothing moves under a finger that is still there", emptyList<String>(), did)
        line.performTouchInput { up() }; pass(100)
        assertEquals(listOf("seek 1800"), did)
    }

    @Test fun aPressOnTheLineGoesThere() {
        open(); compose.onNodeWithTag("listen-seek").performTouchInput { down(Offset(width / 2f, height / 2f)); up() }; pass(600)
        assertEquals(listOf("seek 1800"), did)
    }

    // The owner's rule for the films' line (2027-01-01): a finger on it never puts the player away.
    @Test fun aFingerOnTheLineThatSlipsDownLeavesThePlayerWhereItIs() {
        open()
        compose.onNodeWithTag("listen-seek").performTouchInput { down(Offset(width / 3f, height / 2f)) }; pass(50)
        for (i in 1..12) { compose.onNodeWithTag("listen-seek").performTouchInput { moveTo(Offset(width / 3f + i * 15, height / 2f + maxOf(0, i - 4) * 60f)) }; pass(30) }
        assertEquals("under the finger", 0f, compose.onNodeWithTag("listen-player").getUnclippedBoundsInRoot().top.value, 1f)
        compose.onNodeWithTag("listen-seek").performTouchInput { up() }; pass(600)
        assertEquals("it went where it was slid to", 1, did.size); assertEquals(0, closed); assertEquals(0f, compose.onNodeWithTag("listen-player").getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test fun aPullDownAnywhereElsePutsItAwayAndAShortOneDoesNot() {
        open()
        fun pull(by: Float) = compose.onNodeWithTag("listen-player").performTouchInput { down(Offset(width / 2f, height * 0.2f)); for (i in 1..10) moveTo(Offset(width / 2f, height * 0.2f + by * i / 10)); up() }
        pull(60f); pass(600); assertEquals(0, closed)
        pull(900f); pass(600); assertEquals(1, closed)
    }

    @Test fun aChapterIsGoneToFromTheirList() {
        open(); press("listen-player-chapter"); assertTrue(has("listen-chapters-page"))
        press("listen-chapter-2"); assertEquals(listOf("play e1 ${40 * MIN}"), did)
        press("listen-chapters-close"); assertFalse(has("listen-chapters-page")); assertEquals("the player stays", 0, closed)
    }

    @Test fun oneWithoutChaptersOffersNone() {
        now = ListenNow(item = episode("e1", chapters = listOf(ListenChapter(0, "All of it"))), playing = true); open()
        assertFalse(has("listen-chapters")); assertFalse(has("listen-chapter-before"))
    }

    @Test fun whatWentWrongIsSaidInAPlaceThatWasKeptForIt() {
        open(); val before = compose.onNodeWithTag("listen-seek").getUnclippedBoundsInRoot().top
        now = now.copy(playing = false, error = "Your server didn't answer. Your place is kept."); pass(300)
        text("listen-player-note", "Your server didn't answer. Your place is kept."); assertEquals("and nothing moves", before, compose.onNodeWithTag("listen-seek").getUnclippedBoundsInRoot().top)
        now = now.copy(playing = true, error = null, held = true); pass(300); assertTrue(reads("Held back by another sound"))
    }

    @Test fun theSpeedIsChangedInStepsWithItsSheetStillOpen() {
        open(); press("listen-speed")
        press("listen-faster"); press("listen-speed-1.5"); text("listen-speed-now", "1.5×")
        assertTrue("for what", reads("For The Show"))
        entry("Leave out silences"); assertTrue("it says so at once", reads("On")); entry("Make it my usual speed")
        assertEquals(listOf("speed 1.05", "speed 1.5", "silence true", "usual"), did)
    }

    @Test fun theTimerStopsAfterAWhileOrAtAnEnd() {
        open(); press("listen-sleep"); assertFalse("nothing to turn off", reads("Turn the timer off"))
        entry("30 minutes"); press("listen-sleep"); entry("The end of this chapter")
        now = now.copy(sleep = Sleep.At(0)); pass(300); assertTrue("what it has left is on its button", reads("1:31") || reads("1:30"))
        press("listen-sleep"); entry("Turn the timer off")
        assertEquals(listOf("sleep 30", "sleep Chapter", "sleep null"), did)
        now = ListenNow(item = book(), playing = true); pass(300); press("listen-sleep"); assertTrue(reads("The end of the book"))
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi") fun everyButtonIsOnASmallScreenToo() { allOfItIsSeen() }
    @Test @Config(qualifiers = "w832dp-h384dp-land-xhdpi") fun andOnAPhoneLyingOnItsSide() { allOfItIsSeen() }
    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun andWithLargeText() { org.robolectric.RuntimeEnvironment.setFontScale(1.5f); allOfItIsSeen() }

    private fun allOfItIsSeen() {
        now = now.copy(item = episode("e1").copy(title = "A name so long that it takes two whole lines of the page it stands on and more")); open()
        val page = compose.onNodeWithTag("listen-player").getUnclippedBoundsInRoot()
        for (t in listOf("listen-player-title", "listen-player-chapter", "listen-seek", "listen-back", "listen-on", "listen-speed", "listen-sleep", "listen-chapters", "listen-line")) {
            val b = compose.onNodeWithTag(t).getUnclippedBoundsInRoot()
            assertTrue("$t is on the page: $b of $page", b.left >= page.left && b.right <= page.right && b.top >= page.top && b.bottom <= page.bottom)
        }
        assertTrue("the last row under the big buttons", compose.onNodeWithTag("listen-speed").getUnclippedBoundsInRoot().top >= compose.onNodeWithTag("listen-back").getUnclippedBoundsInRoot().bottom)
    }

    // ---- its bar

    private fun bar() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalListen provides hands, LocalListenNow provides now) { ListenBar(now, Color.Black, onDismiss = { closed++ }, onOpen = { did += "open" }) } } }
        pass(300)
    }

    @Test fun theBarOpensPlaysAndGoesOnByItself() {
        bar(); assertTrue("the chapter it is in, and whose it is", reads("The middle · The Show"))
        press("listen-bar-open"); press("listen-bar-back"); press("listen-bar-on"); assertEquals(listOf("open", "skip -10", "skip 30"), did)
        at = 45 * MIN; pass(1100); assertTrue(reads("The end · The Show"))
        now = now.copy(error = "It isn't there any more."); pass(300); text("listen-bar-error", "It isn't there any more.")
    }

    @Test fun aSwipeToASidePutsTheBarAwayAndAShortOneDoesNot() {
        bar()
        fun swipe(by: Float) { compose.onNodeWithTag("listen-bar").performTouchInput { down(Offset(width / 2f, height / 2f)); for (i in 1..10) moveTo(Offset(width / 2f + by * i / 10, height / 2f)); up() }; pass(600) }
        swipe(50f); assertEquals(0, closed); swipe(-420f); assertEquals(1, closed)
    }

    @Test fun theBarIsTheOneOfWhatSoundedLast() {
        val open = ListenNow(item = episode("e1")); val none = ListenNow()
        assertTrue(listenBarShown(open, musicActive = true, last = "listen", videoOpen = false)); assertFalse(listenBarShown(open, musicActive = true, last = "music", videoOpen = false))
        assertTrue("the music has nothing: it is still there", listenBarShown(open, musicActive = false, last = "music", videoOpen = false))
        assertFalse("a film's player has the screen", listenBarShown(open, musicActive = false, last = "listen", videoOpen = true)); assertFalse(listenBarShown(none, false, "listen", false))
    }

    @Test fun theLineHasAGapAtEachChapterAndNoneWhereTheyWouldBeASmear() {
        assertEquals(listOf(1 / 6f, 4 / 6f), marksOf(episode("e1").chapters, 60 * MIN))
        assertEquals("one that begins behind the end is no mark", 1, marksOf(episode("e1").chapters, 30 * MIN).size)
        assertEquals(0, marksOf(List(120) { ListenChapter(it * 1000L) }, 60 * MIN).size); assertEquals(0, marksOf(episode("e1").chapters, 0).size)
    }
}
