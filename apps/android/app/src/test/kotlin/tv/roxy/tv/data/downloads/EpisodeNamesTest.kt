package tv.roxy.tv.data.downloads

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.UserData
import tv.roxy.tv.player.splitSubtitle
import tv.roxy.tv.ui.phone.playingName
import tv.roxy.tv.ui.tv.continueLabel
import tv.roxy.tv.ui.tv.continueRowLabel
import tv.roxy.tv.ui.tv.episodeShort

/** An episode outside its season's list says which season it is of: "E2" alone could be any season's. */
class EpisodeNamesTest {
    private fun ep(season: Int?, n: Int?, at: Long = 0) = Item(id = "e", type = "episode", title = "Its name", seasonAired = season, indexAired = n, userData = UserData(positionMs = at))

    @Test fun theSeasonStandsBesideTheNumberAlsoInTheFirst() {
        assertEquals("S1 E2", shortEpisode(ep(1, 2)))
        assertEquals("S3 E12", shortEpisode(ep(3, 12)))
        assertEquals("Special 4", shortEpisode(ep(0, 4)))
        assertEquals("no season known", "E120", shortEpisode(ep(null, 120)))
        assertEquals("", shortEpisode(Item(id = "m", type = "movie", title = "A film")))
    }

    @Test fun onThePlayersPage() {
        assertEquals("S1 E2 - Its name", playingName(ep(1, 2)))
        assertEquals("A film", playingName(Item(id = "m", type = "movie", title = "A film")))
        assertEquals("S1 E2", playingName(ep(1, 2).copy(title = "")))
    }

    @Test fun overTheVideo() {
        fun over(season: Int?, n: Int?) = splitSubtitle("The Show  ${ep(season, n).episodeCode}")
        assertEquals("The Show" to "S1 E2", over(1, 2))
        assertEquals("The Show" to "S12 E103", over(12, 103))
        assertEquals("The Show" to "Special 3", over(0, 3))
        assertEquals("The Show" to "E120", over(null, 120))
        assertEquals("a film's year", "2016" to null, splitSubtitle("2016"))
        assertEquals("a name that ends like one", "WALLE2" to null, splitSubtitle("WALLE2"))
    }

    @Test fun onTheTv() {
        assertEquals("CONTINUE: S1 E2", continueRowLabel(ep(1, 2, at = 5)))
        assertEquals("UP NEXT: S2 E1", continueRowLabel(ep(2, 1)))
        assertEquals("START WATCHING: S1 E1", continueLabel(ep(1, 1)))
        assertEquals("no number", "", episodeShort(ep(2, null)))
    }
}
