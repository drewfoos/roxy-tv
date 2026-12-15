package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The music side's Library: the order a list is in, how a list is read (once, again when
 * its order changes or the library has, never the old rows under a new order's name), and
 * what the page draws of each list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicLibraryTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    // ---- the order

    @Test fun everySortRunsItsOwnWayUntilItIsTurned() {
        assertFalse("names from A", Order("title").down)
        assertTrue("the newest first", Order("added").down)
        assertTrue("the most played first", Order("plays").down)
        assertFalse("the shortest first", Order("duration").down)
        assertTrue("the artists with the most songs first", Order("tracks").down)
        assertEquals("turned, the way is said", Order("title", "desc"), Order("title").turned())
        assertEquals("turned back, it is the sort's own again, and unsaid", Order("title"), Order("title").turned().turned())
        assertEquals(Order("added", "asc"), Order("added").turned())
        assertEquals(Order("added"), Order("added", "asc").turned())
    }

    // ---- how a list is read

    /** A list whose reads the test answers one by one. */
    private inner class Reads {
        val asked = ArrayList<Order>()
        val answers = ArrayList<CompletableDeferred<List<String>>>()
        val reader = ListReader(scope, Order("title"), "the songs") { order -> asked += order; CompletableDeferred<List<String>>().also { answers += it }.await() }
        fun rows() = reader.list.value.rows
    }

    @Test fun aListIsReadOnceAndIsThereWhenThePageComesBack() {
        val r = Reads()
        assertNull("placeholders before it is read", r.rows())
        r.reader.show()
        r.reader.show() // the page drawn again while the read is on its way
        assertEquals("one read", 1, r.asked.size)
        r.answers[0].complete(listOf("a", "b"))
        assertEquals(listOf("a", "b"), r.rows())
        r.reader.show()
        assertEquals("not read again for being shown again", 1, r.asked.size)
    }

    @Test fun inAnotherOrderTheOldRowsGiveWayToPlaceholdersUntilTheNewOnesAreIn() {
        val r = Reads()
        r.reader.show(); r.answers[0].complete(listOf("a", "b"))
        r.reader.show(Order("added"))
        assertEquals(Order("added"), r.reader.order.value)
        assertNull("not the title order's rows under \"Date added\"", r.rows())
        assertEquals(listOf(Order("title"), Order("added")), r.asked)
        r.answers[1].complete(listOf("b", "a"))
        assertEquals(listOf("b", "a"), r.rows())
    }

    @Test fun aReadOvertakenByAnotherOrderIsGivenUp() {
        val r = Reads()
        r.reader.show()
        r.reader.show(Order("added")) // before the first one answered
        r.answers[1].complete(listOf("newest", "older"))
        r.answers[0].complete(listOf("a", "b")) // late, and for an order that is no longer asked for
        assertEquals(listOf("newest", "older"), r.rows())
    }

    @Test fun aPullDownReadsAgainWithTheRowsStillThere() {
        val r = Reads()
        r.reader.show(); r.answers[0].complete(listOf("a"))
        r.reader.show(again = true, pulled = true)
        assertEquals(listOf("a"), r.rows())
        assertTrue("its circle shows", r.reader.list.value.refreshing)
        r.answers[1].complete(listOf("a", "b"))
        assertEquals(listOf("a", "b"), r.rows())
        assertFalse(r.reader.list.value.refreshing)
    }

    @Test fun aListThatCannotBeReadSaysSoAndOneAlreadyThereStays() {
        val r = Reads()
        r.reader.show(); r.answers[0].completeExceptionally(java.io.IOException("no route"))
        assertNull(r.rows())
        assertTrue("it says so", !r.reader.list.value.failed.isNullOrBlank())
        r.reader.show(again = true); r.answers[1].complete(listOf("a"))
        assertNull("a retry that works clears it", r.reader.list.value.failed)
        r.reader.show(again = true, pulled = true); r.answers[2].completeExceptionally(java.io.IOException("no route"))
        assertEquals("an old list is better than none", listOf("a"), r.rows())
        assertNull(r.reader.list.value.failed)
        assertFalse(r.reader.list.value.refreshing)
    }

    @Test fun aLibraryThatMovedIsReadAgainTheNextTimeTheListIsShown() {
        val r = Reads()
        r.reader.show(); r.answers[0].complete(listOf("a"))
        r.reader.stale()
        assertEquals("not at once: the list may not be on screen", 1, r.asked.size)
        r.reader.show()
        assertEquals(2, r.asked.size)
        assertEquals("with what was read still shown meanwhile", listOf("a"), r.rows())
        r.answers[1].complete(listOf("a", "new"))
        r.reader.show()
        assertEquals("and then it is fresh again", 2, r.asked.size)
    }

    // ---- what the page draws

    private fun song(i: Int, title: String, artist: String) = MusicTrack(id = "t$i", title = title, artist = artist, durationMs = 185_000)
    private val songs = listOf(song(1, "Blue Hour", "Mara Voss"), song(2, "Glasshouse", "Kite"))
    private val albums = listOf(MusicAlbum(id = "al1", title = "Tidelands", artist = "Mara Voss", year = 2021), MusicAlbum(id = "al2", title = "Lo-files", artist = "Various"))
    private val artists = listOf(MusicArtist(id = "ar1", name = "Mara Voss", trackCount = 14), MusicArtist(id = "ar2", name = "Kite", trackCount = 1))
    private val genres = listOf(MusicGenre("Dream Pop", 31, 4), MusicGenre("Hip-Hop", 1, 0))

    private fun library(section: LibrarySection, songs: List<MusicTrack> = this.songs, albums: List<MusicAlbum> = this.albums) {
        compose.setContent { PhoneTheme { MusicLibraryBody(section, songs, albums, artists, genres) } }
        compose.waitForIdle()
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun theSongsAreCardsUnderTheirOrderAndTheirCount() {
        library(LibrarySection.Songs)
        // The head is the choice of lists, where a name would stand (the bottom bar says "Library"); the list begins right under it.
        assertEquals(0, texts("Library"))
        val chips = compose.onNodeWithTag("library-Songs").getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithTag("list-count", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the chips stand in the head's row, over the list's bar", chips.bottom <= bar.top && chips.top.value < 60f)
        assertEquals(1, texts("2 songs"))
        assertEquals("sorted by title, to begin with", 1, texts("Title"))
        assertEquals(listOf(1, 1, 1), listOf("Blue Hour", "Mara Voss", "Glasshouse").map { texts(it) })
        assertEquals("each with its length", 2, texts("3:05"))
        compose.onAllNodes(hasContentDescription("Ascending: turn the order around")).assertCountEquals(1)
    }

    @Test fun anAlbumSaysItsArtistAndItsYearWhenItHasOne() {
        library(LibrarySection.Albums)
        assertEquals(1, texts("2 albums"))
        assertEquals(1, texts("Mara Voss  ·  2021"))
        assertEquals("no year, no dot", 1, texts("Various"))
        assertEquals("sorted by artist, to begin with", 1, texts("Artist"))
    }

    @Test fun anArtistSaysHowManySongsTheyAreOn() {
        library(LibrarySection.Artists)
        assertEquals(listOf(1, 1, 1), listOf("2 artists", "14 songs", "1 song").map { texts(it) })
    }

    @Test fun aGenreSaysItsSongsAndItsAlbumsWhenItHasAny() {
        library(LibrarySection.Genres)
        assertEquals(1, texts("2 genres"))
        assertEquals(1, texts("31 songs  ·  4 albums"))
        assertEquals("a genre no listed album has", 1, texts("1 song"))
        compose.onAllNodes(hasTestTag("order-sort")).assertCountEquals(0)
    }

    @Test fun aListWithNothingInItSaysWhy() {
        library(LibrarySection.Albums, albums = emptyList())
        assertEquals(1, texts("No albums yet"))
        assertEquals("and still how many", 1, texts("0 albums"))
    }

    // ---- the order's controls

    private var sorted: String? = null
    private var turned = 0

    private fun controls(order: Order) {
        compose.setContent { PhoneTheme { MusicColors { OrderRow(SONG_SORTS, order, count = "816 songs", onSort = { sorted = it }, onTurn = { turned++ }) } } }
    }

    @Test fun theOrdersButtonListsTheSortsAndAPressOnAnotherChoosesIt() {
        controls(Order("title"))
        assertEquals("closed", 0, texts("Date added"))
        compose.onNodeWithTag("order-sort").performClick()
        compose.waitForIdle()
        assertEquals(SONG_SORTS.map { 1 }, SONG_SORTS.map { compose.onAllNodes(hasTestTag("order-" + it.id), useUnmergedTree = true).fetchSemanticsNodes().size })
        compose.onAllNodes(hasContentDescription("Chosen"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("order-added").performClick()
        compose.waitForIdle()
        assertEquals("added", sorted)
        assertEquals("and the list closes", 0, texts("Date added"))
    }

    @Test fun aPressOnTheSortAlreadyChosenChoosesNothing() {
        controls(Order("title"))
        compose.onNodeWithTag("order-sort").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("order-title").performClick()
        compose.waitForIdle()
        assertNull(sorted)
    }

    @Test fun theArrowSaysWhichWayTheListRunsAndAPressTurnsIt() {
        controls(Order("added"))
        compose.onAllNodes(hasContentDescription("Descending: turn the order around")).assertCountEquals(1)
        compose.onNodeWithTag("order-turn").performClick()
        assertEquals(1, turned)
    }
}
