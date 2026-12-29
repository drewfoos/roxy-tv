package tv.roxy.tv.ui.phone.manga

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.manga.Place

/** The reader over a stand-in server: how it is gone through, what it asks for and what it tells. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
class MangaReaderTest : MangaPages() {
    private val opened = ArrayList<String>()
    private fun open(id: String) {
        show { MangaReaderPage(id, { opened += "back" }, { opened += "series $it" }) }
        until("the reader") { has("manga-reader") }
    }
    private fun words(): String = compose.onNodeWithTag("manga-page-words").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun controls() { if (!has("manga-page-words")) { tap("manga-reader"); until("the controls") { has("manga-page-words") } } }
    /** Turned by a tap at a side, and the slide over. */
    private fun side(x: Float) { tap("manga-reader", x = x); pass(600) }
    private fun at(page: String) { controls(); until("page $page, not ${runCatching { words() }.getOrNull()}") { words() == page } }
    private fun told(id: String) = server.at("/v1/manga/volumes/$id/progress").map { Regex("\"page\":(\\d+)").find(it.body)!!.groupValues[1].toInt() }

    @Test fun opensWhereItWasLeftAndOpeningIsNotReading() {
        open("v2"); at("5 / 12")
        until("the page") { has("page-4-0") && server.pages("v2").isNotEmpty() }
        assertEquals("the page on screen first", 4, server.pages("v2").first())
        until("the next ones") { server.pages("v2").containsAll(listOf(4, 5, 6, 7, 8)) }
        pass(6000)
        assertEquals("nothing told", emptyList<Int>(), told("v2"))
    }

    @Test fun aTapAtTheLeftGoesOnAndTheRightBack() {
        open("v2"); at("5 / 12")
        side(0.05f); at("6 / 12")
        until("the place told") { told("v2") == listOf(5) }
        side(0.95f); side(0.95f); at("4 / 12")
        until("and the last of it") { told("v2").last() == 3 }
    }

    @Test fun readTheOtherWayTheRightGoesOn() {
        says = { if (it.path.endsWith("/v1")) MangaServer.volume("v1", 1, 12, choices = """{"direction":"ltr"}""") else null }
        open("v1"); at("1 / 12")
        side(0.95f); at("2 / 12")
    }

    @Test fun aSwipeToTheRightTurnsOn() {
        open("v1"); at("1 / 12")
        compose.onNodeWithTag("manga-pager").performTouchInput { swipeRight(width * 0.3f, width * 0.9f, 200) }
        pass(800)
        at("2 / 12")
    }

    @Test fun theControlsGoByThemselvesAndComeWithATap() {
        open("v1"); assertTrue(has("manga-page-words"))
        pass(3200)
        assertFalse(has("manga-page-words"))
        controls()
        pass(4000)
        assertTrue("asked for, they stay", has("manga-page-words"))
    }

    @Test fun afterTheLastPageComesTheNextVolume() {
        says = { if (it.path.endsWith("/v1")) MangaServer.volume("v1", 1, 3, next = "v2") else null }
        open("v1"); at("1 / 3")
        side(0.05f); side(0.05f)
        until("the last page told") { told("v1").last() == 2 }
        until("the next volume's pages read ahead") { server.pages("v2").isNotEmpty() }
        side(0.05f)
        until("the end") { has("manga-end") }
        assertTrue(reads("Volume 1 read") && reads("Read Volume 2"))
        press("manga-back-to-series")
        assertEquals(listOf("series s1"), opened)
        press("manga-next-read")
        until("the next volume, where it was left") { runCatching { words() == "5 / 12" }.getOrDefault(false) }
        assertEquals("asked for once", 1, server.at("/v1/manga/volumes/v2").size)
    }

    @Test fun theSliderShowsBeforeItGoes() {
        open("v1"); at("1 / 12")
        compose.onNodeWithTag("manga-slider").performTouchInput { down(Offset(width * 0.7f, height / 2f)); moveTo(Offset(width * 0.5f, height / 2f)) }
        until("the small page") { has("manga-preview") && server.asked.any { it.path.endsWith("/v1/pages/6") && "w=320" in it.query } }
        assertEquals("still where it was", "1 / 12", words())
        compose.onNodeWithTag("manga-slider").performTouchInput { up() }
        at("7 / 12")
        assertFalse(has("manga-preview"))
    }

    @Test fun aChapterIsGoneToFromTheList() {
        open("v1"); at("1 / 12")
        press("manga-open-chapters"); until("the list") { has("manga-chapter-1") }
        press("manga-chapter-1")
        at("7 / 12")
        assertTrue(reads("Chapter 2"))
    }

    @Test fun howItIsReadIsKeptForTheSeriesAndStaysWhenThatFails() {
        says = { if (it.method == "PATCH") 500 else null }
        open("v1"); at("1 / 12")
        press("manga-open-settings"); until("the settings") { has("manga-direction-ltr") }
        compose.onNodeWithText("Left to right").performClick()
        until("why it was not kept") { said.isNotEmpty() }
        assertEquals("""{"direction":"ltr"}""", server.asked.single { it.method == "PATCH" }.body)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        pass(600)
        assertEquals("Back put the panel away, not the reader", emptyList<String>(), opened)
        side(0.95f); at("2 / 12")
    }

    @Test fun aPageThatDoesNotComeSaysSoAndIsAskedForAgain() {
        var trouble = true
        says = { if (trouble && it.path.endsWith("/v2/pages/4")) 503 else null }
        open("v2"); until("its words") { has("page-failed-4") }
        assertFalse("the others came", has("page-failed-5"))
        trouble = false
        compose.onNodeWithText("Try again").performClick()
        until("the page") { !has("page-failed-4") }
    }

    @Test fun aPageThatFailedComesByItselfWhenTheServerIsBack() {
        var trouble = true
        says = { if (trouble && it.path.endsWith("/v2/pages/4")) 503 else null }
        open("v2"); until("its words") { has("page-failed-4") }
        trouble = false
        (app.server.reloads as kotlinx.coroutines.flow.MutableStateFlow<Int>).value++
        until("the page") { !has("page-failed-4") }
    }

    @Test fun onASlowLineASmallerCopyIsAskedForAndTheWholePageWhenLookedAtClose() {
        repeat(5) { app.manga.line.add(it * 1000L, it * 1000L + 1000, 200_000) }
        val big = List(12) { "[4000,6000]" }.joinToString(",")
        says = { if (it.path.endsWith("/v2")) MangaServer.volume("v2", 2, 12, sizes = big) else null }
        open("v2"); until("the page") { server.pages("v2").contains(0) }
        assertTrue("a smaller one: ${server.asked}", "w=" in server.asked.first { it.path.endsWith("/v2/pages/0") }.query)
        pass(3200)
        compose.onNodeWithTag("manga-reader").performTouchInput { click(center); advanceEventTime(90); click(center) }
        until("the page as it is") { server.asked.any { it.path.endsWith("/v2/pages/0") && "w=" !in it.query } }
        assertFalse("two taps are not one for the controls", has("manga-page-words"))
        assertTrue("only of the page looked at", server.asked.none { it.path.endsWith("/v2/pages/1") && "w=" !in it.query })
    }

    @Test @Config(qualifiers = "w915dp-h412dp-land-xhdpi") fun sidewaysTwoPagesLieSideBySideTheFirstAtTheRight() {
        open("v1"); at("1 / 12")
        side(0.05f); at("2–3 / 12")
        until("both") { has("page-1-0") && has("page-2-0") }
        fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x
        assertTrue(left("page-1-0") > left("page-2-0"))
        until("the later of them told") { told("v1") == listOf(2) }
    }

    @Test fun aStripIsReadDownAndTakenUpAgainAtItsPage() {
        open("vStrip"); at("1 / 10")
        assertTrue(has("manga-strip"))
        up("manga-strip", 0.6f); up("manga-strip", 0.6f); up("manga-strip", 0.6f); up("manga-strip", 0.6f)
        until("the place told") { told("vStrip").isNotEmpty() }
        assertTrue("${told("vStrip")}", told("vStrip").last() in 1..4)
    }

    @Test fun aStripOpensAtItsPageAndTellsNothing() {
        says = { if (it.path.endsWith("/vStrip")) MangaServer.volume("vStrip", 1, 10, strip = true, progress = """{"page":6,"readAt":"2026-12-01T10:00:00Z"}""") else null }
        open("vStrip"); at("7 / 10")
        pass(6000)
        at("7 / 10")
        assertEquals(emptyList<Int>(), told("vStrip"))
    }

    @Test fun aPlaceTheServerDoesNotHaveYetIsWhereItOpens() {
        says = { if (it.method == "PUT") 503 else null }
        app.manga.places.put("p1", "v2", Place(8, System.currentTimeMillis()))
        open("v2"); at("9 / 12")
    }

    @Test fun aPlaceThatCannotBeToldIsSaidOnce() {
        says = { if (it.method == "PUT") 503 else null }
        open("v2"); side(0.05f); controls()
        until("the words") { has("manga-unsaved") }
        says = { null }
        until("it told, and the words gone") { !has("manga-unsaved") }
        assertEquals(5, told("v2").last())
    }

    @Test fun aVolumeThatCannotBeReadSaysSo() {
        says = { if (it.path.endsWith("/v2")) 500 else null }
        show { MangaReaderPage("v2", { opened += "back" }, {}) }
        until("what went wrong") { has("load-error") }
        says = { null }
        press("load-error-main")
        until("the volume") { has("manga-reader") }
    }
}
