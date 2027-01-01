package tv.roxy.tv.ui.phone.manga

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.manga.MangaLook

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h1400dp-port-xhdpi")
class MangaHomeTest : MangaPages() {
    private val opened = ArrayList<String>()
    private fun home(asked: String? = null) {
        show { MangaHomePage(80.dp, asked, {}, { opened += "series " + it.id }, { opened += "read $it" }) }
    }

    @Test fun theWholeCardLeadsToTheSeriesAndItsButtonToTheBook() {
        home(); until("the card") { has("manga-hero") }
        tap("manga-hero", x = 0.95f, y = 0.2f)
        tap("manga-hero", x = 0.15f, y = 0.8f)
        assertEquals(listOf("series s1", "series s1"), opened)
        compose.onNodeWithTag("manga-hero-read").performClick()
        assertEquals("the book, and not the series too", listOf("series s1", "series s1", "read v2"), opened)
        assertTrue("where one is", reads("Page\u00A05\u00A0of\u00A012"))
        press("manga-continue-s2")
        assertEquals("read w1", opened.last())
    }

    @Test fun theLibraryIsLookedThroughAsOneTypes() {
        runBlocking { app.prefs.setMangaLook(MangaLook(shelf = false)) }
        home(); until("the library") { has("manga-series-s3") }
        assertTrue(reads("All manga"))
        compose.onNodeWithTag("manga-search").performTextInput("zeb")
        until("what was found") { !has("manga-hero") && has("manga-series-s3") && !has("manga-series-s1") }
        compose.onNodeWithTag("manga-search").performTextInput("qqq")
        until("that nothing was") { !has("manga-series-s3") && reads("zebqqq") }
        press("manga-search-clear")
        until("all of it again") { has("manga-hero") && has("manga-series-s3") }
    }

    @Test fun aGenrePressedOnAPageIsLookedFor() {
        home(asked = "drama"); until("the genre's series") { has("manga-search") && !has("manga-hero") && reads("Kite Club") }
    }

    @Test fun theShelfOrCoversAsChosenAndKept() {
        home(); until("the shelf") { has("manga-book-v1") }
        press("manga-as-covers")
        until("the covers") { has("manga-series-s1") && !has("manga-book-v1") }
        assertFalse("kept for the next time", app.prefs.mangaLook.value.shelf)
    }

    @Test fun aBookIsPulledOutFirstAndOpenedByTheSecondPress() {
        home(); until("the shelf") { has("manga-book-v3") }
        press("manga-book-v3")
        until("the book's own words") { has("manga-tip") }
        assertEquals("nothing opened yet", emptyList<String>(), opened)
        press("manga-book-v3")
        assertEquals(listOf("read v3"), opened)
        press("manga-plate-s1")
        assertEquals("series s1", opened.last())
    }

    @Test fun anEmptyLibrarySaysSo() {
        says = { if (it.path == "/v1/manga") """{"series":[]}""" else null }
        home(); until("the empty page") { has("manga-empty") }
    }

    @Test fun aFailureIsSaidAndTriedAgain() {
        server.failing = 500
        home(); until("what went wrong") { reads("your manga") || reads("Roxy had a problem") }
        assertFalse(has("manga-empty"))
        server.failing = null
        press("load-error-main")
        until("the library") { has("manga-hero") }
    }

    @Test fun theShelfMayFailByItself() {
        says = { if (it.path == "/v1/manga/shelf") 500 else null }
        home(); until("the shelf's own words") { has("manga-shelf-error") }
        assertTrue(has("manga-hero"))
    }

    @Test fun aPlaceNotToldYetIsToldBeforeTheHomeIsRead() {
        app.manga.places.put("p1", "v3", tv.roxy.tv.manga.Place(1, 1_800_000_000_000))
        home(); until("the home") { has("manga-hero") }
        val order = server.asked.map { it.toString() }
        val told = order.indexOfFirst { it.startsWith("PUT /v1/manga/volumes/v3/progress") && "\"page\":1" in it }
        assertTrue("told: $order", told >= 0)
        assertTrue("and first: $order", told < order.indexOfFirst { it == "GET /v1/manga" })
    }
}
