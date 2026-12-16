package tv.roxy.tv.ui.phone.music

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.QueueEntry

/*
 * A row of the queue carried by its handle (the web's rule, apps/web/src/music/Reorder.tsx:
 * the row goes with the finger, the others make room as it passes, and the player is told
 * once, where it was let go).
 *
 * The mechanism is the phone's own. The player's queue is not touched while a row is
 * carried: an order of the page's own is ([QueueDrag.order]), changed at once as the row
 * passes a neighbour's middle, so the row never waits on the player's answer (it did, and
 * jumped back a row and forth again at each step). The other rows slide to their new places
 * (the list's own item animation); the list scrolls while the row is held near its top or
 * its foot; and a move that takes the first row in view, or puts a row in its place, keeps
 * the list where it is: a lazy list follows its first row by its key, and the whole list
 * jumped to wherever that row went (the known trap of reordering a LazyColumn; the
 * libraries that reorder one, Reorderable among them, guard it the same way).
 */

/** Where a row lies in the list's window: its top and its height, in pixels. */
data class RowSpan(val index: Int, val top: Float, val size: Float)

/**
 * The row whose place a carried row ([carried]: where it is drawn now) takes: the one under
 * its middle. Null: it is over its own place still (or over nothing).
 */
fun passedRow(carried: RowSpan, others: List<RowSpan>): Int? {
    val middle = carried.top + carried.size / 2f
    return others.firstOrNull { it.index != carried.index && middle >= it.top && middle < it.top + it.size }?.index
}

/**
 * How fast the list scrolls under a row held at [top]..[bottom] (pixels a frame; less than
 * 0: up), in a window from [start] to [end]: nothing outside the [edge] at either end,
 * then faster the deeper it is held into it, at most [most].
 */
fun edgeSpeed(top: Float, bottom: Float, start: Float, end: Float, edge: Float, most: Float): Float {
    if (edge <= 0f) return 0f
    val intoTop = (start + edge - top).coerceIn(0f, edge)
    val intoFoot = (bottom - (end - edge)).coerceIn(0f, edge)
    return when {
        intoTop > 0f && intoTop >= intoFoot -> -most * intoTop / edge
        intoFoot > 0f -> most * intoFoot / edge
        else -> 0f
    }
}

/** [this] with the entry at [from] taken out and put at [to]. */
fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    if (from !in indices || to !in indices || from == to) this else toMutableList().apply { add(to, removeAt(from)) }

/** What the player is told when the row [key] is let go in [order]: from where it is in [queue] to its place in [order]; null when it did not move. */
fun dropMove(key: Long, order: List<QueueEntry>, queue: PlayQueue): Pair<Int, Int>? {
    val from = queue.entries.indexOfFirst { it.key == key }
    val to = order.indexOfFirst { it.key == key }.coerceAtMost(queue.entries.lastIndex)
    return if (from < 0 || to < 0 || from == to) null else from to to
}

@Stable
class QueueDrag(private val list: LazyListState) {
    /** The order shown while a row is carried, and after it is let go until the player's queue says the same. Null: the queue's own. */
    var order by mutableStateOf<List<QueueEntry>?>(null)
        private set

    /** The entry carried just now. */
    var carrying by mutableStateOf<Long?>(null)
        private set

    /** Where the carried row's top was in the window when it was taken up, and how far the finger has gone since. */
    private var startTop = 0f
    private var moved by mutableFloatStateOf(0f)

    private fun info(key: Long): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    /** Where the carried row is drawn now: its top in the window. */
    private val top get() = startTop + moved

    /** How far the row [key] is drawn from where the list lays it: the carried one follows the finger, the others lie where they are laid. */
    fun lift(key: Long): Float = if (key != carrying) 0f else info(key)?.let { top - it.offset } ?: 0f

    fun start(key: Long, shown: List<QueueEntry>) {
        val row = info(key) ?: return
        order = shown
        carrying = key
        startTop = row.offset.toFloat()
        moved = 0f
    }

