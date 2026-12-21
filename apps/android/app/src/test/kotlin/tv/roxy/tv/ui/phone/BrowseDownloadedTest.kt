package tv.roxy.tv.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.api.Item

/**
 * Browse's "Downloaded" chip (offline audit OV-10: before leaving, the shows on the phone
 * could be seen only on the Downloads page): the titles with something on the phone, in
 * the order chosen, with the genres still narrowing them.
 */
class BrowseDownloadedTest {
    private val all = listOf(
        Item(id = "i1", type = "series", title = "Bocchi the Rock!", year = 2022, genres = listOf("Comedy", "Music")),
        Item(id = "i2", type = "series", title = "Frieren", year = 2023, genres = listOf("Fantasy")),
        Item(id = "i3", type = "movie", title = "Perfect Blue", year = 1997, genres = listOf("Thriller")),
    )

    @Test fun theDownloadedChipShowsWhatIsOnThePhone() {
        val here = setOf("i3", "i2")
        assertEquals(listOf("Frieren", "Perfect Blue"), browsePick(all, BROWSE_DOWNLOADED, emptySet(), "title", here).map { it.title })
        assertEquals(listOf("Frieren"), browsePick(all, BROWSE_DOWNLOADED, setOf("Fantasy"), "title", here).map { it.title })
        assertEquals("nothing on the phone: nothing", emptyList<String>(), browsePick(all, BROWSE_DOWNLOADED, emptySet(), "title").map { it.title })
        assertEquals("the other kinds are as they were", 3, browsePick(all, "all", emptySet(), "title", here).size)
    }
}
