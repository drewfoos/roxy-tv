package tv.roxy.tv.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.UserData
import tv.roxy.tv.ui.detail.SeriesUiState

/**
 * A title page opened from a card shows its header at once and reads the rest. What is not
 * read yet is a placeholder, never words that change a moment later: the series page said
 * "Episodes" and then "Season 1", "Play" and then "Start watching S01E01", and the film
 * page's tabs moved along as its relations and extras were read.
 */
class TitlePageLoadingTest {
    private val show = Item(id = "show", type = "series", title = "Show")
    private val s1 = Item(id = "s1", type = "season", title = "", indexAired = 1)
    private val e1 = Item(id = "e1", type = "episode", title = "One", parentId = "s1", indexAired = 1)

    /** As the page opens: the header from the card, everything else on its way. */
    private val opening = SeriesUiState(series = show, episodesLoading = true)

    @Test fun theSeasonNameIsNotGuessedWhileTheListIsRead() {
        assertNull(seriesSeasonLabel(opening, selectedExtra = null))
        assertEquals("Season 1", seriesSeasonLabel(opening.copy(loading = false, seasons = listOf(s1)), null))
        // A show without season folders: said once that is known.
        assertEquals("Episodes", seriesSeasonLabel(opening.copy(loading = false), null))
    }

    @Test fun downloadAllHoldsItsPlaceUntilTheEpisodesAreIn() {
        assertTrue(downloadAllPending(opening, null))
        assertTrue(downloadAllPending(opening.copy(loading = false, seasons = listOf(s1)), null))
        assertFalse(downloadAllPending(opening.copy(loading = false, seasons = listOf(s1), episodes = listOf(e1), episodesLoading = false), null))
        // Nothing to wait for: a season the library lacks, a list that failed, an empty season.
        assertFalse(downloadAllPending(opening, selectedExtra = 2))
        assertFalse(downloadAllPending(opening.copy(loading = false, episodesLoading = false, episodesError = "no"), null))
        assertFalse(downloadAllPending(opening.copy(loading = false, seasons = listOf(s1), episodesLoading = false), null))
    }

    @Test fun playHasNoWordsUntilTheyAreFinal() {
        assertNull(seriesPlayLabel(opening, next = null))
        // The episodes of the first season are in but the server has not said what comes
        // next: the season's first episode is not announced, then replaced.
        assertNull(seriesPlayLabel(opening.copy(loading = false, seasons = listOf(s1), episodes = listOf(e1)), next = e1))
        val known = opening.copy(loading = false, seasons = listOf(s1), upNext = e1, upNextKnown = true)
        assertEquals("Start watching ${e1.episodeCode}", seriesPlayLabel(known, e1))
        val started = e1.copy(userData = UserData(positionMs = 5_000))
        assertEquals("Resume ${e1.episodeCode}", seriesPlayLabel(known, started))
    }

    @Test fun playSaysSoWhenNothingIsComing() {
        // The page read failed, or the show has nothing on disk: said, not waited for.
        assertEquals("Nothing to play yet", seriesPlayLabel(opening.copy(loading = false, episodesLoading = false), null))
        // /next never answered but the list is in: the list's own pick.
        assertEquals("Start watching ${e1.episodeCode}", seriesPlayLabel(opening.copy(loading = false, episodesLoading = false, episodes = listOf(e1)), e1))
    }

    @Test fun theFilmPagesTabsDoNotDependOnWhatIsReadLater() {
        // What is known later (the extras) comes last; what the film belongs to is no tab at all.
        val before = filmTabs(extras = false)
        val after = filmTabs(extras = true)
        assertEquals(listOf("More like this"), before)
        assertEquals("a tab there already moved", before, after.take(before.size))
    }

    @Test fun aTitleOpenedByNameAloneHoldsItsLinesPlaces() {
        val bare = Item(id = "x", type = "series", title = "Show")
        assertTrue(titleInfoPending(bare, pending = true))
        assertFalse(titleInfoPending(bare, pending = false)) // read: it simply has none of them
        assertFalse(titleInfoPending(bare.copy(overview = "A show."), pending = true)) // the card had them
        assertFalse(titleInfoPending(bare.copy(genres = listOf("Comedy")), pending = true))
    }

    @Test fun aPageRemembersWhatItReadLastTime() {
        val memory = tv.roxy.tv.ui.detail.PageMemory<Int>(keep = 2)
        assertNull(memory.get("a"))
        memory.put("a", 1); memory.put("b", 2)
        assertEquals(1, memory.get("a")) // read again: the most recent now
        memory.put("c", 3) // the oldest ("b") goes
        assertNull(memory.get("b"))
        assertEquals(1, memory.get("a"))
        assertEquals(3, memory.get("c"))
    }
}
