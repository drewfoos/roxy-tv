package tv.roxy.tv.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.api.Item

/** Browse's grid: what a kind, a genre and a sort give (PhoneBrowse.kt: browsePick, browseGenres). */
class BrowsePickTest {
    private fun item(title: String, type: String, year: Int? = null, added: String? = null, rating: Double? = null, genres: List<String> = emptyList(), sort: String? = null) =
        Item(id = title, type = type, title = title, year = year, dateCreated = added, communityRating = rating, genres = genres, sortTitle = sort)

    private val all = listOf(
        item("The Wind Rises", "movie", 2013, "2026-01-03", 7.7, listOf("Drama"), sort = "wind rises"),
        item("Frieren", "series", 2023, "2026-03-01", 9.0, listOf("Fantasy", "Drama")),
        item("Bocchi the Rock!", "series", 2022, "2025-12-24", 9.2, listOf("Comedy", "Music")),
        item("Perfect Blue", "movie", 1997, null, null, listOf("Thriller")),
    )

    private fun titles(kind: String = "all", genres: Set<String> = emptySet(), sort: String = "added") = browsePick(all, kind, genres, sort).map { it.title }

    @Test fun theNewestFirstAtFirstTheUndatedLast() {
        assertEquals(listOf("Frieren", "The Wind Rises", "Bocchi the Rock!", "Perfect Blue"), titles())
    }

    @Test fun fromAAsTheServerSortsThem() {
        assertEquals("'The' set aside", listOf("Bocchi the Rock!", "Frieren", "Perfect Blue", "The Wind Rises"), titles(sort = "title"))
    }

    @Test fun byYearAndRatingTheHighestFirst() {
        assertEquals(listOf("Frieren", "Bocchi the Rock!", "The Wind Rises", "Perfect Blue"), titles(sort = "year"))
        assertEquals("the unrated last", listOf("Bocchi the Rock!", "Frieren", "The Wind Rises", "Perfect Blue"), titles(sort = "rating"))
        val tie = listOf(item("Beta", "movie", 2020), item("Alpha", "movie", 2020))
        assertEquals("a tie kept by title", listOf("Alpha", "Beta"), browsePick(tie, "all", emptySet(), "year").map { it.title })
    }

    @Test fun aKindAndTheGenresFilteredGoTogether() {
        assertEquals(listOf("Frieren", "Bocchi the Rock!"), titles(kind = "series"))
        assertEquals(listOf("The Wind Rises", "Perfect Blue"), titles(kind = "movies"))
        assertEquals(listOf("Frieren", "The Wind Rises"), titles(genres = setOf("Drama")))
        assertEquals(listOf("Frieren"), titles(kind = "series", genres = setOf("Drama")))
        assertEquals(emptyList<String>(), titles(kind = "movies", genres = setOf("Comedy")))
    }

    @Test fun moreGenresNarrowTheFilter() {
        assertEquals("a title with both", listOf("Frieren"), titles(genres = setOf("Drama", "Fantasy")))
        assertEquals(emptyList<String>(), titles(genres = setOf("Comedy", "Drama")))
    }

    @Test fun theGenresTheMostCommonFirst() {
        assertEquals(listOf("Drama", "Comedy", "Fantasy", "Music", "Thriller"), browseGenres(all))
    }
}
