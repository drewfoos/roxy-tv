package tv.roxy.tv.api

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A music list read whole, in pages (docs/api/music.md, "Pages"), and what a list is
 * asked for. No server here: the pages are made up.
 */
class MusicListsTest {
    /** Pages of [size] over [rows], each saying the state [stateOf] its offset; keeps what was asked. */
    private class Pages(val rows: List<String>, val size: Int, val stateOf: (ask: Int, offset: Int) -> Long? = { _, _ -> 7 }, val seed: Long? = null) {
        val asked = ArrayList<Pair<Int, Long?>>()
        val page: suspend (Int, Long?) -> ListPage<String> = { offset, seed ->
            asked += offset to seed
            ListPage(rows.drop(offset).take(size), rows.size, stateOf(asked.size, offset), this.seed)
        }
    }

    private fun whole(p: Pages) = runBlocking { wholeList({ it }, p.page) }

    @Test fun aListIsReadPageByPageUntilItIsWhole() {
        val p = Pages(listOf("a", "b", "c", "d", "e"), size = 2)
        assertEquals(listOf("a", "b", "c", "d", "e"), whole(p))
        assertEquals("three pages, each from where the last one ended", listOf(0, 2, 4), p.asked.map { it.first })
    }

    @Test fun aListThatFitsOnePageIsOneRequest() {
        val p = Pages(listOf("a", "b"), size = 1000)
        assertEquals(listOf("a", "b"), whole(p))
        assertEquals(1, p.asked.size)
    }

    @Test fun anEmptyPageEndsTheReadEvenWhenTheTotalSaysMore() {
        // The server says five rows and has three (songs went between the count and the read).
        val asked = ArrayList<Int>()
        val got = runBlocking {
            wholeList<String>({ it }) { offset, _ ->
                asked += offset
                ListPage(listOf("a", "b", "c").drop(offset).take(2), 5, 7, null)
            }
        }
        assertEquals(listOf("a", "b", "c"), got)
        assertEquals("it asks once past the end, gets nothing, and stops", listOf(0, 2, 3), asked)
    }

    @Test fun aLibraryThatChangedBetweenTwoPagesStartsTheReadOver() {
        // The second request finds another state: a row may have been skipped. From the third on it holds.
        val p = Pages(listOf("a", "b", "c"), size = 2, stateOf = { ask, _ -> if (ask == 1) 7 else 8 })
        assertEquals(listOf("a", "b", "c"), whole(p))
        assertEquals("page 1, page 2 (moved), then both again", listOf(0, 2, 0, 2), p.asked.map { it.first })
    }

    @Test fun aLibraryThatKeepsChangingIsReadAsItComesAfterTwoRestarts() {
        // Every page says a state of its own, as while a library is first read from disk.
        var n = 0L
        val p = Pages(listOf("a", "b", "c"), size = 2, stateOf = { _, _ -> ++n })
        assertEquals("the list as it came is better than none", listOf("a", "b", "c"), whole(p))
        assertEquals("two reads given up at their second page, a third taken whole", listOf(0, 2, 0, 2, 0, 2), p.asked.map { it.first })
    }

    @Test fun aRowThatSlidOntoTheNextPageComesOnce() {
        // On the last try the list is taken as it comes: "b" is the end of page one and,
        // a song before it having gone meanwhile, the start of page two as well.
        var n = 0L
        val asked = ArrayList<Int>()
        val got = runBlocking {
            wholeList<String>({ it }) { offset, _ ->
                asked += offset
                ListPage(if (offset == 0) listOf("a", "b") else listOf("b", "c"), 4, ++n, null)
            }
        }
        assertEquals(listOf("a", "b", "c"), got)
    }

    @Test fun aRandomOrderKeepsTheSeedItsFirstPageNamed() {
        val p = Pages(listOf("a", "b", "c", "d", "e"), size = 2, seed = 4242)
        whole(p)
        assertEquals("the first page is asked without one, the rest with the one it named", listOf<Long?>(null, 4242, 4242), p.asked.map { it.second })
    }

    @Test fun aQuerySaysOnlyWhatWasAsked() {
        assertEquals("nothing asked for is no query at all", "", TracksQuery().asQuery())
        assertEquals("?sort=added&dir=asc&limit=50", TracksQuery(sort = "added", dir = "asc", limit = 50).asQuery())
        assertEquals("a switch that is on is 1, one that is off is not there", "?favorite=1", TracksQuery(favorite = true, played = false).asQuery())
        assertEquals("an offset of 0 is said: it is a place, not a switch", "?limit=1000&offset=0", TracksQuery(limit = 1000, offset = 0).asQuery())
        assertEquals("?singles=1", AlbumsQuery(singles = true).asQuery())
        assertEquals("?sort=tracks&guests=1", ArtistsQuery(sort = "tracks", guests = true).asQuery())
    }

    @Test fun wordsInAQueryCannotAddToIt() {
        assertEquals("?q=rock+%26+roll%3F&genre=R%26B", TracksQuery(q = "rock & roll?", genre = "R&B").asQuery())
        assertEquals("an empty search is no search", "", TracksQuery(q = "").asQuery())
    }
}
