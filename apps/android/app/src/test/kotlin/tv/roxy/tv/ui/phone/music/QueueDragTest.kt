package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.QueueEntry

/**
 * The carried row's moves on a list of its own (QueueDrag.kt), where nothing scrolls by
 * itself: the queue's page scrolls near its ends, which hides what a move does to the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class QueueDragTest {
    @get:Rule val compose = createComposeRule()

    private val entries = (1..40).map { QueueEntry(it.toLong(), MusicTrack(id = "s$it", title = "s$it", artist = "")) }

    // A lazy list follows its first row in view by its key. A row carried into that row's place
    // pushed it one down, the list went after it, and the carried row was scrolled out of view
    // above: "the queue bugs out when moving a song to the top".
    @Test fun aRowCarriedIntoTheFirstRowInViewKeepsTheListWhereItIs() {
        val list = LazyListState(firstVisibleItemIndex = 10)
        lateinit var drag: QueueDrag
        compose.setContent {
            drag = remember { QueueDrag(list) }
            LazyColumn(state = list, modifier = Modifier.height(400.dp)) {
                items(drag.order ?: entries, key = { it.key }) { Box(Modifier.fillMaxWidth().height(50.dp)) }
            }
        }
        val row = with(compose.density) { 50.dp.toPx() }
        compose.runOnIdle { drag.start(12L, entries) } // the second row in view
        compose.runOnIdle { assertEquals(true, drag.drag(-0.6f * row)) }
        compose.waitForIdle()
        assertEquals("the list stays where it was", 10, list.firstVisibleItemIndex)
        assertEquals("and the carried row is the first in view", 12L, list.layoutInfo.visibleItemsInfo.first().key)
        assertEquals(listOf(12L, 11L), drag.order!!.subList(10, 12).map { it.key })
    }

    private fun aList(first: Int): Pair<LazyListState, () -> QueueDrag> {
        val list = LazyListState(firstVisibleItemIndex = first)
        var drag: QueueDrag? = null
        compose.setContent {
            val d = remember { QueueDrag(list) }
            drag = d
            LazyColumn(state = list, modifier = Modifier.height(400.dp)) {
                items(d.order ?: entries, key = { it.key }) { Box(Modifier.fillMaxWidth().height(50.dp)) }
            }
        }
        return list to { drag!! }
    }

    @Test fun aMoveIsLaidOutByTheNextFrame() {
        val (_, drag) = aList(10)
        val row = with(compose.density) { 50.dp.toPx() }
        compose.runOnIdle { drag().start(12L, entries) }
        compose.runOnIdle { drag().drag(-0.6f * row); assertEquals(false, drag().laidOut()) }
        compose.waitForIdle()
        assertEquals(true, drag().laidOut())
    }
}
