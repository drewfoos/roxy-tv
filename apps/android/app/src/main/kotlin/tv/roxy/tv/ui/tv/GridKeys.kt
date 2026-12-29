package tv.roxy.tv.ui.tv

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Up and Down in a grid keep their column, held down as well.
 *
 * Held, the keys come faster than the list scrolls, and the remote reaches the last row that is laid out. Compose then
 * makes the cells after it one by one and puts every one of them in the FIRST column, so the next one in the list was
 * taken, not the one below: from the third column Down went to the first, then to the second, then to the first of the row
 * after, two presses for every row. Here the list goes on by a row before such a key is answered: the row it goes to is
 * laid out as it will stand.
 *
 * [grid] on the grid, [cell] on each cell the remote can stand on, with the key it has in the grid.
 */
internal class GridKeys(private val state: LazyGridState) {
    private var on: Any? = null
    /** Each made once: an equal modifier lets a card skip. */
    private val cells = HashMap<Any, Modifier>()

    fun cell(key: Any): Modifier = cells.getOrPut(key) { Modifier.onFocusChanged { if (it.isFocused) on = key else if (on == key) on = null } }

    val grid: Modifier = Modifier.onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown) when (e.key) {
            Key.DirectionDown -> makeRoom(1)
            Key.DirectionUp -> makeRoom(-1)
        }
        false
    }

    /** With no cell laid out past the row the remote is on, the list moves until there is one: a row further, or two or three where a heading stands between. */
    private fun makeRoom(way: Int) {
        repeat(3) {
            val laid = state.layoutInfo
            val all = laid.visibleItemsInfo
            val here = all.firstOrNull { it.key == on } ?: return
            if (all.any { (it.row - here.row) * way > 0 && it.key in cells }) return
            val by = if (way > 0) all.maxOf { it.offset.y + it.size.height } + laid.mainAxisItemSpacing - laid.viewportEndOffset + 1
                else all.minOf { it.offset.y } - laid.mainAxisItemSpacing - laid.viewportStartOffset - 1
            if (by * way <= 0 || state.dispatchRawDelta(by.toFloat()) == 0f) return
        }
    }
}

@Composable
internal fun rememberGridKeys(state: LazyGridState): GridKeys = remember(state) { GridKeys(state) }
