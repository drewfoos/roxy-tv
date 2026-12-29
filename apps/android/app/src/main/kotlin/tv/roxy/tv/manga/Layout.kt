package tv.roxy.tv.manga

import tv.roxy.tv.api.MangaChapter
import tv.roxy.tv.api.MangaChoices
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.api.PageSize

// How a volume lies open. The web reads by the same rules (apps/web/src/manga/layout.ts,
// with the same cases in its tests): a change here is made there too.

/**
 * The pages shown together, in reading order. One by one, or as the book lies open: the
 * cover alone, a wide page alone (it is a whole opening), and the rest in twos.
 *
 * Which page of a pair comes first is not said anywhere, but a wide page gives it away:
 * the pages before it must come out even, since it starts on a fresh opening. So the page
 * after the cover stands alone when the count up to the first wide page is odd. [shifted]
 * is the reader's own word that this came out wrong.
 */
fun openings(pages: List<PageSize>, double: Boolean, shifted: Boolean = false): List<List<Int>> {
    if (!double) return pages.indices.map { listOf(it) }
    val out = ArrayList<List<Int>>()
    var i = 0
    if (pages.isNotEmpty() && !pages[0].wide) {
        out += listOf(0)
        i = 1
        val wide = pages.indices.firstOrNull { it > 0 && pages[it].wide } ?: -1
        val odd = wide > 0 && (wide - 1) % 2 == 1
        if (odd != shifted && i < pages.size && !pages[i].wide) out += listOf(i++)
    }
    while (i < pages.size) {
        if (pages[i].wide || i + 1 >= pages.size || pages[i + 1].wide) out += listOf(i++)
        else { out += listOf(i, i + 1); i += 2 }
    }
    return out
}

/** Which opening [page] is in. */
fun openingOf(all: List<List<Int>>, page: Int): Int =
    all.indexOfFirst { page in it }.takeIf { it >= 0 } ?: page.coerceIn(0, maxOf(0, all.size - 1))

/** The page that says how far one is with an opening on screen: its last. */
fun lastOf(opening: List<Int>?): Int = opening?.lastOrNull() ?: 0

/** Two pages side by side want a window wider than it is tall. In dp. */
fun holdsTwo(width: Float, height: Float): Boolean = width >= 700 && width > height * 1.1f

enum class ReadMode(val key: String) { Single("single"), Double("double"), Strip("strip") }

/**
 * How a volume is shown: as the profile chose for the series, else a strip as a strip and
 * a book as two pages where the window holds them. Two pages chosen on a window that is
 * taller than wide are shown one at a time until it is turned.
 */
fun modeOf(choices: MangaChoices, strip: Boolean, width: Float, height: Float): ReadMode {
    val mode = ReadMode.entries.find { it.key == choices.mode } ?: if (strip) ReadMode.Strip else ReadMode.Double
    return if (mode == ReadMode.Double && !holdsTwo(width, height)) ReadMode.Single else mode
}

/** Right to left unless the series is read the other way. */
fun rightToLeft(choices: MangaChoices): Boolean = choices.direction != "ltr"

/** Where a volume is opened: where it was left, or its start when it was read to the end. */
fun startPage(v: MangaVolume): Int {
    val p = v.progress ?: return 0
    return if (p.page >= v.pages - 1) 0 else maxOf(0, p.page)
}

/** The chapter [page] is in. */
fun chapterAt(chapters: List<MangaChapter>, page: Int): MangaChapter? = chapters.lastOrNull { it.page <= page }

/**
 * The pages to have ready, most wanted first: what is on screen, the next opening, the
 * one before, then some way ahead.
 */
fun wanted(all: List<List<Int>>, at: Int, ahead: Int): List<Int> =
    (listOf(at, at + 1, at - 1) + (2..ahead).map { at + it }).flatMap { all.getOrNull(it).orEmpty() }

/** "12 / 180", "12–13 / 180". */
fun pageWords(opening: List<Int>?, of: Int): String {
    if (opening.isNullOrEmpty()) return ""
    val first = opening.first() + 1
    val last = opening.last() + 1
    return (if (first == last) "$first" else "$first–$last") + " / $of"
}

/** A number as it is said: 97, or 97.5. */
internal fun number(n: Double): String = if (n == Math.rint(n)) n.toLong().toString() else n.toString()

/** A volume's second line: how far one is, which chapters it holds, or how many pages. */
fun volumeFacts(v: MangaVolume): String {
    val p = v.progress
    return when {
        p != null && !p.finished && p.page > 0 -> "Page ${p.page + 1} of ${v.pages}"
        v.chapterFrom != null && v.chapterTo != null ->
            if (v.chapterFrom == v.chapterTo) "Ch. ${number(v.chapterFrom)}" else "Ch. ${number(v.chapterFrom)}–${number(v.chapterTo)}"
        else -> if (v.pages == 1) "1 page" else "${v.pages} pages"
    }
}

/** How far into it one is, from 0 to 1; null when there is no bar to draw. */
fun volumeFraction(v: MangaVolume): Float? {
    val p = v.progress ?: return null
    if (p.finished || p.page <= 0 || v.pages <= 0) return null
    return minOf(1f, (p.page + 1f) / v.pages)
}
