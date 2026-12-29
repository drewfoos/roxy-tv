package tv.roxy.tv.ui.tv

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A held key in a grid: straight down and straight up, however far behind the list's own scrolling is. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class GridKeysTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun aTv() { shadowOf(compose.activity.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true) }

    private var on = -1
    private fun pass(ms: Long) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

    /** A key held: a press every [every] ms, [n] of them. The columns it was on, in order. */
    private fun held(key: Key, n: Int, every: Long, columns: Int): List<Int> = List(n) { compose.onRoot().performKeyInput { pressKey(key, 0) }; pass(every); on % columns }

    private fun grid(columns: Int, count: Int, start: Int, headAt: Int = -1) {
        val first = FocusRequester()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val state = rememberLazyGridState()
            val keys = rememberGridKeys(state)
            LazyVerticalGrid(
                GridCells.Fixed(columns), state = state, contentPadding = PaddingValues(bottom = 36.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize().then(keys.grid),
            ) {
                items(count, key = { if (it == headAt) "head" else "cell$it" }, span = { GridItemSpan(if (it == headAt) columns else 1) }) { i ->
                    if (i == headAt) { Box(Modifier.height(500.dp)); return@items }
                    Box(Modifier.height(190.dp).then(if (i == start) Modifier.focusRequester(first) else Modifier).then(keys.cell("cell$i")).onFocusChanged { if (it.isFocused) on = i }.focusable())
                }
            }
        }
        pass(200)
        compose.runOnIdle { first.requestFocus() }
        pass(500)
        assertEquals(start, on)
    }

    @Test fun heldDownAndUpKeepTheColumn() {
        grid(columns = 4, count = 80, start = 2)
        assertEquals(List(19) { 2 }, held(Key.DirectionDown, 19, 16, 4))
        assertEquals("the last row", 78, on)
        pass(800)
        assertEquals(List(19) { 2 }, held(Key.DirectionUp, 19, 16, 4))
        assertEquals("the first row", 2, on)
    }

    /** A last row that is not full: the nearest of its cells. */
    @Test fun aShortLastRowIsReached() {
        grid(columns = 4, count = 78, start = 3)
        held(Key.DirectionDown, 19, 16, 4)
        assertEquals(77, on)
    }

    /** A heading between two parts, here nearly as tall as the screen: over it into the same column. */
    @Test fun overAHeadingIntoTheSameColumn() {
        grid(columns = 4, count = 41, start = 2, headAt = 20) // (20 cells, the heading, 20 more: their columns are one further on by number)
        held(Key.DirectionDown, 4, 16, 4)
        assertEquals("the last row over it", 18, on)
        held(Key.DirectionDown, 1, 16, 4)
        assertEquals("the first one under it", 23, on)
        held(Key.DirectionDown, 4, 16, 4)
        assertEquals("the last row", 39, on)
        held(Key.DirectionUp, 4, 16, 4)
        held(Key.DirectionUp, 1, 16, 4)
        assertEquals("over it again", 18, on)
    }

    /** (A card given another modifier each time it is drawn is drawn again with every change beside it.) */
    @Test fun aCellsModifierIsMadeOnce() {
        val keys = GridKeys(androidx.compose.foundation.lazy.grid.LazyGridState())
        org.junit.Assert.assertSame(keys.cell("a"), keys.cell("a"))
    }
}
