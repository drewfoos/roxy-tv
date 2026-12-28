package tv.roxy.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.UserData

/** What a film's page says of it, on the phone and the TV. */
class FilmFactsTest {
    private fun film(at: Long = 0, played: Boolean = false, length: Long? = 130 * 60_000L) =
        Item(id = "m", type = "movie", title = "Film", runtimeMs = length, userData = UserData(positionMs = at, played = played))

    @Test fun aLengthIsSaidAsPeopleSayIt() {
        assertEquals("2h 10m", filmLength(130))
        assertEquals("2h", filmLength(120))
        assertEquals("45m", filmLength(45))
        assertNull(filmLength(0))
        assertNull(filmLength(null))
    }

    @Test fun whatIsLeftIsSaidOfAFilmBegunAlone() {
        assertNull(filmLeft(film()))
        assertEquals("1h 3m left", filmLeft(film(at = 67 * 60_000L)))
        assertEquals("the last seconds are not \"0m\"", "1m left", filmLeft(film(at = 130 * 60_000L - 2_000)))
        assertNull("its length is not known", filmLeft(film(at = 60_000, length = null)))
    }

    @Test fun playSaysWhatItDoes() {
        assertEquals("Play", filmPlayLabel(film()))
        assertEquals("Resume", filmPlayLabel(film(at = 60_000)))
        assertEquals("Watch again", filmPlayLabel(film(played = true)))
        assertEquals("a rewatch under way goes on", "Resume", filmPlayLabel(film(at = 60_000, played = true)))
    }

    @Test fun whatTheFilmBelongsToComesFirstAndNothingTwice() {
        val show = Item(id = "s1", type = "series", title = "The show")
        val similar = listOf(
            DiscoverItem(tmdbId = 1, type = "tv", title = "The show", libraryItemId = "s1"),
            DiscoverItem(tmdbId = 2, type = "movie", title = "Another"),
            DiscoverItem(tmdbId = 2, type = "tv", title = "A show of the same number"),
            DiscoverItem(tmdbId = 2, type = "movie", title = "Another, named twice"),
        )
        assertEquals(listOf("s1", "tmdb:movie:2", "tmdb:tv:2"), alikeOf(listOf(show), similar).map { it.key })
        assertEquals(listOf("tmdb:tv:1", "tmdb:movie:2", "tmdb:tv:2"), alikeOf(emptyList(), similar).map { it.key })
    }

    @Test fun anExtraSaysItsKind() {
        assertEquals("Behind the scenes", extraKind(Item(id = "x", type = "extra", title = "X", extraType = "behindthescenes")))
        assertEquals("a kind this app does not know", "Extra", extraKind(Item(id = "x", type = "extra", title = "X", extraType = "vlog")))
    }
}
