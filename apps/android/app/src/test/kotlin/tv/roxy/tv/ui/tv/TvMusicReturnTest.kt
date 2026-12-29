package tv.roxy.tv.ui.tv

import android.os.Looper
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * An album opened from the music's page and left again: the remote is on its tile. A shelf
 * comes in two tiles a frame, so in the page's first moment the third and every later tile
 * was not there, and the remote went to the list at the side, with the grid back at its top.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMusicReturnTest {
    @get:Rule val compose = createComposeRule()

    private val albums = (1..60).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it")) }
    private var there by mutableStateOf(true)
    private var rail by mutableStateOf(RailPage.Home)
    private val opened = mutableListOf<Route>()
    private val hands = TvMusicHands(PlayerHands(), menus = null, sheet = SheetHost(), hearts = null, open = { opened += it; there = false })

    @After fun stop() { FocusMemory.muteUntil = 0L }

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle(); Thread.sleep(20) }
    private fun words(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::words)
    private fun on(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull()?.let { words(it).firstOrNull() ?: "?" } ?: "nothing"
    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; settle() } }
    private fun top(text: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top

    private fun openMusic() {
        compose.setContent {
            RoxyTheme {
                // (As the navigation keeps a page that another one covers.)
                val holder = rememberSaveableStateHolder()
                TvShell(current = rail.takeIf { there }, onSelect = { rail = it }, onSwitchProfile = {}, music = true) {
                    if (there && rail == RailPage.Music) holder.SaveableStateProvider("music") {
                        TvMusicLibraryBody(shelves(emptyList()), "albums", Shown.Ready(albums), NowPlaying(), hands, onShelf = {}, onRetry = {})
                    }
                    else Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-Music").performClick()
        settle()
        // (For a moment after the rail closed the remote's place is not remembered: nobody is that quick.)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        settle()
        assertFalse(FocusMemory.muted())
        assertEquals("the remote is on the shelf", "Albums", on())
    }

    private fun openedAndLeft() {
        val album = on()
        assertTrue("the remote is on an album: $album", album.startsWith("Album "))
        val at = top(album)
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf<Route>(Route.MusicAlbum("al" + album.removePrefix("Album "))), opened)
        there = true
        settle()
        assertEquals("back on it", album, on())
        assertEquals("and the grid as it was", at, top(album))
    }

    @Test fun theRemoteIsOnTheAlbumItOpened() {
        openMusic()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionDown))
        openedAndLeft()
    }

    @Test fun andFarDownTheShelfToo() {
        openMusic()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionRight))
        repeat(7) { press(listOf(Key.DirectionDown)) }
        openedAndLeft()
    }

    // With rows below the one it is on: a grid that ends at that tile cannot stand where it stood.
    @Test fun andUpAgainFromFurtherDown() {
        openMusic()
        press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionRight))
        repeat(9) { press(listOf(Key.DirectionDown)) }
        repeat(3) { press(listOf(Key.DirectionUp)) }
        openedAndLeft()
    }
}
