package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test fun aCarriedRowTakesANeighboursPlaceOncePastItsMiddle() {
        assertEquals(0, carried(0f, 64f))
        assertEquals("not yet at the middle of the row below", 0, carried(31f, 64f))
        assertEquals(1, carried(33f, 64f))
        assertEquals(1, carried(95f, 64f))
        assertEquals(2, carried(97f, 64f))
        assertEquals("upwards the same", listOf(0, -1, -2), listOf(-31f, -33f, -97f).map { carried(it, 64f) })
        assertEquals("a row with no height moves nothing", 0, carried(500f, 0f))
    }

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

    @Test fun aPressOnARowPlaysFromThereAndOnTheRowThatPlaysPauses() {
        queuePage()
        compose.onNodeWithText("Song d").performClick()
        compose.onNodeWithText("Song b").performClick()
        compose.onNodeWithText("Song a").performClick() // one that was played: back to it
        assertEquals(listOf("jump 3", "toggle", "jump 0"), did)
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
