package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Asked by Drew (2026-12-16): what a row that scrolls sideways (Continue Watching, Jump back
 * in) does when a card comes or goes. A card that came first waited out of view at the left
 * of a row standing at its start; such a row now stays at its start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class RowStartTest {
    @get:Rule val compose = createComposeRule()

    private fun firstInView(startAt: Int, change: (List<String>) -> List<String>): Pair<String, String> {
        val cards = mutableStateOf(listOf("a", "b", "c", "d", "e", "f"))
        val state = LazyListState(firstVisibleItemIndex = startAt)
        // The cards come in as the rows' own do: read where the row is drawn, and handed to it.
        compose.setContent { Row(cards.value, state) }
        compose.waitForIdle()
        val before = state.layoutInfo.visibleItemsInfo.first().key as String
        cards.value = change(cards.value)
        compose.waitForIdle()
        return before to state.layoutInfo.visibleItemsInfo.first().key as String
    }

    @androidx.compose.runtime.Composable
    private fun Row(cards: List<String>, state: LazyListState) {
        KeepsItsStart(state, cards)
        LazyRow(state = state) { items(cards, key = { it }) { Box(Modifier.width(300.dp)) } }
    }

    @Test fun aCardThatComesFirstIsSeenInARowAtItsStart() {
        assertEquals("a" to "z", firstInView(0) { listOf("z") + it })
    }

    @Test fun aRowScrolledAlongStaysWhereItWas() {
        assertEquals("c" to "c", firstInView(2) { listOf("z") + it })
    }

    @Test fun aCardThatGoesLeavesItsPlaceToTheNext() {
        assertEquals("a" to "b", firstInView(0) { it.drop(1) })
    }

    @Test fun homesRowsKeepTheirStart() {
        val ui = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneUi.kt").readText()
        assertTrue("Continue Watching", "KeepsItsStart(state, items.map { it.id })" in ui.substring(ui.indexOf("fun ContinueRow(")))
        assertTrue("the shows' other rows", "KeepsItsStart(state, items.map { it.id })" in ui.substring(ui.indexOf("fun PhoneRow(")))
        val music = File("src/main/kotlin/tv/roxy/tv/ui/phone/music/MusicHome.kt").readText()
        assertTrue("the music's rows", "tv.roxy.tv.ui.phone.KeepsItsStart(state, keys)" in music && "keys = quick.map { it.id }" in music)
    }
}
