package tv.roxy.tv.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import tv.roxy.tv.api.MangaChapter
import tv.roxy.tv.api.MangaChoices
import tv.roxy.tv.api.MangaProgress
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.api.PageSize

/** The same cases as the web's layout.test.ts: how a volume lies open is one rule for both. */
class LayoutTest {
    private val page = PageSize(700, 1000)
    private val wide = PageSize(1400, 1000)
    private fun pages(s: String) = s.map { if (it == 'W') wide else page }
    private fun say(o: List<List<Int>>) = o.joinToString(" ") { it.joinToString("+") }
    private fun lies(s: String, shifted: Boolean = false) = say(openings(pages(s), true, shifted))

    @Test fun `one page at a time`() = assertEquals("0 1 2", say(openings(pages("PPP"), false)))
    @Test fun `the cover alone and the rest in pairs`() = assertEquals("0 1+2 3+4", lies("PPPPP"))
    @Test fun `the last page alone when it has no partner`() = assertEquals("0 1+2 3", lies("PPPP"))
    @Test fun `a wide page has an opening of its own`() = assertEquals("0 1+2 3 4+5", lies("PPPWPP"))
    @Test fun `the first wide page says where the pairs begin`() = assertEquals("0 1 2+3 4 5+6", lies("PPPPWPP"))
    @Test fun `the reader's word goes before it`() {
        assertEquals("0 1 2+3 4", lies("PPPPP", shifted = true))
        assertEquals("0 1+2 3 4 5+6", lies("PPPPWPP", shifted = true))
    }
    @Test fun `a wide cover, and wide pages in a row`() = assertEquals("0 1+2 3 4", lies("WPPWW"))

    @Test fun `every page once, whatever the pages are`() {
        for (n in 0 until 512) for (shifted in listOf(false, true)) {
            val list = List(9) { if (n and (1 shl it) != 0) wide else page }
            val all = openings(list, true, shifted)
            assertEquals(list.indices.toList(), all.flatten())
            for (o in all) if (o.size > 1) assertFalse(o.any { list[it].wide })
        }
    }

    @Test fun `no pages, and pages of unknown size`() {
        assertEquals(emptyList<List<Int>>(), openings(emptyList(), true))
        assertEquals("0 1+2", say(openings(List(3) { PageSize(0, 0) }, true)))
    }

    @Test fun `a page is found again`() {
        val all = openings(pages("PPPWPP"), true)
        assertEquals(1, openingOf(all, 2))
        assertEquals(3, openingOf(all, 5))
        assertEquals(3, openingOf(all, 99))
        assertEquals(0, openingOf(emptyList(), 4))
    }

    private fun mode(chosen: String, strip: Boolean, w: Float, h: Float) = modeOf(MangaChoices(mode = chosen), strip, w, h)

    @Test fun `shown by the window until something is chosen`() {
        assertEquals(ReadMode.Double, mode("", false, 915f, 412f))
        assertEquals(ReadMode.Single, mode("", false, 412f, 915f))
        assertEquals(ReadMode.Strip, mode("", true, 915f, 412f))
    }

    @Test fun `as chosen, two pages only where they fit`() {
        assertEquals(ReadMode.Single, mode("single", false, 1920f, 1080f))
        assertEquals(ReadMode.Strip, mode("strip", false, 1920f, 1080f))
        assertEquals(ReadMode.Double, mode("double", true, 1920f, 1080f))
        assertEquals(ReadMode.Single, mode("double", false, 820f, 1180f))
        assertEquals(ReadMode.Double, mode("a mode of a later server", false, 1920f, 1080f))
    }

    @Test fun `right to left unless it is read the other way`() {
        assertEquals(listOf(true, true, false), listOf("", "rtl", "ltr").map { rightToLeft(MangaChoices(direction = it)) })
    }

    private fun v(page: Int?, finished: Boolean = false) = MangaVolume(id = "v", pages = 10, progress = page?.let { MangaProgress(it, finished) })

    @Test fun `opens where it was left, or at the start`() {
        assertEquals(0, startPage(v(null)))
        assertEquals(4, startPage(v(4)))
        assertEquals(0, startPage(v(9, true)))
        assertEquals(4, startPage(v(4, true))) // being read again
    }

    @Test fun `says how far one is`() {
        assertEquals("10 pages", volumeFacts(v(null)))
        assertEquals("1 page", volumeFacts(v(null).copy(pages = 1)))
        assertEquals("Page 5 of 10", volumeFacts(v(4)))
        assertEquals("Ch. 97–98", volumeFacts(v(9, true).copy(chapterFrom = 97.0, chapterTo = 98.0)))
        assertEquals("Ch. 97.5", volumeFacts(v(null).copy(chapterFrom = 97.5, chapterTo = 97.5)))
        assertEquals(0.5f, volumeFraction(v(4)))
        assertNull(volumeFraction(v(9, true)))
        assertNull(volumeFraction(v(0)))
        assertEquals("4–5 / 10", pageWords(listOf(3, 4), 10))
        assertEquals("4 / 10", pageWords(listOf(3), 10))
    }

    @Test fun `knows the chapter`() {
        val chapters = listOf(MangaChapter(0, "Chapter 1"), MangaChapter(5, "Chapter 2"))
        assertEquals("Chapter 1", chapterAt(chapters, 4)?.name)
        assertEquals("Chapter 2", chapterAt(chapters, 5)?.name)
        assertNull(chapterAt(emptyList(), 5))
    }

    @Test fun `what is on screen is wanted first, then the next`() =
        assertEquals(listOf(1, 2, 3, 0, 4, 5, 6, 7), wanted(listOf(listOf(0), listOf(1, 2), listOf(3), listOf(4, 5), listOf(6, 7)), 1, 3))
}
