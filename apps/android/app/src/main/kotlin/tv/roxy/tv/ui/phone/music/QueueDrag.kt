package tv.roxy.tv.ui.phone.music

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.QueueEntry

/*
 * A row of the queue carried by its handle: the web's rule (apps/web/src/music/Reorder.tsx).
 * The list is not touched while a row is carried: the row goes with the finger, the rows
 * between where it was and where it would land step aside into the room it left, and the
 * player is told one move, where it is let go.
 *
 * The phone moved the rows in the list itself at first, as the row passed them. A lazy
 * list keeps its first row in view by that row's key, so a move into or out of the first
 * row in view sent the whole list after that row unless it was told to stay, and the
 * telling did not always hold: on the phone, a song carried up quickly vanished for a
 * frame and the rows under it jumped (2026-12-15). Nothing moves in the list now until the
 * player answers, and that one change is made with the list told to stay where it is.
 *
 * The carried row is drawn apart, over the list, where the finger holds it ([top]): its
 * own place in the list may scroll out of view while the list scrolls under it.
 */

/** Where a row lies in the list's window: its top and its height, in pixels. */
data class RowSpan(val index: Int, val top: Float, val size: Float)

/** The place under [middle] (a carried row's middle): the index of the row whose place holds it; null over nothing. */
fun slotUnder(middle: Float, rows: List<RowSpan>): Int? = rows.firstOrNull { middle >= it.top && middle < it.top + it.size }?.index

/**
 * How far the row at [index] is drawn from its place while the row at [from] is carried
 * to [over]: the rows between step aside by a row's height ([size]) into the room it left.
 */
fun stepAside(index: Int, from: Int, over: Int, size: Float): Float = when {
    index == from -> 0f
    from < over && index in (from + 1)..over -> -size
    over < from && index in over until from -> size
    else -> 0f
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

@Stable
class QueueDrag(private val list: LazyListState) {
    /** The entry carried, from its taking up until the player's queue has its move (or the move is given up). */
    var key by mutableStateOf<Long?>(null)
        private set

    /** The finger still holds it. */
    var holding by mutableStateOf(false)
        private set

    /** The queue's entries as they stood when it was taken up: the rows step aside only while the queue is still that one. */
    var base by mutableStateOf<List<QueueEntry>?>(null)
        private set

    /** Its place when it was taken up, and the place it would land: the one under its middle. */
    var from by mutableIntStateOf(-1)
        private set
    var over by mutableIntStateOf(-1)
        private set

    private var startTop = 0f
    private var size = 0f
    private var moved by mutableFloatStateOf(0f)

    /** Where the carried row is drawn: its top in the list's window. */
    val top: Float get() = startTop + moved

    /** The rows step aside for a carried row in the queue [entries]: the one it was taken up from. */
    fun stepping(entries: List<QueueEntry>): Boolean = base != null && base === entries

    /** How far the row at [index] is drawn from its place, in the queue [entries]. */
    fun shift(index: Int, entries: List<QueueEntry>): Float = if (stepping(entries)) stepAside(index, from, over, size) else 0f

    fun start(key: Long, entries: List<QueueEntry>) {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        this.key = key
        holding = true
        base = entries
        from = row.index
        over = row.index
        startTop = row.offset.toFloat()
        size = row.size.toFloat()
        moved = 0f
    }

    /** The finger moved [by] pixels; true when the place it would land is another. */
    fun drag(by: Float): Boolean {
        if (!holding) return false
        val window = list.layoutInfo
        // Never out of the list's window.
        moved = (moved + by).coerceIn(window.viewportStartOffset - startTop, window.viewportEndOffset - size - startTop)
        return aim()
    }

    /** Looks which place is under the carried row (the finger moved, or the list under it); true when it is another. */
    fun aim(): Boolean {
        if (!holding) return false
        val rows = list.layoutInfo.visibleItemsInfo.map { RowSpan(it.index, it.offset.toFloat(), it.size.toFloat()) }
        val at = slotUnder(top + size / 2f, rows) ?: return false
        if (at == over) return false
        over = at
        return true
    }

    /** How fast the list scrolls under the carried row (see [edgeSpeed]). */
    fun scrollSpeed(edge: Float, most: Float): Float {
        if (!holding) return 0f
        val window = list.layoutInfo
        return edgeSpeed(top, top + size, window.viewportStartOffset.toFloat(), window.viewportEndOffset.toFloat(), edge, most)
    }

    /**
     * The row is let go: it settles onto the place it lands on, and the player is told the
     * one move ([move]). The rows stay stepped aside until the player's queue has it
     * ([landed]). Nothing is told when it lands where it was, or when the queue changed under it.
     */
    suspend fun drop(queue: () -> PlayQueue, move: (Int, Int) -> Unit) {
        if (!holding) return
        // Where it lands is decided as it is let go: while it settled, the list near its ends went on scrolling
        // under it and moved the place it would land, and it was put a row or two from where it was let go.
        holding = false
        // The place it lands in, half under the head or past the foot (let go while the list scrolled under it), is
        // brought whole into view first: it landed half hidden there, and stayed so ("dropped weird", on the phone).
        list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == over }?.let { landing ->
            val window = list.layoutInfo
            val under = landing.offset - window.viewportStartOffset
            val past = landing.offset + landing.size - (window.viewportEndOffset - window.afterContentPadding)
            val by = if (under < 0) under.toFloat() else if (past > 0) past.toFloat() else 0f
            if (by != 0f) list.animateScrollBy(by, tween(SETTLE_MS))
        }
        list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == over }?.let { landing ->
            animate(moved, landing.offset - startTop, animationSpec = tween(SETTLE_MS)) { v, _ -> moved = v }
        }
        val entries = queue().entries
        if (from == over || base !== entries) end() else move(from, over)
    }

    /** Taken from the finger without being let go (the page closed under it): nothing moves. */
    fun cancel() = end()

    /**
     * The queue is [entries] now. When it is no longer the one the row was taken up from
     * (the player's answer to the move, or a change of another kind), the carry is over:
     * the list is told to stay where it is for the change, so every row stays where it was
     * drawn (the rows that stepped aside are in those places now). [giveUp]: the player
     * did not answer for long enough, and the rows go back.
     */
    fun landed(entries: List<QueueEntry>, giveUp: Boolean = false) {
        if (key == null || holding) return
        if (giveUp) { end(); return }
        if (base === entries) return
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        end()
    }

    private fun end() {
        key = null
        holding = false
        base = null
        from = -1
        over = -1
        moved = 0f
    }

    companion object {
        /** How long a row let go takes to settle into its place (the web's SLIDE_MS). */
        const val SETTLE_MS = 160
    }
}
