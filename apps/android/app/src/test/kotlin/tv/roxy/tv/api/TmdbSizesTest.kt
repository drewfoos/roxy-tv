package tv.roxy.tv.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** TMDB's pictures are asked for at the size they are drawn, by the web's list of sizes. */
class TmdbSizesTest {
    private val poster = "https://image.tmdb.org/t/p/w342/abc.jpg"

    @Test fun theListIsTheWebs() {
        val web = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "apps/web/src/api/tmdbSizes.ts") }.first { it.isFile }.readText()
        val list = Regex("""TMDB_WIDTHS = \[([\d, ]+)]""").find(web)!!.groupValues[1].split(",").map { it.trim().toInt() }
        assertArrayEquals(list.toIntArray(), TMDB_WIDTHS)
    }

    @Test fun theSizeAtOrAboveTheOneDrawn() {
        assertEquals("a TV's card", "https://image.tmdb.org/t/p/w300/abc.jpg", tmdbSized(poster, 274))
        assertEquals("a phone's", "https://image.tmdb.org/t/p/w500/abc.jpg", tmdbSized(poster, 440))
        assertEquals("https://image.tmdb.org/t/p/w342/abc.jpg", tmdbSized(poster, 342))
        assertEquals("larger than its largest", "https://image.tmdb.org/t/p/w1280/abc.jpg", tmdbSized(poster, 2000))
    }

    @Test fun whatIsNotTmdbsOrHasNoSizeStays() {
        assertEquals("https://s4.anilist.co/file/x.jpg", tmdbSized("https://s4.anilist.co/file/x.jpg", 274))
        assertEquals("https://image.tmdb.org/t/p/original/abc.jpg", tmdbSized("https://image.tmdb.org/t/p/original/abc.jpg", 3000))
        assertEquals(poster, tmdbSized(poster, 0))
        assertNull(tmdbSized(null, 100))
    }
}
