package tv.roxy.tv.ui.phone.manga

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.manga.MangaLook

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h1600dp-port-xhdpi")
class MangaSeriesTest : MangaPages() {
    private val opened = ArrayList<String>()
    private fun page() {
        show { MangaSeriesView("s1", "Kite Club", { opened += "back" }, { opened += "read $it" }, { opened += "anime " + it.id }, { opened += "genre $it" }) }
        until("the series") { has("manga-edition-e2") }
    }
    private fun sent(method: String) = server.asked.filter { it.method == method }.map { it.path + " " + it.body }
    private fun saved() = compose.onNodeWithTag("manga-save").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].single() == "Remove from saved"

    @Test fun readsOnWhereItWasLeftAndLeadsOn() {
        page()
        assertTrue(reads("Continue Volume 2"))
        press("manga-read")
        compose.onNodeWithText("Mystery").performClick()
        compose.onNodeWithText("Kite Club TV").performClick()
        assertEquals(listOf("read v2", "genre Mystery", "anime a1"), opened)
    }

    @Test fun savingShowsAtOnceAndGoesBackWhenTheServerDidNotTakeIt() {
        says = { if (it.method == "PATCH") 500 else null }
        page()
        press("manga-save")
        assertTrue("at once", saved())
        until("the mark gone again") { !saved() }
        until("why") { said.isNotEmpty() }
        assertTrue("$said", said.single().startsWith("Couldn't save \"Kite Club\""))
        assertEquals(listOf("""/v1/manga/series/s1/choices {"favorite":true}"""), sent("PATCH"))
    }

    @Test fun anEditionChosenIsShownAndKept() {
        page()
        compose.onNodeWithText("Colour  1").performClick()
        until("its books") { has("manga-book-k1") && !has("manga-book-v1") }
        until("it told") { sent("PATCH") == listOf("""/v1/manga/series/s1/choices {"editionId":"e2"}""") }
    }

    @Test fun volumesAreMarkedReadFromTheMenu() {
        page()
        press("manga-more")
        compose.onNodeWithText("Mark all as read").performClick()
        until("it told") { sent("POST").isNotEmpty() }
        assertEquals(listOf("""/v1/manga/read {"volumes":["v1","v2","v3"],"read":true}"""), sent("POST"))
        until("the page read anew") { server.at("/v1/manga/series/s1").size > 1 }
    }

    @Test fun aCoverOpensItsVolume() {
        runBlocking { app.prefs.setMangaLook(MangaLook(shelf = false)) }
        page()
        press("manga-volume-v3")
        assertEquals(listOf("read v3"), opened)
    }
}
