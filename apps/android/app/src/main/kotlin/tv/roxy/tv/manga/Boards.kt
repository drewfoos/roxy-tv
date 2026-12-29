package tv.roxy.tv.manga

import tv.roxy.tv.api.MangaApi
import tv.roxy.tv.api.MangaVolume
import kotlin.math.ceil
import kotlin.math.roundToInt

// Books on boards: how thick each is and which board it stands on. The web's boards.ts,
// with its cases; the numbers are dp here and CSS pixels there.

/** Books standing together: a series, or an edition of one. */
data class Run(
    val key: String,
    val volumes: List<MangaVolume>,
    /** The name on its plate; null: none. */
    val title: String? = null,
    /** The sheets with the volumes' backs, in the order of [of]. */
    val backs: List<String> = emptyList(),
    /** The volumes in the sheets' order. */
    val of: List<MangaVolume> = volumes,
)

/** Where a book's back is: on which sheet, and which cell from its left. */
data class Back(val sheet: String, val cell: Int)

fun backsOf(run: Run): Map<String, Back> = buildMap {
    run.of.forEachIndexed { i, v ->
        val sheet = run.backs.getOrNull(i / MangaApi.BACKS_A_SHEET)
        if (sheet != null && v.cover != null) put(v.id, Back(sheet, i % MangaApi.BACKS_A_SHEET))
    }
}

/** How wide a series' plate is under its books, about; the longest names are cut. [words]: how much larger than usual its words are. */
fun plateWidth(title: String?, words: Float = 1f): Int = if (title.isNullOrEmpty()) 0 else minOf(190, ceil(18 + title.length * 6.7 * words).toInt())

/** How thick a book of [pages] is on a shelf [height] high: a thin one is still wide enough to read. */
fun thickness(pages: Int, height: Int): Int = ((14 + pages * 0.1).coerceIn(24.0, 58.0) * (height / 240.0)).roundToInt()

/** The part of a run that stands on one board. [wide]: the room it takes, its books or its name, whichever is wider. */
data class Part(val run: Run, val books: List<MangaVolume>, val wide: Int)

/**
 * Which books stand on which board. Room is kept on each for one book pulled out and
 * turned to its cover ([open]): the others move aside and none falls to the next board. A
 * series has the room its name needs: beside a single thin book it ran into the next one's.
 */
fun boards(runs: List<Run>, room: Int, height: Int, open: Int, gap: Int, between: Int, words: Float = 1f): List<List<Part>> {
    class Standing(val run: Run) { val books = ArrayList<MangaVolume>(); var wide = 0 }
    val out = ArrayList<ArrayList<Standing>>()
    var used = 0 // by the runs that stand on the last board, the last one's name included
    val most = maxOf(room - open, 60)
    for (run in runs) {
        var part: Standing? = null
        var start = 0 // where the part begins on its board
        var books = 0 // how wide its books are
        val plate = minOf(plateWidth(run.title, words), most)
        for (v in run.volumes) {
            val w = thickness(v.pages, height) + gap
            if (part == null || start + books + w > most) {
                val from = if (part == null && !out.lastOrNull().isNullOrEmpty()) used + between else 0
                if (out.isEmpty() || part != null || from + maxOf(w, plate) > most) {
                    out += ArrayList<Standing>()
                    start = 0
                } else start = from
                books = 0
                part = Standing(run).also { out.last() += it }
            }
            part.books += v
            books += w
            part.wide = maxOf(books - gap, plate)
            used = start + maxOf(books, plate)
        }
    }
    return out.map { board -> board.map { Part(it.run, it.books, it.wide) } }
}
