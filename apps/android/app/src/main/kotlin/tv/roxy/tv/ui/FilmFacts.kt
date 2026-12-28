package tv.roxy.tv.ui

import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.Item
import tv.roxy.tv.player.QualityOption

/*
 * What a film's page says about it, the same on the phone and the TV: its length, what
 * its picture is, how much is left, and the titles beside it.
 */

/** "2h 10m", "2h", "45m": a film's length as people say it; null when it is not known. */
fun filmLength(minutes: Long?): String? {
    val m = minutes?.takeIf { it > 0 } ?: return null
    return listOfNotNull((m / 60).takeIf { it > 0 }?.let { "${it}h" }, (m % 60).takeIf { it > 0 }?.let { "${it}m" }).joinToString(" ")
}

/** "1h 3m left" of a film begun and not finished; null of one that was not begun. */
fun filmLeft(film: Item): String? {
    val length = film.runtimeMs ?: film.primarySource?.durationMs ?: return null
    val at = film.userData?.positionMs ?: 0L
    if (at <= 0 || length <= 0) return null
    return filmLength((((length - at) + 30_000) / 60_000).coerceAtLeast(1)) + " left"
}

/** "4K", "1080p": the picture of the film's file; null until its file is known. */
fun filmPicture(film: Item): String? = QualityOption.resolutionLabel(QualityOption.classHeight(film.primarySource?.streams))

/** The year it came out in. */
fun filmYear(film: Item): String? = (film.year ?: film.premiered?.take(4)?.toIntOrNull())?.toString()

/** Play's words: a film begun goes on, one watched is watched again. */
fun filmPlayLabel(film: Item): String = when {
    (film.userData?.positionMs ?: 0L) > 0 -> "Resume"
    film.isWatched -> "Watch again"
    else -> "Play"
}

/** A title beside a film: one of the library's ([item]), or one a provider names ([found], which may be in the library too). */
class Alike(val item: Item? = null, val found: DiscoverItem? = null) {
    /** (A show and a film may carry the same number at the provider.) */
    val key: String get() = item?.id ?: "tmdb:${found?.type}:${found?.tmdbId}"
    /** The title in the library, if it is there: enough of it to open its page. */
    val here: Item? get() = item ?: found?.takeIf { it.inLibrary }?.let { Item(id = it.libraryItemId!!, type = if (it.isMovie) "movie" else "series", title = it.title) }
}

/** What the film belongs to first ([partOf]: its series), then what is like it, nothing twice. */
fun alikeOf(partOf: List<Item>, similar: List<DiscoverItem>): List<Alike> =
    (partOf.map { Alike(item = it) } + similar.filter { s -> partOf.none { it.id == s.libraryItemId } }.map { Alike(found = it) }).distinctBy { it.key }

/** An extra's kind in words ("Behind the scenes"), under its name. */
fun extraKind(extra: Item): String = when (extra.extraType) {
    "trailer" -> "Trailer"
    "featurette" -> "Featurette"
    "behindthescenes" -> "Behind the scenes"
    "deleted" -> "Deleted scene"
    "interview" -> "Interview"
    "scene" -> "Scene"
    "short" -> "Short"
    "clip" -> "Clip"
    "theme" -> "Theme"
    else -> "Extra"
}
