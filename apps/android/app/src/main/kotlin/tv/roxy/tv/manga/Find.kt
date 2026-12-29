package tv.roxy.tv.manga

import tv.roxy.tv.api.ContinueReading
import tv.roxy.tv.api.MangaEdition
import tv.roxy.tv.api.MangaHome
import tv.roxy.tv.api.MangaSeries
import tv.roxy.tv.api.MangaSeriesPage
import tv.roxy.tv.api.MangaVolume
import java.text.Normalizer

// What the manga pages show of what the server said, by the web's rules (pages/Manga.tsx,
// pages/MangaSeries.tsx).

/** The orders of the library: what is kept (MangaLook.sort), and its words. */
val MANGA_SORTS = listOf("title" to "A–Z", "read" to "Last read", "added" to "Newest here", "score" to "Best rated", "year" to "Year")

/** (Comes by title: what is equal stays so.) */
fun sorted(all: List<MangaSeries>, by: String): List<MangaSeries> = when (by) {
    "read" -> all.sortedByDescending { it.readAt.orEmpty() }
    "added" -> all.sortedByDescending { it.addedAt }
    "score" -> all.sortedByDescending { it.score ?: 0.0 }
    "year" -> all.sortedByDescending { it.year ?: 0 }
    else -> all
}

private val MARKS = Regex("\\p{Mn}+")
private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

/** Every word typed is in the title, its other title, an author's name or a genre. */
fun found(all: List<MangaSeries>, typed: String): List<MangaSeries> {
    val words = plain(typed).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return all
    return all.filter { s ->
        val text = plain((listOf(s.title, s.otherTitle.orEmpty()) + s.authors.map { it.name } + s.genres).joinToString(" "))
        words.all { it in text }
    }
}

/** What the page opens with: what is being read, else the best of the library to begin. */
class Featured(val series: MangaSeries, val entry: ContinueReading?)

fun featured(home: MangaHome): Featured? {
    home.`continue`.firstOrNull()?.let { return Featured(it.series, it) }
    return (sorted(home.series.filter { it.banner != null }, "score").firstOrNull() ?: home.series.firstOrNull())?.let { Featured(it, null) }
}

/** The edition a series opens on: the one chosen, else the one being read, else the main one. */
fun openEdition(page: MangaSeriesPage): MangaEdition? {
    val list = page.editions.filter { it.kind != "extra" }.ifEmpty { page.editions }
    return list.find { it.id == page.choices.editionId } ?: list.find { it.id == page.`continue`?.volume?.editionId } ?: list.firstOrNull()
}

/** What the big button does: goes on, begins, or begins again once all of it is read. */
data class ReadNext(val volume: MangaVolume, val label: String)

fun readNext(page: MangaSeriesPage, edition: MangaEdition?): ReadNext? {
    val on = page.`continue`
    // Only within the edition that is open: the button beside another edition's volumes is about those.
    if (on != null && (edition == null || on.volume.editionId == edition.id))
        return ReadNext(on.volume, if (on.next || startPage(on.volume) == 0) "Read ${on.volume.name}" else "Continue ${on.volume.name}")
    val volumes = edition?.volumes.orEmpty()
    val first = volumes.find { it.progress?.finished != true }
    if (first != null) return ReadNext(first, if (first === volumes[0]) "Start reading" else "Read ${first.name}")
    return volumes.firstOrNull()?.let { ReadNext(it, "Read it again") }
}

internal fun plural(n: Int, one: String): String = if (n == 1) "1 $one" else "$n ${one}s"

/** The line under a series: how much of it is read, else its year and size. */
fun seriesFacts(s: MangaSeries): String = when {
    s.volumes > 0 && s.read >= s.volumes -> "All read"
    s.read > 0 -> "${s.read} of ${plural(s.volumes, "volume")} read"
    else -> listOfNotNull(s.year?.toString(), plural(s.volumes, "volume")).joinToString(" · ")
}

/** A volume's name with its title when it has one of its own. */
fun fullName(v: MangaVolume): String = if (!v.title.isNullOrBlank() && v.title != v.name) "${v.name}: ${v.title}" else v.name
