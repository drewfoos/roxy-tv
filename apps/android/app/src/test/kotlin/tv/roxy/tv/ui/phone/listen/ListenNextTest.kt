package tv.roxy.tv.ui.phone.listen

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.ui.phone.PhoneTheme

/** Up Next in the order it is put in: carried by its handle, and for who cannot drag, moved a row at a time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xhdpi")
class ListenNextTest {
    @get:Rule val compose = createComposeRule()
    private fun item(n: Int, place: ListenPlace? = null) = ListenItem("e$n", title = "Episode $n", showId = "s", showTitle = "Show", lengthMs = 3_600_000, place = place)
    private var line by mutableStateOf<List<ListenItem>?>((1..5).map { item(it) })
    private val orders = ArrayList<List<String>>()

    private fun open() {
        val hands = ListenHands(setNext = { ids -> orders += ids; line = ids.map { id -> line!!.first { it.id == id } } })
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalListen provides hands) { ListenNextBody(line, null, androidx.compose.ui.unit.Dp(80f), {}, {}) } } }
        compose.waitForIdle()
    }
    private fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun handle(n: Int) = compose.onAllNodesWithTag("listen-handle", useUnmergedTree = true)[n]
    private fun top(n: Int) = handle(n).getUnclippedBoundsInRoot().top

    @Test fun aRowCarriedByItsHandleTakesThePlaceItIsLetGoIn() {
        open()
        val row = with(compose.density) { (top(1) - top(0)).toPx() }
        compose.mainClock.autoAdvance = false // (a row that is held asks at every frame whether the list should scroll)
        fun turn() { compose.runOnUiThread { Snapshot.sendApplyNotifications() }; compose.mainClock.advanceTimeBy(50) }
        handle(0).performTouchInput { down(center) }; turn()
        for (i in 1..8) { handle(0).performTouchInput { moveBy(Offset(0f, row * 2.1f / 8)) }; turn() }
        assertTrue("it is under the finger", has("listen-carried")); assertEquals("nothing is told before it is let go", 0, orders.size)
        handle(0).performTouchInput { up() }; repeat(20) { turn() }
        assertEquals(listOf(listOf("e2", "e3", "e1", "e4", "e5")), orders)
        assertFalse("and it lies in its row again", has("listen-carried"))
    }

    @Test fun aScreenReaderMovesARowUpAndDown() {
        open()
        fun actions(n: Int) = compose.onNodeWithTag("listen-row-e$n").fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
        assertEquals("the first one only goes down", listOf("Move down"), actions(1).map { it.label }); assertEquals(listOf("Move up"), actions(5).map { it.label })
        compose.runOnIdle { actions(3).first { it.label == "Move up" }.action() }
        assertEquals(listOf("e1", "e3", "e2", "e4", "e5"), orders.single())
    }

    @Test fun itSaysHowMuchThereIsToHear() {
        assertEquals("2 to hear · 1 hr 30 min", nextSays(listOf(item(1), item(2, ListenPlace(1_800_000)))))
        assertEquals("one of no known length counts as one", "1 to hear", nextSays(listOf(item(1).copy(lengthMs = null))))
    }

    @Test fun whileItIsReadThereAreGreyRowsAndEmptyItSaysWhatItIsFor() {
        line = null; open(); assertTrue(has("listen-loading")); assertFalse(has("listen-next-empty"))
        line = emptyList(); compose.waitForIdle(); assertTrue(has("listen-next-empty"))
    }
}
