package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.Repeat
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The queue's page and what the now-playing page offers for the queue: shuffle, repeat, a
 * press on a row, a row's menu (the web's queue: apps/web/src/music/MusicBar.tsx).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class QueueTest {
    @get:Rule val compose = createComposeRule()

    private fun song(id: String, ms: Long = 180_000) = MusicTrack(id = id, title = "Song $id", artist = "Kite", durationMs = ms)
    private val songs = listOf(song("a"), song("b"), song("c"), song("d", ms = 60_000))

    /** Four songs, on the second. */
    private var queue = PlayQueue.start(songs, 1)
    private val did = ArrayList<String>()
    private val hands = PlayerHands(
        toggle = { did += "toggle" }, jump = { did += "jump $it" }, move = { a, b -> did += "move $a to $b" }, remove = { did += "remove $it" }, clear = { did += "clear" },
        setShuffle = { did += "shuffle $it" }, cycleRepeat = { did += "repeat" },
    )
    private val sheet = SheetHost()

    /** With the clock held, a state written by a press or by the test is drawn only once it is said to have changed. */
    private fun drawn() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    // ---- the rules by themselves

    @Test fun theQueuesHeadSaysHowManySongsAndHowLongWhatIsToComeIs() {
        assertEquals("4 songs  ·  4 min left", queueSays(queue)) // c (3 min) and d (1 min) are still to come
        assertEquals("on its last song nothing is left", "4 songs", queueSays(queue.at(3)))
        assertEquals("1 song", queueSays(PlayQueue.start(songs.take(1), 0)))
    }

    private fun offered(i: Int) = queueEntries(queue.entries[i].key, { queue }, hands).map { it.label }

    @Test fun aRowsMenuOffersWhatMakesSenseForWhereTheRowIs() {
        assertEquals("played already", listOf("Move to the end", "Remove from the queue"), offered(0))
        assertEquals("the song that plays", listOf("Move to the end", "Remove from the queue"), offered(1))
        assertEquals("next already", listOf("Move to the end", "Remove from the queue"), offered(2))
        assertEquals("the last: it can come next, and is at the end", listOf("Move to next", "Remove from the queue"), offered(3))
        assertEquals("an entry that is no longer in the queue has no menu", emptyList<SheetEntry>(), queueEntries(999, { queue }, hands))
    }

    @Test fun aMenusEntryActsOnWhereItsSongIsWhenItIsChosen() {
        val last = queueEntries(queue.entries[3].key, { queue }, hands)
        // The player moved on by a song while the menu was open: "next" is one further on.
        queue = queue.at(2)
        last.first { it.label == "Move to next" }.onSelect()
        assertEquals("nothing to do: it is next already", emptyList<String>(), did)
        last.first { it.label == "Remove from the queue" }.onSelect()
        assertEquals(listOf("remove 3"), did)
        // A song before it was taken out meanwhile: it lies one place higher.
        val third = queueEntries(queue.entries[2].key, { queue }, hands)
        queue = queue.removeAt(0).queue
        third.first { it.label == "Move to the end" }.onSelect()
        assertEquals(listOf("remove 3", "move 1 to 2"), did)
    }

    // ---- the page

    private fun queuePage(now: NowPlaying = NowPlaying(songs[1], playing = true, index = 1, count = 4)) {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalSheet provides sheet) { PhoneTheme { QueuePage(queue, now, hands, onClose = { did += "close" }) } } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun theQueueListsItsSongsWithTheOneThatPlaysMarked() {
        queuePage()
        compose.onAllNodes(hasTestTag("queue-row")).assertCountEquals(4)
        compose.onAllNodes(hasTestTag("song-current") and hasContentDescription("Playing"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("queue-says") and hasText("4 songs  ·  4 min left"), useUnmergedTree = true).assertExists()
    }

    // ---- carrying a row by its handle

    private fun handle(id: String) = compose.onNode(hasContentDescription("Move Song $id"), useUnmergedTree = true)
    private fun topOf(id: String) = compose.onNode(hasText("Song $id"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun order() = listOf("a", "b", "c", "d").sortedBy { topOf(it) }
    private val rowPx get() = with(compose.density) { QueueRowHeight.toPx() }
    private fun moves() = did.filter { it.startsWith("move") }

    /** The handle of [id] taken up and carried [rows] rows (less than 0: up), in small steps as a finger goes. */
    private fun carry(id: String, rows: Float, steps: Int = 16) {
        handle(id).performTouchInput { down(center) }
        drawn()
        repeat(steps) { handle(id).performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, rows * rowPx / steps)) }; drawn() }
    }

    private fun letGo(id: String) {
        handle(id).performTouchInput { up() }
        repeat(5) { drawn() }
    }

    @Test fun aRowCarriedToTheTopGoesThereAndThePlayerIsToldOnceWhereItIsLetGo() {
        queuePage()
        val firstPlace = topOf("a")
        carry("d", -3.3f)
        assertEquals("the rows make room as it passes", listOf("d", "a", "b", "c"), order())
        // A lazy list follows its first row by its key: unguarded, it scrolled after "a" and the carried row went out of view above.
        assertTrue("the list stays where it was", kotlin.math.abs(topOf("a") - (firstPlace + rowPx)) < rowPx / 2)
        assertEquals("nothing is told while it is carried", emptyList<String>(), moves())
        letGo("d")
        assertEquals(listOf("move 3 to 0"), moves())
        assertEquals("and the rows do not go back while the player answers", listOf("d", "a", "b", "c"), order())
    }

    @Test fun theMarkOfTheSongThatPlaysGoesWithItWhenItIsCarried() {
        queuePage()
        carry("b", 1.3f)
        assertEquals(listOf("a", "c", "b", "d"), order())
        val mark = compose.onNode(hasTestTag("song-current"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("the mark is on the carried song's row, not on the row that took its place", kotlin.math.abs(mark - topOf("b")) < rowPx / 2)
        letGo("b")
        assertEquals(listOf("move 1 to 2"), moves())
    }

    // Two moves of the finger before the list has laid the rows out again: the second must not see the old places and put the row back.
    @Test fun aQuickFingerDoesNotPutTheRowBack() {
        queuePage()
        handle("d").performTouchInput { down(center) }
        drawn()
        handle("d").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, -0.4f * rowPx)); moveBy(androidx.compose.ui.geometry.Offset(0f, -0.3f * rowPx)); moveBy(androidx.compose.ui.geometry.Offset(0f, -0.02f * rowPx)) }
        drawn()
        assertEquals(listOf("a", "b", "d", "c"), order())
        letGo("d")
        assertEquals(listOf("move 3 to 2"), moves())
    }

    /** A long queue on a phone's screen, on its 21st song: the page opens two rows above it. */
    private fun longQueue() {
        val many = (1..40).map { song("s$it") }
        queue = PlayQueue.start(many, 20)
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalSheet provides sheet) { PhoneTheme { QueuePage(queue, NowPlaying(many[20], playing = true, index = 20, count = 40), hands, onClose = {}) } } }
        compose.mainClock.advanceTimeBy(200)
    }

    /**
     * The song [id] taken up by its handle, carried [rows] rows in small steps, and held there for [holdMs]; the move
     * the player is told. [unseen] is told at how many of the looks taken while it was held the song was not drawn
     * whole on the screen (on the phone it vanished for a frame now and then, carried up quickly).
     */
    private fun carryAndHold(id: String, rows: Float, holdMs: Long, unseen: (Int) -> Unit): String {
        val handle = compose.onNode(hasContentDescription("Move Song $id"), useUnmergedTree = true)
        handle.performTouchInput { down(center) }
        drawn()
        repeat(20) { handle.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, rows * rowPx / 20)) }; drawn() }
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        var missing = 0
        repeat((holdMs / 250).toInt()) {
            compose.mainClock.advanceTimeBy(250)
            val seen = compose.onAllNodes(hasText("Song $id"), useUnmergedTree = true).fetchSemanticsNodes()
            if (seen.size != 1 || seen[0].boundsInRoot.top < screen.top || seen[0].boundsInRoot.bottom > screen.bottom) missing++
        }
        unseen(missing)
        drawn()
        handle.performTouchInput { up() }
        repeat(5) { drawn() }
        return moves().single()
    }

    // Carried up past the queue's head and held there: the list scrolls up under it to the top, and the song is drawn
    // where the finger holds it all the way (found on the phone: carried up quickly, it vanished for a frame and the
    // rows under it jumped; the list itself was being reordered under the finger).
    @Test @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun aRowHeldAboveTheListCarriesOnUpToTheTop() {
        longQueue()
        var unseen = -1
        assertEquals("all the way to the top", "move 20 to 0", carryAndHold("s21", -6f, holdMs = 8_000) { unseen = it })
        assertEquals("and always in sight", 0, unseen)
    }

    // And down past the queue's foot, to the end.
    @Test @Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun aRowHeldBelowTheListCarriesOnDownToTheEnd() {
        longQueue()
        var unseen = -1
        assertEquals("move 20 to 39", carryAndHold("s21", 8f, holdMs = 10_000) { unseen = it })
        assertEquals(0, unseen)
    }

    // The player's answer can come after another change (the next song began): the carried order stays until the answer says it.
    @Test fun theCarriedOrderStaysUntilThePlayersQueueSaysTheSame() {
        val live = androidx.compose.runtime.mutableStateOf(queue)
        val now = NowPlaying(songs[1], playing = true, index = 1, count = 4)
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalSheet provides sheet) { PhoneTheme { QueuePage(live.value, now, hands, onClose = {}) } } }
        compose.mainClock.advanceTimeBy(200)
        carry("d", -3.3f)
        letGo("d")
        live.value = live.value.copy(index = 2) // the next song, before the move is heard of
        drawn()
        assertEquals(listOf("d", "a", "b", "c"), order())
        live.value = live.value.move(3, 0)
        drawn()
        compose.mainClock.advanceTimeBy(2_000)
        drawn()
        assertEquals("the player's own order now, the same", listOf("d", "a", "b", "c"), order())
    }

    /** Whether the row holding song [id] reads as played: a row marked so whose box holds the song's title. */
    private fun played(id: String): Boolean {
        val title = compose.onNode(hasText("Song $id"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
        return compose.onAllNodes(hasTestTag("queue-row") and androidx.compose.ui.test.SemanticsMatcher("reads as played") { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }?.contains("Played") == true }, useUnmergedTree = true).fetchSemanticsNodes().any { it.boundsInRoot.contains(title) }
    }

    // Found on the phone: the song that plays carried up quickly made the rows blink. Each row it passed turned from
    // played (stepped back) to to-come at once; while it is carried they now stay as they were when it was taken up.
    @Test fun whileTheSongThatPlaysIsCarriedWhatWasPlayedStaysSo() {
        queuePage()
        assertTrue("a was played before b, which plays", played("a"))
        carry("b", -1.3f)
        assertEquals(listOf("b", "a", "c", "d"), order())
        assertTrue("passed by the song that plays, it still reads as played while it is carried", played("a"))
        assertTrue("the carried row is not stepped back", !played("b"))
        letGo("b")
    }

    @Test fun aPlayedSongIsNotSteppedBackWhileItIsCarried() {
        queuePage()
        assertTrue(played("a"))
        carry("a", 0.3f)
        assertTrue("the row in the hand is drawn whole", !played("a"))
        letGo("a")
    }

    // It lands on a place once its middle is over it (the web's rule): carried down three quarters of a row (less the
    // touch slop before a drag begins), its middle is over the next row's place while its top is still over its own.
    @Test fun aRowCarriedPastItsNeighboursMiddleTakesItsPlace() {
        queuePage()
        carry("c", 0.75f)
        assertEquals(listOf("a", "b", "d", "c"), order())
        letGo("c")
        assertEquals(listOf("move 2 to 3"), moves())
    }

    @Test fun aRowLetGoOverItsOwnPlaceMovesNothing() {
        queuePage()
        carry("c", 0.3f)
        letGo("c")
        assertEquals(emptyList<String>(), moves())
        assertEquals(listOf("a", "b", "c", "d"), order())
    }

    @Test fun whenThePlayerNeverAnswersTheQueuesOwnOrderComesBack() {
        queuePage()
        carry("d", -3.3f)
        letGo("d")
        compose.mainClock.advanceTimeBy(2_000)
        drawn()
        assertEquals("this test's queue never moves", listOf("a", "b", "c", "d"), order())
    }

    // On the row that plays: back to the player, the music going on (Drew 2026-12-16: "I dont pause songs from queue ever").
    @Test fun aPressOnARowPlaysFromThereAndOnTheRowThatPlaysGoesBackToThePlayer() {
        queuePage()
        compose.onNodeWithText("Song d").performClick()
        compose.onNodeWithText("Song b").performClick()
        compose.onNodeWithText("Song a").performClick() // one that was played: back to it
        assertEquals(listOf("jump 3", "close", "jump 0"), did)
    }

    @Test fun aRowsThreeDotsOpenItsMenuInTheSheetAndClearEmptiesTheQueue() {
        queuePage()
        assertNull(sheet.ask)
        compose.onNode(hasTestTag("queue-more") and hasContentDescription("More for Song d")).performClick()
        val ask = sheet.ask
        assertNotNull(ask)
        assertEquals(listOf("Song d", "Kite"), listOf(ask!!.title, ask.subtitle))
        assertEquals(listOf("Move to next", "Remove from the queue"), ask.entries.map { it.label })
        ask.entries.first().onSelect()
        assertEquals(listOf("move 3 to 2"), did)
        compose.onNodeWithTag("queue-clear").performClick()
        compose.onNodeWithTag("queue-close").performClick()
        assertEquals(listOf("move 3 to 2", "clear", "close"), did)
    }

    // ---- the sheet

    @Test fun theSheetShowsWhatItWasAskedAndAPressOnAnEntryClosesItAndDoesIt() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("music-sheet")).assertCountEquals(0)
        sheet.show(SheetAsk("Song d", "Kite", listOf(SheetEntry("Move to next") { did += "next" }, SheetEntry("Remove from the queue", danger = true) { did += "remove" })))
        drawn()
        compose.onAllNodes(hasTestTag("sheet-entry")).assertCountEquals(2)
        compose.onNodeWithText("Remove from the queue").performClick()
        drawn()
        assertEquals(listOf("remove"), did)
        assertNull("it is gone with the press", sheet.ask)
        compose.onAllNodes(hasTestTag("music-sheet")).assertCountEquals(0)
    }

    @Test fun aPressBesideTheSheetClosesItAndDoesNothing() {
        compose.mainClock.autoAdvance = false
        sheet.show(SheetAsk("Song d", null, listOf(SheetEntry("Remove from the queue") { did += "remove" })))
        compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        compose.mainClock.advanceTimeBy(100)
        // (Beside it: the menu is a window in the middle of the screen, so the press is at the screen's corner.)
        compose.onNodeWithTag("music-sheet-veil").performTouchInput { click(androidx.compose.ui.geometry.Offset(8f, 8f)) }
        assertNull(sheet.ask)
        assertEquals(emptyList<String>(), did)
    }

    // ---- shuffle, repeat and the way to the queue, on the now-playing page

    private fun playerPage(now: NowPlaying) {
        compose.mainClock.autoAdvance = false // the page asks where the song is for as long as it is shown
        compose.setContent { CompositionLocalProvider(LocalSheet provides sheet) { PhoneTheme { NowPlayingPage(now, hands, queue = queue, onClose = { did += "close" }) } } }
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun shuffleAndRepeatSayHowTheyStandAndAPressChangesThem() {
        playerPage(NowPlaying(songs[1], playing = true, index = 1, count = 4))
        compose.onNode(hasTestTag("now-playing-shuffle") and hasContentDescription("Shuffle is off")).performClick()
        compose.onNode(hasTestTag("now-playing-repeat") and hasContentDescription("Repeat is off")).performClick()
        assertEquals(listOf("shuffle true", "repeat"), did)
    }

    @Test fun aShuffledRepeatingQueueSaysSoAndShuffleIsTurnedOffByThePress() {
        playerPage(NowPlaying(songs[1], playing = true, index = 1, count = 4, shuffled = true, repeat = Repeat.One))
        compose.onNode(hasTestTag("now-playing-repeat") and hasContentDescription("Repeat: this song")).assertExists()
        compose.onNode(hasTestTag("now-playing-shuffle") and hasContentDescription("Shuffle is on")).performClick()
        assertEquals(listOf("shuffle false"), did)
        assertEquals(listOf("Repeat is off", "Repeat: the whole queue", "Repeat: this song"), listOf(Repeat.Off, Repeat.All, Repeat.One).map(::repeatSays))
    }

    @Test fun theQueueOpensOverThePlayerAndItsArrowGoesBackToThePlayer() {
        playerPage(NowPlaying(songs[1], playing = true, index = 1, count = 4))
        compose.onAllNodes(hasTestTag("music-queue")).assertCountEquals(0)
        compose.onNodeWithTag("now-playing-queue").performClick()
        drawn()
        compose.onAllNodes(hasTestTag("queue-row")).assertCountEquals(4)
        compose.onNodeWithTag("queue-close").performClick()
        drawn()
        compose.onAllNodes(hasTestTag("music-queue")).assertCountEquals(0)
        assertEquals("the player itself was not put away", emptyList<String>(), did)
    }
}
