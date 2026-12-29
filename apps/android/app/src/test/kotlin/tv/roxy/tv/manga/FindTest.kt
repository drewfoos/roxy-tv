package tv.roxy.tv.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.roxy.tv.api.ContinueReading
import tv.roxy.tv.api.MangaAuthor
import tv.roxy.tv.api.MangaChoices
import tv.roxy.tv.api.MangaContinue
import tv.roxy.tv.api.MangaEdition
import tv.roxy.tv.api.MangaHome
import tv.roxy.tv.api.MangaProgress
import tv.roxy.tv.api.MangaSeries
import tv.roxy.tv.api.MangaSeriesPage
import tv.roxy.tv.api.MangaVolume

/** What the manga pages make of the server's answers. */
class FindTest {
    private val a = MangaSeries("a", "Akira", year = 1982, score = 8.0, genres = listOf("Action"), authors = listOf(MangaAuthor("Katsuhiro Ōtomo")), addedAt = "2026-01-03", volumes = 6)
    private val b = MangaSeries("b", "Pokémon Adventures", otherTitle = "Pocket Monsters SPECIAL", year = 1997, addedAt = "2026-01-05", readAt = "2026-02-01", volumes = 3, read = 1, banner = "x", score = 7.0)
    private val c = MangaSeries("c", "Yotsuba&!", year = 2003, score = 9.0, genres = listOf("Comedy", "Slice of Life"), addedAt = "2026-01-04", volumes = 1, banner = "y", read = 1)
    private val all = listOf(a, b, c)
    private fun ids(l: List<MangaSeries>) = l.joinToString("") { it.id }

    @Test fun `the orders`() {
        assertEquals(listOf("abc", "bac", "bca", "cab", "cba"), MANGA_SORTS.map { (by, _) -> ids(sorted(all, by)) })
        assertEquals("an order this app does not know", "abc", ids(sorted(all, "mood")))
    }

    @Test fun `search looks through titles, authors and genres, without marks`() {
        assertEquals("b", ids(found(all, "pokemon")))
        assertEquals("b", ids(found(all, "  special MONSTERS ")))
        assertEquals("a", ids(found(all, "otomo action")))
        assertEquals("c", ids(found(all, "slice")))
        assertEquals("", ids(found(all, "akira comedy")))
        assertEquals("abc", ids(found(all, " ")))
    }

    private fun v(id: String, edition: String = "e", page: Int? = null, finished: Boolean = false) =
        MangaVolume(id, editionId = edition, name = "Volume ${id.takeLast(1)}", pages = 100, progress = page?.let { MangaProgress(it, finished) })

    @Test fun `the page opens with what is being read, else the best rated with a banner`() {
        val entry = ContinueReading(a, v("1"))
        assertEquals("a", featured(MangaHome(listOf(entry), all))!!.series.id)
        assertEquals("c", featured(MangaHome(series = all))!!.series.id)
        assertEquals("a", featured(MangaHome(series = listOf(a)))!!.series.id)
        assertNull(featured(MangaHome()))
    }

    private val main = MangaEdition("m", kind = "main", volumes = listOf(v("m1", "m", 99, true), v("m2", "m")))
    private val other = MangaEdition("o", kind = "other", volumes = listOf(v("o1", "o"), v("o2", "o")))
    private val art = MangaEdition("x", kind = "extra", volumes = listOf(v("x1", "x")))
    private fun page(on: MangaContinue? = null, chosen: String = "", vararg e: MangaEdition = arrayOf(art, main, other)) = MangaSeriesPage(a, e.toList(), on, MangaChoices(editionId = chosen))

    @Test fun `the edition chosen, else the one being read, else the main one`() {
        assertEquals("m", openEdition(page())!!.id)
        assertEquals("o", openEdition(page(MangaContinue(v("o1", "o", 5))))!!.id)
        assertEquals("m", openEdition(page(MangaContinue(v("o1", "o", 5)), chosen = "m"))!!.id)
        assertEquals("extras alone are what there is", "x", openEdition(page(null, "", art))!!.id)
        assertNull(openEdition(page(null, "", *emptyArray())))
    }

    @Test fun `the button goes on, begins, or begins again`() {
        assertEquals("Continue Volume 1", readNext(page(MangaContinue(v("o1", "o", 5))), other)!!.label)
        assertEquals("Read Volume 2", readNext(page(MangaContinue(v("m2", "m"), next = true)), main)!!.label)
        assertEquals("beside another edition it is about that one's", "Start reading", readNext(page(MangaContinue(v("m2", "m", 7))), other)!!.label)
        assertEquals("Read Volume 2", readNext(page(), main)!!.label)
        assertEquals("Read it again", readNext(page(), main.copy(volumes = main.volumes.take(1)))!!.label)
        assertNull(readNext(page(), main.copy(volumes = emptyList())))
    }

    @Test fun `the lines under a series and a volume`() {
        assertEquals(listOf("1982 · 6 volumes", "1 of 3 volumes read", "All read"), all.map(::seriesFacts))
        assertEquals("Volume 1: Rain", fullName(v("1").copy(title = "Rain")))
        assertEquals("Volume 1", fullName(v("1").copy(title = "Volume 1")))
    }
}
