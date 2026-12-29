package tv.roxy.tv.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MangaApi
import tv.roxy.tv.api.MangaVolume

/** The same cases as the web has for its boards.ts (cool.test.tsx). */
class BoardsTest {
    private fun books(key: String, n: Int) = List(n) { MangaVolume(id = key + it, pages = 200, cover = "c") }
    private fun run(key: String, n: Int, title: String? = null) = Run(key, books(key, n), title)

    @Test fun `a thicker book for more pages, never too thin to read`() {
        assertTrue(thickness(400, 240) > thickness(200, 240))
        assertEquals(24, thickness(4, 240))
        assertEquals(58, thickness(5000, 240))
    }

    @Test fun `every book stands on a board once, with room for one pulled out`() {
        val all = boards(listOf(run("a", 20), run("b", 9)), 600, 240, 160, 2, 26)
        assertEquals((books("a", 20) + books("b", 9)).map { it.id }, all.flatten().flatMap { p -> p.books.map { it.id } })
        for (b in all) assertTrue(b.sumOf { p -> p.books.sumOf { thickness(it.pages, 240) + 2 } } + (b.size - 1) * 26 <= 600 - 160)
    }

    private val named = listOf(run("a", 6, "Akira"), run("b", 1, "Akira - Akira Club"), run("c", 6, "Akira - Epic Colored Edition"))

    @Test fun `a series has the room its name needs`() {
        val board = boards(named, 1800, 240, 160, 2, 26).single()
        assertEquals(listOf("a", "b", "c"), board.map { it.run.key })
        assertEquals(plateWidth("Akira - Akira Club"), board[1].wide)
        assertTrue(board[1].wide > 2 * thickness(200, 240))
    }

    @Test fun `and it is counted, what no longer fits goes to the next board`() {
        for (words in listOf(1f, 1.25f)) for (room in listOf(340, 360, 420, 700, 900, 1300))
            for (b in boards(named, room, 240, 160, 2, 26, words)) assertTrue("$room", b.sumOf { it.wide } + (b.size - 1) * 26 <= room - 160)
    }

    @Test fun `a book finds its back, whichever way the shelf is turned`() {
        val of = books("x", MangaApi.BACKS_A_SHEET + 2)
        val backs = backsOf(Run("x", of.reversed(), backs = listOf("one", "two"), of = of))
        assertEquals(Back("one", 0), backs["x0"])
        assertEquals(Back("two", 1), backs["x${MangaApi.BACKS_A_SHEET + 1}"])
        assertEquals(0, backsOf(Run("x", of)).size) // an older server: books without pictures
    }
}
