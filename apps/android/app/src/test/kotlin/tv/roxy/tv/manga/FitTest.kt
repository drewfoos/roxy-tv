package tv.roxy.tv.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.PageSize

/** How a page lies in the window, and what a finger on it means. */
class FitTest {
    private val page = PageSize(1000, 1500)

    @Test fun `a page is whole on the screen, or as wide as it`() {
        assertEquals(listOf(Drawn(1080f, 1620f)), fit(listOf(page), 1080f, 2400f, whole = true))
        assertEquals("sideways its height is what there is", listOf(Drawn(720f, 1080f)), fit(listOf(page), 2400f, 1080f, whole = true))
        assertEquals("filling the width it is read down", listOf(Drawn(2400f, 3600f)), fit(listOf(page), 2400f, 1080f, whole = false))
    }

    @Test fun `two pages are as high as each other and lie edge to edge`() {
        val two = fit(listOf(page, PageSize(800, 1000)), 2400f, 1080f, whole = true)
        assertEquals(listOf(1080f, 1080f), two.map { it.h })
        assertEquals(listOf(720f, 864f), two.map { it.w })
        val narrow = fit(listOf(page, page), 900f, 1080f, whole = true)
        assertEquals(900f, narrow.sumOf { it.w.toDouble() }.toFloat(), 0.1f)
    }

    @Test fun `a page nobody measured has a book's shape`() = assertEquals(listOf(Drawn(700f, 1000f)), fit(listOf(PageSize(0, 0)), 700f, 2000f, whole = true))

    @Test fun `a strip is taken up again with the page on the reading line`() {
        val heights = listOf(1000f, 3000f, 2000f, 500f)
        assertEquals(0 to 0, stripStart(heights, 0, 960f))
        assertEquals("near its start there is nothing to scroll to", 0 to 40, stripStart(heights, 1, 960f))
        assertEquals(1 to 2040, stripStart(heights, 2, 960f))
        assertEquals(2 to 1040, stripStart(heights, 3, 960f))
        assertEquals(0 to 0, stripStart(emptyList(), 3, 960f))
    }

    @Test fun `the sides turn, the middle asks for the controls`() {
        assertEquals(listOf(Zone.On, Zone.Middle, Zone.Back), listOf(100f, 500f, 900f).map { zoneOf(it, 1000f, rtl = true) })
        assertEquals(listOf(Zone.Back, Zone.Middle, Zone.On), listOf(100f, 500f, 900f).map { zoneOf(it, 1000f, rtl = false) })
        assertEquals(Zone.Middle, zoneOf(330f, 1000f, rtl = true))
    }

    @Test fun `what is under the fingers stays under them, and the page's edges in the window`() {
        val v = zoomed(View(), 2f, 100f, -50f)
        assertEquals(View(2f, -100f, 50f), v)
        assertEquals("the point 100, -50 of the page is still there", 100f, 100f * v.scale + v.x, 0.001f)
        assertEquals(ZOOM_MOST, zoomed(v, 100f, 0f, 0f).scale)
        assertEquals(View(2f, 540f, -520f), held(View(2f, 900f, -900f), 1080f, 1620f, 1080f, 2200f))
        assertEquals("a page smaller than the window stays in its middle", View(1f, 0f, 0f), held(View(0.5f, 30f, 30f), 1080f, 1620f, 1080f, 2400f))
        assertEquals("a page read down starts anywhere on it", View(1f, 0f, 1260f), held(View(1f, 0f, 9000f), 2400f, 3600f, 2400f, 1080f))
    }

    @Test fun `no page is opened larger than it is or than memory should hold`() {
        assertEquals(PageSize(1080, 1620), decodedSize(2000, 3000, 1080))
        assertEquals(PageSize(1000, 1500), decodedSize(1000, 1500, 1080))
        assertEquals(PageSize(4074, 3056), decodedSize(4074, 3056, 99999))
        decodedSize(8000, 6000, 8000).let { assertTrue(it.w * it.h in 15_900_000..16_100_000) }
        assertEquals(listOf(1, 1, 4), listOf(slicesOf(0f), slicesOf(2048f), slicesOf(8000f)))
        assertEquals("never thinner than it is drawn", listOf(1, 1, 2, 4), listOf(sampleFor(720, 1080), sampleFor(2000, 1080), sampleFor(2200, 1080), sampleFor(4400, 1080)))
    }
}
