package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicCounts
import tv.roxy.tv.api.MusicEntry
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/** The music side's Home: what it draws for what was read (MusicHomeReadTest is how it is read). */
@RunWith(RobolectricTestRunner::class)
// A screen tall enough for the whole page: a list only makes the rows that are in view.
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicHomeTest {
    @get:Rule val compose = createComposeRule()

    private fun track(i: Int, title: String = "Song $i") = MusicTrack(id = "t$i", title = title, artist = "Artist $i", durationMs = 200_000)

    private val full = MusicHomeData(
        home = MusicHome(
            counts = MusicCounts(tracks = 816, albums = 57, artists = 300),
            recentlyAdded = listOf(MusicEntry(album = MusicAlbum(id = "al1", title = "Tidelands", artist = "Mara Voss")), MusicEntry(track = track(40, "A lone song"))),
            // The same song three times running, as a song on repeat is in the list of the last played.
            recentlyPlayed = listOf(track(1, "Blue Hour"), track(1, "Blue Hour"), track(1, "Blue Hour"), track(2, "Glasshouse")) + (3..9).map { track(it, "Played $it") },
            mostPlayed = (1..14).map { track(100 + it, "Loved $it") },
        ),
        playlists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24)),
        explore = listOf(MusicAlbum(id = "al7", title = "Lo-files", artist = "Various")),
        topArtists = listOf(MusicArtist(id = "ar1", name = "Kite", trackCount = 1)),
    )

    private var retried = 0

    private fun show(state: MusicHomeState) {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        compose.setContent { PhoneTheme { MusicHomeBody(state, bottomInset = 0.dp, onRetry = { retried++ }) } }
        compose.mainClock.advanceTimeBy(200)
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    // (A row draws only the cards that are on screen: a screen wide enough for every card of a row.)
    @Test @Config(qualifiers = "w1300dp-h915dp-land-xxhdpi") fun theLastPlayedAreSmallTilesAtTheTopASongOnRepeatOnce() {
        show(MusicHomeState.Ready(full))
        assertEquals("under a heading of their own, as every row has", 1, texts("Jump back in"))
        assertEquals("three plays of one song are one tile", 1, texts("Blue Hour"))
        assertEquals(1, texts("Glasshouse"))
        assertEquals("six tiles: the two, then four more", listOf(1, 1, 1, 1, 0), listOf(3, 4, 5, 6, 7).map { texts("Played $it") })
    }

    @Test fun theCountsAndTheRowsFollow() {
        show(MusicHomeState.Ready(full))
        assertEquals("the page says what it is", 1, texts("Music"))
        assertEquals("and what the library holds, under its name", 1, texts("816 songs  ·  300 artists  ·  57 albums"))
        val name = compose.onNodeWithText("Music").getUnclippedBoundsInRoot()
        val counts = compose.onNodeWithText("816 songs  ·  300 artists  ·  57 albums").getUnclippedBoundsInRoot()
        val first = compose.onNodeWithText("Jump back in").getUnclippedBoundsInRoot()
        assertTrue("name, counts, then the first row", name.bottom <= counts.top && counts.bottom <= first.top)
        for (row in listOf("Recently added", "Your playlists", "Explore your albums", "Top artists", "Most played")) assertEquals(row, 1, texts(row))
        assertEquals(1, texts("Late drives"))
        assertEquals("a playlist says how many songs it has", 1, texts("24 songs"))
        assertEquals(1, texts("Kite"))
        assertEquals("one is not many", 1, texts("1 song"))
    }

    @Test fun anAlbumThatCameInIsOneTileAndALoneSongAnother() {
        show(MusicHomeState.Ready(full))
        assertEquals(1, texts("Tidelands"))
        assertEquals(1, texts("A lone song"))
    }

    @Test @Config(qualifiers = "w1300dp-h915dp-land-xxhdpi") fun theMostPlayedAreTenInTheirOrder() {
        show(MusicHomeState.Ready(full))
        assertEquals(listOf(1, 1, 1), listOf(1, 2, 10).map { texts("Loved $it") })
        assertEquals("the tenth is the last", 0, texts("Loved 11"))
        assertEquals("with its place in its cover's corner", 1, texts("10"))
    }

    @Test fun aRowWithNothingInItIsNotThere() {
        show(MusicHomeState.Ready(MusicHomeData(home = MusicHome(counts = MusicCounts(tracks = 3, albums = 1, artists = 1)))))
        assertEquals("the counts are", 1, texts("3 songs  ·  1 artist  ·  1 album"))
        for (row in listOf("Jump back in", "Recently added", "Your playlists", "Explore your albums", "Top artists", "Most played")) assertEquals(row, 0, texts(row))
        compose.onAllNodes(hasTestTag("music-quick")).assertCountEquals(0)
    }

    @Test fun beforeItIsReadThePageIsPlaceholdersNotWords() {
        show(MusicHomeState.Loading)
        compose.onAllNodes(hasTestTag("music-home-loading")).assertCountEquals(1)
        assertEquals(0, texts("Recently added"))
        compose.onAllNodes(hasTestTag("music-home")).assertCountEquals(0)
    }

    @Test fun aPageThatCouldNotBeReadSaysSoAndCanBeTriedAgain() {
        show(MusicHomeState.Failed("Couldn't load your music."))
        assertEquals(1, texts("Couldn't load your music."))
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    @Test fun aServerWithNoMusicYetSaysWhatToExpect() {
        show(MusicHomeState.Ready(MusicHomeData(MusicHome())))
        assertEquals(1, texts("No music yet"))
        assertEquals("no row of nothing", 0, texts("0 songs  ·  0 artists  ·  0 albums"))
    }

    @Test fun whileTheServerReadsItsFolderThePageSaysThat() {
        show(MusicHomeState.Ready(MusicHomeData(MusicHome(scanning = true))))
        assertEquals(1, texts("Reading your music…"))
    }
}
