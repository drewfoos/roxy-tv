package tv.roxy.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The bar that says a menu can be scrolled ([scrollThumb]): how tall it is and where it stands. */
class ScrollHintTest {
    @Test fun aListInViewWholeHasNoBar() {
        assertNull(scrollThumb(400f, at = 0, most = 0, least = 28f))
        assertNull("not measured yet", scrollThumb(400f, at = 0, most = Int.MAX_VALUE, least = 28f))
        assertNull(scrollThumb(0f, at = 0, most = 100, least = 28f))
    }

    @Test fun theBarIsAsTallAsWhatIsSeenOfTheWholeAndGoesFromEndToEnd() {
        assertEquals("half is seen", ScrollThumb(0f, 200f), scrollThumb(400f, at = 0, most = 400, least = 28f))
        assertEquals(ScrollThumb(100f, 200f), scrollThumb(400f, at = 200, most = 400, least = 28f))
        assertEquals("at the list's end, at the bar's end", ScrollThumb(200f, 200f), scrollThumb(400f, at = 400, most = 400, least = 28f))
    }

    @Test fun aVeryLongListsBarCanStillBeSeen() {
        assertEquals(ScrollThumb(0f, 28f), scrollThumb(400f, at = 0, most = 40_000, least = 28f))
        assertEquals("and does not leave its room", ScrollThumb(372f, 28f), scrollThumb(400f, at = 40_000, most = 40_000, least = 28f))
        assertEquals("a room smaller than the least", ScrollThumb(0f, 20f), scrollThumb(20f, at = 10, most = 100, least = 28f))
    }
}
