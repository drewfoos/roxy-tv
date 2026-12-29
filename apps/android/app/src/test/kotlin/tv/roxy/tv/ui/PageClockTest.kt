package tv.roxy.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line a page writes about its own opening. */
class PageClockTest {
    private var t = 1_000L
    private val o = PageClock.Opening(PageClock.Kind.Film, "m1") { t }
    private fun at(ms: Long) { t = 1_000 + ms }

    @Test fun eachPartIsTimedFromThePressOnce() {
        at(38); o.mark("words")
        at(44); o.picture("http://h/v1/items/m1/images/logo?v=1&w=640&h=236")
        at(61); o.picture("http://h/v1/items/m1/images/backdrop?v=1&w=1600")
        at(70); o.mark("cast"); o.mark("row")
        at(90); o.picture("https://image.tmdb.org/t/p/w300/a.jpg")
        at(120); o.picture("http://h/v1/items/m2/images/poster?v=1&w=320")
        at(500); o.mark("words"); o.picture("http://h/v1/items/m1/images/backdrop?v=1&w=1600")
        assertEquals("film page: words 38, picture 61, logo 44, cast 70, row 70, posters 120 (2) ms", o.line())
        assertFalse("a poster may still come", o.whole())
        at(1_600)
        assertTrue(o.whole())
    }

    @Test fun whatNeverCameIsALine() {
        at(40); o.mark("words")
        at(9_000)
        assertFalse(o.whole())
        assertEquals("film page: words 40, picture -, logo -, cast -, row -, posters - ms", o.line())
    }

    /** A page whose pictures are not the server's own copies of a library title's says which is which. */
    @Test fun picturesOfATitleOfDiscoverAreKnownByTheirNames() {
        val title = PageClock.Opening(PageClock.Kind.Title, "tv:7") { t }
        title.names("picture", "https://image.tmdb.org/t/p/w1280/b.jpg")
        title.names("logo", null)
        at(20); title.mark("words"); title.mark("more")
        at(300); title.picture("https://image.tmdb.org/t/p/w1280/b.jpg")
        at(310); title.picture("https://image.tmdb.org/t/p/w342/another.jpg")
        at(1_700)
        assertTrue("it has no logo: nothing to wait for", title.whole())
        assertEquals("title page: words 20, picture 300, logo none, more 20 ms", title.line())
    }

    @Test fun anAlbumIsWholeWithItsSongsAndItsCover() {
        val album = PageClock.Opening(PageClock.Kind.Album, "a1") { t }
        at(30); album.mark("songs"); album.names("cover", "http://h/v1/music/art/abc?w=1080")
        at(1_600)
        assertFalse(album.whole())
        album.picture("http://h/v1/music/art/abc?w=1080")
        at(3_000)
        assertTrue(album.whole())
        assertEquals("album page: songs 30, cover 1600 ms", album.line())
    }
}
