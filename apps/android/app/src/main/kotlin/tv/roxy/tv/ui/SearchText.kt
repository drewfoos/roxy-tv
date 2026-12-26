package tv.roxy.tv.ui

import java.text.Normalizer

private val marks = Regex("\\p{M}+")
private val spaces = Regex("\\s+")

/**
 * Text as the library search compares it: lower case with the accents off, so "pokemon"
 * finds "Pokémon" (a TV's on-screen keyboard has no é). Full-width letters fold to plain
 * ones too (NFKD).
 */
internal fun searchFold(s: String): String = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKD), "").lowercase()

/**
 * True when a title or one of its genres has every word of the query, in any order
 * ("saga vinland"), compared with [searchFold]. A blank query matches nothing here: the
 * caller decides what an empty search shows. (What a search shows until the server's own
 * has answered, which also knows other names, people and misspelled words: LibrarySearch.)
 */
internal fun matchesSearch(query: String, title: String, genres: List<String> = emptyList()): Boolean {
    val words = searchFold(query).split(spaces).filter { it.isNotEmpty() }
    if (words.isEmpty()) return false
    val name = searchFold(title)
    val kinds = genres.map(::searchFold)
    return words.all { w -> name.contains(w) || kinds.any { it.contains(w) } }
}
