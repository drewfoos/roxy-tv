package tv.roxy.tv.manga

import tv.roxy.tv.api.PageSize
import kotlin.math.abs

/** The shape of a page nobody has measured: about a book's. */
private const val PAGE_RATIO = 0.7f

private fun ratio(p: PageSize?): Float = if (p != null && p.known) p.w.toFloat() / p.h else PAGE_RATIO

/** How large a page is drawn, in pixels. */
data class Drawn(val w: Float, val h: Float)

/**
 * How large the pages of an opening are drawn in a window: whole, as large as they fit
 * and side by side at one height; or ([whole] false) together as wide as the window, however far down
 * they go.
 */
fun fit(opening: List<PageSize?>, width: Float, height: Float, whole: Boolean): List<Drawn> {
    val ratios = opening.map(::ratio)
    val across = width / ratios.sum()
    val h = if (whole) minOf(height, across) else across
    return ratios.map { Drawn(it * h, h) }
}

/** How high a strip's page is, drawn [width] wide. */
fun stripHeight(p: PageSize?, width: Float): Float = width / ratio(p)

/** Where a strip is read, as a part of the window's height from its top. */
const val READING_LINE = 0.4f

/**
 * Where a strip's list stands with the top of [page] on the reading line: its first item
 * in view and how far that is scrolled. The strip's own start for its first page.
 */
fun stripStart(heights: List<Float>, page: Int, line: Float): Pair<Int, Int> {
    var top = heights.take(page).sum() - line
    if (page <= 0 || top <= 0) return 0 to 0
    heights.forEachIndexed { i, h -> if (top < h) return i to top.toInt() else top -= h }
    return maxOf(0, heights.size - 1) to 0
}

enum class Zone { Back, Middle, On }

/** What a tap at [x] of a page asks for: a turn at its sides, the controls in its middle. [rtl]: on is to the left. */
fun zoneOf(x: Float, width: Float, rtl: Boolean): Zone {
    val from = x / width - 0.5f
    return when {
        abs(from) <= 0.18f -> Zone.Middle
        (from < 0) == rtl -> Zone.On
        else -> Zone.Back
    }
}

const val ZOOM_MOST = 5f
const val ZOOM_TAP = 2.2f

/**
 * Where a page of [w] x [h] lies in a window, looked at [scale] times as large and moved
 * by [x], [y] from its middle: never further than its own edges.
 */
data class View(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

fun roomX(w: Float, width: Float, scale: Float): Float = maxOf(0f, (w * scale - width) / 2)

fun held(v: View, w: Float, h: Float, width: Float, height: Float): View {
    val scale = v.scale.coerceIn(1f, ZOOM_MOST)
    val rx = roomX(w, width, scale)
    val ry = roomX(h, height, scale)
    return View(scale, v.x.coerceIn(-rx, rx), v.y.coerceIn(-ry, ry))
}

/** [v] made [by] times as large about a point ([px], [py] from the window's middle), which stays where it is. */
fun zoomed(v: View, by: Float, px: Float, py: Float): View {
    val scale = (v.scale * by).coerceIn(1f, ZOOM_MOST)
    val real = scale / v.scale
    return View(scale, px - (px - v.x) * real, py - (py - v.y) * real)
}
