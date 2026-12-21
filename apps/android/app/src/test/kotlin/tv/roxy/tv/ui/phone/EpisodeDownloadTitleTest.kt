package tv.roxy.tv.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.api.Item

/**
 * An episode downloaded from its own page is filed under its series, never under itself
 * (filed under itself it was a show of its own on the Downloads page, and "Find more
 * episodes" asked the server for a series by an episode's id: "not found", Drew 2026-12-20).
 */
class EpisodeDownloadTitleTest {
    private val ep = Item(id = "e1", type = "episode", title = "Episode 1", seriesId = "konosuba", seriesTitle = "KONOSUBA", seasonAired = 2)

    @Test fun anEpisodeIsFiledUnderItsSeries() {
        assertEquals("konosuba", downloadTitle(ep, null).id)
        assertEquals("series", downloadTitle(ep, null).type)
        val series = Item(id = "konosuba", type = "series", title = "KONOSUBA", images = mapOf("poster" to "/p"))
        assertEquals("the series read by the page, pictures and all", series, downloadTitle(ep, series))
        assertEquals("Season 2", seasonName(ep))
        assertEquals("Specials", seasonName(ep.copy(seasonAired = 0)))
    }

    @Test fun aFilmIsItsOwnTitle() {
        val film = Item(id = "f", type = "movie", title = "Film")
        assertEquals(film, downloadTitle(film, null))
        assertEquals(null, seasonName(film))
    }
}
