package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The slim bar over a list (the reference's form): how many there are as a chip at the
 * left, with shuffle and play before it where the list is songs; what it is sorted by
 * and which way as one pill of two halves at the right.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class ListBarTest {
    @get:Rule val compose = createComposeRule()
    private val did = ArrayList<String>()
    private val sorts = listOf(SortChoice("title", "Title"), SortChoice("added", "Date added"))

    @Test fun aListOfSongsIsPlayedAndShuffledFromItsBar() {
        var songs by mutableStateOf(true)
        compose.setContent {
            PhoneTheme {
                OrderRow(
                    sorts, Order("title"), count = "9 songs",
                    onPlay = if (songs) ({ did += "play" }) else null, onShuffle = if (songs) ({ did += "shuffle" }) else null,
                    onSort = { did += "sort $it" }, onTurn = { did += "turn" },
                )
            }
        }
        compose.onNodeWithTag("list-count").assertExists()
        compose.onNodeWithText("9 songs").assertExists()
        compose.onNodeWithTag("page-shuffle").performClick()
        compose.onNodeWithTag("page-play").performClick()
        compose.onNodeWithTag("order-turn").performClick()
        assertEquals(listOf("shuffle", "play", "turn"), did)
        // A list of albums or artists is not something to play: its bar has the count and the order alone.
        songs = false
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("page-play")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("page-shuffle")).assertCountEquals(0)
        compose.onNodeWithTag("list-count").assertExists()
    }

    @Test fun aPageOfSongsHasPlayNextAndAddToQueueAmongItsSmallButtons() {
        fun song(id: String) = tv.roxy.tv.api.MusicTrack(id = id, title = "Song $id", artist = "Kite")
        val toast = ToastHost()
        val hands = PlayerHands(playNext = { did += "next " + it.joinToString("") { t -> t.id } }, playLast = { did += "last " + it.joinToString("") { t -> t.id } })
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalPlayer provides hands, LocalToast provides toast) { PlayButtons(listOf(song("a"), song("b"), song("c")), tv.roxy.tv.music.PlayedFrom.album("al1")) }
            }
        }
        compose.onNodeWithTag("page-next").performClick()
        assertEquals("3 songs playing next", toast.said?.second)
        compose.onNodeWithTag("page-queue").performClick()
        assertEquals("3 songs added to the queue", toast.said?.second)
        assertEquals(listOf("next abc", "last abc"), did)
    }

    @Test fun everyTabOfTheMusicsBarSaysItsNameAsTheShowsBarDoes() {
        compose.setContent { PhoneTheme { MusicBottomBar(tv.roxy.tv.ui.phone.Side.Music.tabs, tv.roxy.tv.ui.phone.Tab.MusicHome, "Drew", null, onSelect = {}) } }
        for (name in listOf("Home", "Library", "Playlists", "Search", "Account")) compose.onAllNodes(androidx.compose.ui.test.hasText(name), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun aListThatCannotBeSortedHasItsCountAlone() {
        compose.setContent { PhoneTheme { OrderRow(emptyList(), Order("title"), count = "3 songs", onSort = {}, onTurn = {}) } }
        compose.onNodeWithTag("list-count").assertExists()
        compose.onNodeWithText("3 songs").assertExists()
        compose.onAllNodes(hasTestTag("order-sort")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("order-turn")).assertCountEquals(0)
    }
}
