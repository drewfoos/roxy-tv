package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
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
        assertEquals(1, texts("No song, artist or album fits “zzz”. Try fewer words, or another spelling."))
    }

    @Test fun wordsReadOtherwiseThanTypedAreSaid() {
        page("countin starz", Found.Results("countin starz", MusicSearch(tracks = listOf(MusicTrack(id = "t1", title = "Counting Stars", artist = "OneRepublic")), corrected = "counting stars")))
        assertEquals(1, texts("Showing results for counting stars"))
    }

    @Test fun wordsTakenAsTypedAreNotSaidAgain() {
        page("blue", Found.Results("blue", MusicSearch(tracks = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Kite")))))
        compose.onAllNodes(hasTestTag("search-read-as")).assertCountEquals(0)
    }

    /** The source knows a song by more than its name: one the library has is the library's, once, under what was found by name. */
    @Test fun theLibrarysOwnSongsFoundByTheSourceStandWithItsSongs() {
        val hour = MusicTrack(id = "t1", title = "Blue Hour", artist = "Kite")
        val opening = MusicTrack(id = "t2", title = "Be a flower", artist = "Ryokuoushoku Shakai")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicSearchBody(
                    "season 1 op", Found.Results("season 1 op", MusicSearch(tracks = listOf(hour))), bottomInset = 0.dp,
                    beyond = Beyond.Results("season 1 op", tv.roxy.tv.api.DiscoverFound(here = listOf(opening, hour))),
                )
            }
        }
        compose.mainClock.advanceTimeBy(200)
        assertEquals("each once", listOf(1, 1), listOf("Blue Hour", "Be a flower").map { texts(it) })
        assertEquals("counted among the songs", 1, texts("Songs  2"))
        assertEquals("nothing is said to be missing", 0, texts("Not in your library"))
    }

    @Test fun aSongOnlyTheSourceKnewIsNotNothingFound() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicSearchBody(
                    "season 1 op", Found.Results("season 1 op", MusicSearch()), bottomInset = 0.dp,
                    beyond = Beyond.Results("season 1 op", tv.roxy.tv.api.DiscoverFound(here = listOf(MusicTrack(id = "t2", title = "Be a flower", artist = "Ryokuoushoku Shakai")))),
                )
            }
        }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(1, texts("Be a flower"))
        assertEquals(0, texts("Nothing found"))
    }

    @Test fun aSearchThatFailedCanBeTriedAgain() {
        compose.setContent { PhoneTheme { MusicSearchBody("mara", Found.Failed("Couldn't load the search."), bottomInset = 0.dp, onAgain = { again++ }) } }
        compose.onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty()
        compose.onAllNodes(hasText("Retry"))[0].performClick()
        assertEquals(1, again)
    }

    // ---- what was searched last

    private val recent = tv.roxy.tv.music.RecentSearch(
        words = listOf("dream lantern", "ready or not"),
        opened = listOf(tv.roxy.tv.music.RecentItem("album", "al1", "Your Name", "RADWIMPS"), tv.roxy.tv.music.RecentItem("artist", "ar1", "Joost")),
    )

    @Test fun withNothingTypedThePageShowsWhatWasSearchedLast() {
        val searched = ArrayList<String>()
        val heldWords = ArrayList<String>()
        val heldItems = ArrayList<String>()
        val opened = ArrayList<String>()
        var cleared = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicSearchBody(
                    "", Found.Nothing, bottomInset = 0.dp, onType = { typed += it }, recent = recent,
                    onSearchWords = { searched += it }, onHoldWords = { heldWords += it }, onOpenRecent = { opened += it.id }, onHoldRecent = { heldItems += it.id },
                    onClearRecent = { cleared++ },
                )
            }
        }
        compose.mainClock.advanceTimeBy(200)
        assertEquals("the hint has made room for them", 0, texts("Search your music"))
        assertEquals(listOf(1, 1, 1, 1, 1), listOf("Recent searches", "dream lantern", "ready or not", "Your Name", "Joost").map { texts(it) })
        compose.onAllNodes(hasTestTag("recent-words"))[0].performClick()
        assertEquals(listOf("dream lantern"), searched)
        compose.onAllNodes(hasTestTag("recent-fill"), useUnmergedTree = true)[1].performClick()
        assertEquals("the arrow puts the words in the field", listOf("ready or not"), typed)
        // Held, words or a tile asks for its menu (Drew 2026-12-17: a hold that took it away at once was not wanted):
        // nothing is searched, opened or taken away by it.
        compose.onAllNodes(hasTestTag("recent-words"))[1].performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(listOf("ready or not"), heldWords)
        compose.onAllNodes(hasTestTag("recent-item"))[1].performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(listOf("ar1"), heldItems)
        assertEquals("a hold searches nothing", listOf("dream lantern"), searched)
        assertEquals("a hold opens nothing", emptyList<String>(), opened)
        compose.onAllNodes(hasTestTag("recent-item"))[0].performClick()
        assertEquals(listOf("al1"), opened)
        compose.onNodeWithTag("recent-clear", useUnmergedTree = true).performClick()
        assertEquals(1, cleared)
    }

    @Test fun aSongPlayedFromWhatWasFoundIsToldOf() {
        val played = ArrayList<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicSearchBody("blue", Found.Results("blue", MusicSearch(tracks = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Kite")))), bottomInset = 0.dp, onPlayed = { played += it.id })
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasText("Blue Hour"), useUnmergedTree = true)[0].performClick()
        assertEquals(listOf("t1"), played)
    }

    // The menu of words searched before: search them again, put them in the field, or take them off the list; each
    // entry does its own thing and nothing else.
    @Test fun wordsHeldHaveAMenuThatEndsWithTakingThemAway() {
        val done = ArrayList<String>()
        val ask = recentWordsMenu("ready or not", onSearch = { done += "search" }, onFill = { done += "fill" }, onForget = { done += "forget" })
        assertEquals("ready or not", ask.title)
        assertEquals(listOf("Search", "Put in the search box", "Remove from recent searches"), ask.entries.map { it.label })
        ask.entries.forEach { it.onSelect() }
        assertEquals(listOf("search", "fill", "forget"), done)
    }
}
