package tv.roxy.tv.manga

import tv.roxy.tv.api.serverWidth
import kotlin.math.roundToInt

/** Under this a page comes at the width it is drawn at: at 12 Mbit/s one of 900 KB takes 0.6 s. */
const val SLOW_MBIT = 12.0

/** Smaller answers say more of the way there and back than of the line. */
private const val LEAST_BYTES = 60_000L

/** How many of the last are looked at. */
private const val LOOKED_AT = 8

/** The widest copy the server makes of a page. */
private const val WIDEST = 1920

/**
 * How fast manga's pages come: what the last ones weigh, by the time in which any of them
 * was coming (several come side by side). Null until there is something to go by.
 * [saving]: the phone is told to save data on the network it is on, which counts as slow.
 */
class Line(private val saving: () -> Boolean = { false }) {
    private class One(val from: Long, val to: Long, val bytes: Long)
    private val last = ArrayDeque<One>()

    /** A page of [bytes] came between [from] and [to] (milliseconds of one clock). */
    @Synchronized fun add(from: Long, to: Long, bytes: Long) {
        if (bytes < LEAST_BYTES || to < from) return
        last.addLast(One(from, to, bytes))
        if (last.size > LOOKED_AT) last.removeFirst()
    }

    @Synchronized fun mbit(): Double? {
        if (last.isEmpty()) return null
        var bytes = 0L
        var ms = 0L
        var end = Long.MIN_VALUE
        for (one in last.sortedBy { it.from }) {
            bytes += one.bytes
            ms += maxOf(0L, one.to - maxOf(one.from, end))
            end = maxOf(end, one.to)
        }
        return if (ms > 0) bytes * 8.0 / ms / 1000 else Double.POSITIVE_INFINITY
    }

    fun slow(): Boolean = saving() || (mbit() ?: return false) < SLOW_MBIT
}

/** The width to ask for a page at that is drawn [px] pixels wide and has [has] in its file; 0: as it is. */
fun copyFor(px: Float, has: Int): Int {
    val w = serverWidth(maxOf(1, px.roundToInt()))
    return if (w <= WIDEST && w < has * 0.85f) w else 0
}