    /** The finger moved [by] pixels; true when the row took a neighbour's place. */
    fun drag(by: Float): Boolean {
        val key = carrying ?: return false
        val row = info(key) ?: return false
        val window = list.layoutInfo
        // Never out of the list's window.
        moved = (moved + by).coerceIn(window.viewportStartOffset - startTop, window.viewportEndOffset - row.size - startTop)
        return pass()
    }

    /** Takes a neighbour's place when the carried row is over that neighbour's middle; true when it did. */
    fun pass(): Boolean {
        val key = carrying ?: return false
        val shown = order ?: return false
        val row = info(key) ?: return false
        // The list has not laid out the last change yet: its places are the old ones, and the row would be put back.
        if (!laidOut()) return false
        val rows = list.layoutInfo.visibleItemsInfo.map { RowSpan(it.index, it.offset.toFloat(), it.size.toFloat()) }
        val to = passedRow(RowSpan(row.index, top, row.size.toFloat()), rows) ?: return false
        order = shown.moved(row.index, to)
        keepFirstRowInView(row.index, to)
        return true
    }

    /** The last move is laid out: the list's places are the carried order's (until then they are the old ones). */
    fun laidOut(): Boolean {
        val key = carrying ?: return true
        val shown = order ?: return true
        val row = info(key) ?: return true
        return shown.indexOfFirst { it.key == key } == row.index
    }

    /** A move from or to the first row in view: the list stays where it is, instead of following that row. */
    private fun keepFirstRowInView(from: Int, to: Int) {
        val first = list.firstVisibleItemIndex
        if (from == first || to == first) list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
    }

    /**
     * The carried row went out of view all the same: a layout made between a move and the
     * new order's drawing (with the old order) spends the request to stay put
     * ([keepFirstRowInView]), and the list follows its old first row past the move. The list
     * is brought back to it, with it where the finger holds it. Its row is pinned while it
     * is carried (the page), so it is still there to come back to and the finger keeps it;
     * before, the list let go of it and the carry ended in the middle. True when it did.
     */
    /** How many times [recover] had to: a test of the page counts on none in a carry of its own. */
    var recoveries = 0
        private set

    fun recover(): Boolean {
        val key = carrying ?: return false
        val shown = order ?: return false
        if (info(key) != null) return false
        val at = shown.indexOfFirst { it.key == key }
        if (at < 0) return false
        list.requestScrollToItem(at, -(top - list.layoutInfo.viewportStartOffset).toInt().coerceAtLeast(0))
        recoveries++
        return true
    }

    /** How fast the list scrolls under the carried row (see [edgeSpeed]). */
    fun scrollSpeed(edge: Float, most: Float): Float {
        val key = carrying ?: return 0f
        val row = info(key) ?: return 0f
        val window = list.layoutInfo
        return edgeSpeed(top, top + row.size, window.viewportStartOffset.toFloat(), window.viewportEndOffset.toFloat(), edge, most)
    }

    /**
     * The row is let go: it settles into its place, and the player is told the one move
     * ([move]). The order stays shown until the player's queue says the same ([settled]),
     * so the rows do not go back for the moment the answer takes.
     */
    suspend fun drop(queue: () -> PlayQueue, move: (Int, Int) -> Unit) {
        val key = carrying ?: return
        info(key)?.let { row -> animate(moved, row.offset - startTop, animationSpec = tween(SETTLE_MS)) { v, _ -> moved = v } }
        carrying = null
        val shown = order ?: return
        val step = dropMove(key, shown, queue())
        if (step == null) order = null else move(step.first, step.second)
    }

    /** Taken from the finger without being let go (the page closed under it): nothing moves. */
    fun cancel() {
        carrying = null
        order = null
    }

    /** The player's queue is [queue] now: the page's own order goes once that says the same, or once nothing is carried and it has waited long enough ([giveUp]). */
    fun settled(queue: PlayQueue, giveUp: Boolean = false) {
        val shown = order ?: return
        if (carrying != null) return
        if (giveUp || shown.map { it.key } == queue.entries.map { it.key }) order = null
    }

    companion object {
        /** How long a row let go takes to settle into its place (the web's SLIDE_MS). */
        const val SETTLE_MS = 160
    }
}
