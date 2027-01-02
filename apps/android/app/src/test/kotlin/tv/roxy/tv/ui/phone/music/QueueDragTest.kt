package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.QueueEntry

/** A row carried in the queue (QueueDrag.kt): where it would land, how the others step aside, and the one change at its end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class QueueDragTest {
    @get:Rule val compose = createComposeRule()

    @Test fun itWouldLandOnThePlaceUnderItsMiddle() {
        val rows = (0..3).map { RowSpan(it, it * 100f, 100f) }
        assertEquals(1, slotUnder(150f, rows))
        assertEquals("a place's top is its own", 2, slotUnder(200f, rows))
        assertNull("over nothing", slotUnder(450f, rows))
        assertNull(slotUnder(-1f, rows))
    }

    @Test fun theRowsBetweenStepAsideIntoTheRoomItLeft() {
        // Carried down from 1 to 3: 2 and 3 go up a row; 0 and 4 stay; the carried one is drawn apart.
        assertEquals(listOf(0f, 0f, -100f, -100f, 0f), (0..4).map { stepAside(it, 1, 3, 100f) })
        // Carried up from 3 to 1: 1 and 2 go down a row.
        assertEquals(listOf(0f, 100f, 100f, 0f, 0f), (0..4).map { stepAside(it, 3, 1, 100f) })
        assertEquals("over its own place: nothing steps aside", List(5) { 0f }, (0..4).map { stepAside(it, 2, 2, 100f) })
    }

    @Test fun theListScrollsUnderARowHeldNearItsEnds() {
        // A window 0..1000 with an edge of 100 and at most 10 a frame.
        assertEquals(0f, edgeSpeed(400f, 500f, 0f, 1000f, 100f, 10f))
        assertEquals("half way into the top's edge", -5f, edgeSpeed(50f, 150f, 0f, 1000f, 100f, 10f))
        assertEquals("at the top", -10f, edgeSpeed(0f, 100f, 0f, 1000f, 100f, 10f))
        assertEquals("into the foot's", 5f, edgeSpeed(850f, 950f, 0f, 1000f, 100f, 10f))
        assertEquals(10f, edgeSpeed(900f, 1000f, 0f, 1000f, 100f, 10f))
    }

    // The one change at the end, a row put in the place of the first row in view: a lazy list keeps its first row by
    // its key and went after it, and the row just let go was out of view above. It is made with the list told to stay.
    @Test fun theMoveTheyLandWithLeavesEveryRowWhereItWasDrawn() {
        val entries = (1..40).map { QueueEntry(it.toLong(), MusicTrack(id = "s$it", title = "s$it", artist = "")) }
        val queue = mutableStateOf(PlayQueue(entries, 0, null, 40))
        val list = LazyListState(firstVisibleItemIndex = 10) // its first row whole in view (one half under the head is brought into view: aRowLetGoAtAnEnd…)
        lateinit var drag: QueueDrag
        lateinit var scope: CoroutineScope
        compose.setContent {
            drag = remember { QueueDrag(list) }
            scope = rememberCoroutineScope()
            val q = queue.value
            SideEffect { drag.landed(q.entries) }
            LazyColumn(state = list, modifier = Modifier.height(400.dp)) { items(q.entries, key = { it.key }) { Box(Modifier.fillMaxWidth().height(50.dp)) } }
        }
        val row = with(compose.density) { 50.dp.toPx() }
        compose.runOnIdle { drag.start(13L, queue.value.entries) } // the third row in view
        compose.runOnIdle { drag.drag(-2.2f * row) }
        compose.runOnIdle { assertEquals("over the first row in view", 10, drag.over) }
        compose.runOnIdle { scope.launch { drag.drop({ queue.value.entries }) { a, b -> queue.value = queue.value.move(a, b) } } }
        compose.waitForIdle()
        assertEquals("the list stays where it was", 10 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals("and the row let go is the one there", 13L, list.layoutInfo.visibleItemsInfo.first().key)
        assertNull("the carry is over", drag.key)
    }

    // Let go near the list's foot: the list stops scrolling under it at once, and where it lands is where it was let go.
    @Test fun aRowLetGoNearTheEndsLandsWhereItWasLetGo() {
        val entries = (1..40).map { QueueEntry(it.toLong(), MusicTrack(id = "s$it", title = "s$it", artist = "")) }
        val queue = PlayQueue(entries, 0, null, 40)
        val list = LazyListState(firstVisibleItemIndex = 10)
        lateinit var drag: QueueDrag
        lateinit var scope: CoroutineScope
        compose.setContent {
            drag = remember { QueueDrag(list) }
            scope = rememberCoroutineScope()
            LazyColumn(state = list, modifier = Modifier.height(400.dp)) { items(entries, key = { it.key }) { Box(Modifier.fillMaxWidth().height(50.dp)) } }
        }
        val row = with(compose.density) { 50.dp.toPx() }
        compose.runOnIdle { drag.start(12L, entries) }
        compose.runOnIdle { drag.drag(6.5f * row) } // into the foot's edge
        val edge = row
        compose.runOnIdle { assertTrue("held there, the list would scroll", drag.scrollSpeed(edge, 10f) > 0f) }
        val landing = drag.over
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { drag.drop({ queue.entries }) { _, _ -> } } }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals("let go: nothing scrolls under it", 0f, drag.scrollSpeed(edge, 10f))
            list.dispatchRawDelta(row) // whatever moves the list now
            assertEquals(false, drag.aim())
            assertEquals("where it lands is where it was let go", landing, drag.over)
        }
    }

    // Found on the phone: let go at the head while the list scrolled under it, the song landed in the first row in
    // view, which was half under the head, and stayed there half hidden ("dropped weird"). The list now brings the row
    // it lands in whole into view first, at either end.
    @Test fun aRowLetGoAtAnEndLandsInARowWhollyInView() {
        val entries = (1..40).map { QueueEntry(it.toLong(), MusicTrack(id = "s$it", title = "s$it", artist = "")) }
        val queue = mutableStateOf(PlayQueue(entries, 0, null, 40))
        val list = LazyListState(firstVisibleItemIndex = 10, firstVisibleItemScrollOffset = 30) // the first row in view is 30 px under the head
        lateinit var drag: QueueDrag
        lateinit var scope: CoroutineScope
        compose.setContent {
            drag = remember { QueueDrag(list) }
            scope = rememberCoroutineScope()
            val q = queue.value
            SideEffect { drag.landed(q.entries) }
            LazyColumn(state = list, modifier = Modifier.height(400.dp)) { items(q.entries, key = { it.key }) { Box(Modifier.fillMaxWidth().height(50.dp)) } }
        }
        val row = with(compose.density) { 50.dp.toPx() }
        compose.runOnIdle { drag.start(14L, queue.value.entries) }
        compose.runOnIdle { drag.drag(-10f * row) } // held at the head
        compose.runOnIdle { assertEquals("over the row half under the head", 10, drag.over) }
        compose.runOnIdle { scope.launch { drag.drop({ queue.value.entries }) { a, b -> queue.value = queue.value.move(a, b) } } }
        compose.waitForIdle()
        val landed = list.layoutInfo.visibleItemsInfo.first { it.key == 14L }
        assertEquals("the row it landed in, whole in view", 0, landed.offset)
        assertEquals(10, landed.index)
    }
}
