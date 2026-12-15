package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/** The music side's Search: what it draws for what was found (MusicSearchReadTest is what it asks, and when). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicSearchTest {
    @get:Rule val compose = createComposeRule()

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    // ---- what it draws

    private val typed = ArrayList<String>()
    private var again = 0

    private fun page(words: String, found: Found) {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        compose.setContent { PhoneTheme { MusicSearchBody(words, found, bottomInset = 0.dp, onType = { typed += it }, onAgain = { again++ }) } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun beforeAnythingIsTypedThePageSaysWhatItSearches() {
        page("", Found.Nothing)
        assertEquals(listOf(1, 1), listOf("Songs, artists, albums", "Search your music").map { texts(it) })
        // The field is the bar's head: a box in the bar itself, where a name would stand, and no name beside it.
        assertEquals(0, texts("Search"))
        val bar = compose.onNodeWithTag("music-top").getUnclippedBoundsInRoot()
        val box = compose.onNodeWithTag("music-search-box", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the box lies inside the bar", box.top >= bar.top && box.bottom <= bar.bottom && box.right <= bar.right)
        assertTrue("and takes the bar's width beside the hat", (box.right - box.left) > (bar.right - bar.left) * 0.6f)
        compose.onAllNodes(hasTestTag("music-search-clear"), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun whatIsTypedGoesToTheSearchAndTheCrossTakesItAway() {
        page("mar", Found.Searching)
        assertEquals("the hint has made room for the words", 0, texts("Songs, artists, albums"))
        compose.onAllNodes(hasTestTag("music-search-loading")).assertCountEquals(1)
        compose.onNodeWithTag("music-search-field").performTextInput("a")
        assertTrue("the field hands on what it holds: $typed", typed.single().contains("a") && typed.single().length == 4)
        compose.onNodeWithTag("music-search-clear", useUnmergedTree = true).performClick()
        assertEquals("", typed.last())
    }

    @Test fun theAnswerIsAFewArtistsAlbumsAndSongs() {
        page("mara", Found.Results("mara", MusicSearch(artists = listOf(MusicArtist(id = "ar1", name = "Mara Voss", trackCount = 14)), albums = listOf(MusicAlbum(id = "al1", title = "Tidelands", artist = "Mara Voss")), tracks = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss, Kite", durationMs = 185_000)))))
        assertEquals(listOf(1, 1, 1), listOf("Artists", "Albums", "Songs").map { texts(it) })
        assertEquals(listOf(1, 1, 1, 1), listOf("14 songs", "Tidelands", "Blue Hour", "Mara Voss, Kite").map { texts(it) })
    }

    @Test fun aKindWithNothingFoundHasNoHeading() {
        page("blue", Found.Results("blue", MusicSearch(tracks = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Kite")))))
        assertEquals(listOf(0, 0, 1), listOf("Artists", "Albums", "Songs").map { texts(it) })
    }

    @Test fun wordsNothingHasSayWhichWords() {
        page("zzz", Found.Results("zzz", MusicSearch()))
        assertEquals(1, texts("Nothing found"))
        assertEquals(1, texts("No song, artist or album has all of “zzz” in its name."))
    }

    @Test fun aSearchThatFailedCanBeTriedAgain() {
        compose.setContent { PhoneTheme { MusicSearchBody("mara", Found.Failed("Couldn't load the search."), bottomInset = 0.dp, onAgain = { again++ }) } }
        compose.onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty()
        compose.onAllNodes(hasText("Retry"))[0].performClick()
        assertEquals(1, again)
    }
}
