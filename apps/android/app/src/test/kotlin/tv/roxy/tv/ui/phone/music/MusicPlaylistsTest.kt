package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.ui.phone.PhoneTheme

/** The music side's Playlists tab, a playlist's page and the liked songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicPlaylistsTest {
    @get:Rule val compose = createComposeRule()

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun top(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top

    private val late = MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24, durationMs = 72 * 60_000L)
    private var opened: String? = null
    private var liked = 0

    private fun tab(state: Read<PlaylistsData>) {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        compose.setContent { PhoneTheme { MusicPlaylistsBody(state, bottomInset = 0.dp, onOpenPlaylist = { opened = it.id }, onOpenLiked = { liked++ }) } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun theLikedSongsLeadThePlaylistsAsTheListTheyAre() {
        tab(Read.Ready(PlaylistsData(liked = 12, playlists = listOf(late, MusicPlaylist(id = "p2", name = "Sunday", trackCount = 1, durationMs = 200_000)))))
        // The reference's form: how many lists there are, the way to a new one, then the lists that are always there, two across.
        assertEquals(listOf(1, 1, 1, 1, 1, 1), listOf("Playlists", "2 playlists", "History", "Most played", "Liked songs", "On this phone").map { texts(it) })
        compose.onNode(hasTestTag("block-count") and hasText("12"), useUnmergedTree = true).assertExists()
        assertTrue("History and the most played over the liked songs, as theirs stand", top("History") < top("Liked songs") && top("Most played") < top("On this phone"))
        assertEquals("a playlist says how much it holds", 1, texts("24 songs  ·  1 h 12 min"))
        assertEquals(1, texts("1 song  ·  3 min"))
        assertTrue("the liked songs first", top("Liked songs") < top("Late drives") && top("Late drives") < top("Sunday"))
    }

    @Test fun aPressOpensThePlaylistOrTheLikedSongs() {
        tab(Read.Ready(PlaylistsData(liked = 12, playlists = listOf(late))))
        compose.onNodeWithText("Late drives").performClick()
        assertEquals("p1", opened)
        compose.onNodeWithTag("playlist-liked").performClick()
        assertEquals(1, liked)
    }

    @Test fun aProfileWithNoPlaylistsStillHasItsLikedSongs() {
        tab(Read.Ready(PlaylistsData(liked = 0, playlists = emptyList())))
        assertEquals(listOf(1, 1), listOf("Liked songs", "0 playlists").map { texts(it) })
        assertEquals(1, texts("No playlists yet. Make one here, or from a song's menu."))
    }

    @Test fun beforeTheyAreReadThePlaylistsArePlaceholders() {
        tab(Read.Loading)
        compose.onAllNodes(hasTestTag("music-page-loading")).assertCountEquals(1)
        assertEquals("the page's name is there already", 1, texts("Playlists"))
        assertEquals(0, texts("Liked songs"))
    }

    // ---- a playlist

    private fun song(i: Int, title: String, entry: Long) = MusicTrack(id = "t$i", title = title, artist = "Kite", durationMs = 210_000, entryId = entry)

    private fun playlist(d: PlaylistDetail) {
        compose.setContent { PhoneTheme { MusicPlaylistBody(Read.Ready(d), bottomInset = 0.dp) } }
        compose.waitForIdle()
    }

    @Test fun aPlaylistListsItsSongsInItsOwnOrderEachWithItsPlace() {
        playlist(PlaylistDetail(late, listOf(song(2, "Zero", 31), song(1, "Blue Hour", 32), song(2, "Zero", 33))))
        assertEquals(1, texts("Late drives"))
        assertEquals("what is in it, not what the server last counted", 1, texts("3 songs  ·  11 min"))
        assertEquals("the same song twice is there twice", 2, texts("Zero"))
        assertEquals(listOf(1, 1, 1), listOf("1", "2", "3").map { texts(it) })
        assertTrue("in the playlist's order, not by name", top("Zero") < top("Blue Hour"))
    }

    @Test fun anEmptyPlaylistSaysSo() {
        playlist(PlaylistDetail(late, emptyList()))
        assertEquals(1, texts("Nothing in this playlist yet."))
        assertEquals(1, texts("0 songs  ·  under a minute"))
    }

    // ---- the liked songs

    @Test fun theLikedSongsAreAListOfTheirOwn() {
        compose.setContent { PhoneTheme { MusicLikedBody(Read.Ready(listOf(song(1, "Blue Hour", 0), song(2, "Zero", 0))), bottomInset = 0.dp) } }
        compose.waitForIdle()
        assertEquals(listOf(1, 1, 1, 1), listOf("Liked songs", "2 songs  ·  7 min", "Blue Hour", "Zero").map { texts(it) })
    }

    @Test fun withNoSongLikedThePageSaysHowOneGetsThere() {
        compose.setContent { PhoneTheme { MusicLikedBody(Read.Ready(emptyList()), bottomInset = 0.dp) } }
        compose.waitForIdle()
        assertEquals(1, texts("Songs you give a heart show up here."))
    }

    @Test fun theListsThatAreAlwaysThereLeadToTheirPages() {
        val went = ArrayList<MusicPlace>()
        var kept = 0
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalMusicGoTo provides { p: MusicPlace -> went += p; Unit }, LocalOpenKept provides { kept++; Unit }, LocalKeptIds provides setOf("a", "b", "c")) {
                    MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 12, playlists = listOf(late), played = 205)), bottomInset = 0.dp, onOpenLiked = { liked++ })
                }
            }
        }
        // How many each holds stands at its card's end.
        assertEquals(listOf("205", "12", "3"), compose.onAllNodes(hasTestTag("block-count"), useUnmergedTree = true).fetchSemanticsNodes().map { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text })
        for (tag in listOf("playlist-history", "playlist-most", "playlist-liked", "playlist-kept")) compose.onNodeWithTag(tag).performClick()
        assertEquals(listOf<Any>(listOf(MusicPlace.History, MusicPlace.MostPlayed), 1, 1), listOf(went.toList(), liked, kept))
    }
}
