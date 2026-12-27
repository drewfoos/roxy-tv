package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.ui.phone.PageMenu
import tv.roxy.tv.ui.phone.PhoneTheme
import kotlin.math.abs

/**
 * A menu longer than its window says that it can be scrolled: a bar at its right all the
 * while it is up, its last row fading where there is more (the owner, 2026-12-27: "the menu
 * needs a scroll bar, I had no idea I could scroll"). Drawn for real and read back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetScrollTest {
    @get:Rule val compose = createComposeRule()

    private val sheet = SheetHost()

    private fun show(ask: SheetAsk) {
        val first = sheet.ask == null
        sheet.show(ask)
        if (first) compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        compose.waitForIdle()
    }

    /** With a foot under the list, so that the window's round corner is not measured with it. */
    private fun rows(n: Int, title: String = "Theme") = SheetAsk(title, null, (1..n).map { SheetEntry("Row $it") {} } + SheetEntry("Play next") {} + SheetEntry("Add to queue") {})

    private fun toTheEnd() {
        repeat(3) { compose.onNodeWithTag("sheet-list", useUnmergedTree = true).performTouchInput { swipeUp() } }
        compose.waitForIdle()
    }

    private fun list(): PixelMap = compose.onNodeWithTag("sheet-list", useUnmergedTree = true).captureToImage().toPixelMap()

    private fun near(a: Color, b: Color) = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue) < 0.03f

    /** Where the bar stands, as parts of the list's height; null when there is none. */
    private fun bar(): Pair<Float, Float>? {
        val p = list()
        val x = p.width - (5.5f * compose.density.density).toInt()
        // The ground is read beside the bar in the same line, so that the fade is not taken for it.
        val lit = (0 until p.height).filter { y -> !near(p[x, y], p[p.width - 1, y]) }
        return if (lit.isEmpty()) null else lit.first() / p.height.toFloat() to lit.last() / p.height.toFloat()
    }

    @Test fun aLongMenuHasABarFromTheStartAndItFollows() {
        show(rows(16))
        val (top, end) = bar() ?: throw AssertionError("no bar on a menu of which half is out of view")
        assertTrue("at its top, about half as tall: $top..$end", top < 0.03f && end in 0.4f..0.6f)
        toTheEnd()
        compose.waitForIdle()
        val (top2, end2) = bar()!!
        assertTrue("at its end when the list is: $top2..$end2", end2 > 0.97f && top2 in 0.4f..0.6f)
    }

    @Test fun aShortOneHasNone() {
        show(rows(5))
        assertEquals(null, bar())
    }

    @Test fun theLastRowFadesWhereThereIsMoreAndIsWholeAtTheEnd() {
        show(SheetAsk("Theme", null, (1..16).map { SheetEntry("\u25A0".repeat(12)) {} } + SheetEntry("Play next") {} + SheetEntry("Add to queue") {}))
        // The most a line of the picture differs from the menu's ground (its last pixel at the right has nothing on it).
        fun ink(p: PixelMap, from: Int, until: Int): Float = (from until until).maxOf { y ->
            (p.width / 5 until p.width / 2 step 3).maxOf { x -> p[x, y].let { abs(it.red - p[p.width - 1, p.height / 2].red) } }
        }
        val d = compose.density.density
        val p = list()
        val middle = ink(p, p.height / 2 - (30 * d).toInt(), p.height / 2 + (30 * d).toInt())
        assertTrue("words stand out in the middle: $middle", middle > 0.4f)
        // Of the ninth row the upper part of its words is in view, at less than half its strength.
        val foot = ink(p, p.height - (14 * d).toInt(), p.height)
        assertTrue("there and fading at the foot: $foot of $middle", foot > middle * 0.05f && foot < middle * 0.5f)
        toTheEnd()
        val end = list()
        assertTrue("whole at the list's end", ink(end, end.height - (40 * d).toInt(), end.height) > middle * 0.9f)
    }

    // The theme list, opened from a player's menu that was scrolled down to its entry, began in its middle: its first
    // choices were out of sight, and nothing said so.
    @Test fun aListOpenedFromAScrolledMenuBeginsAtItsTopAndTheSameOneStaysWhereItWas() {
        show(rows(16, "Blue Hour"))
        toTheEnd()
        sheet.close()
        sheet.show(rows(17, "Theme"))
        compose.waitForIdle()
        assertTrue("another list: from its top", bar()!!.first < 0.03f)
        toTheEnd()
        compose.waitForIdle()
        // A choice pressed: the same list again, with that one marked.
        sheet.close()
        sheet.show(rows(17, "Theme"))
        compose.waitForIdle()
        assertTrue("the same list: where it was", bar()!!.second > 0.97f)
    }

    // The drop-down menus (a card's, a list's sorts) say it as well, where they do not fit.
    @Test @Config(qualifiers = "w412dp-h320dp-xxhdpi") fun aDropDownLongerThanTheScreenHasTheBarToo() {
        compose.setContent { PhoneTheme { Box { PageMenu(expanded = true, onDismissRequest = {}) { repeat(14) { DropdownMenuItem(text = { Text("Row $it") }, onClick = {}) } } } } }
        compose.waitForIdle()
        val p = compose.onNode(isPopup()).captureToImage().toPixelMap()
        // Somewhere down its right side, a run of lit pixels three dp wide and taller than any letter.
        val d = compose.density.density
        val tallest = (p.width * 3 / 4 until p.width).maxOf { x -> (0 until p.height).count { y -> p[x, y].red > 0.4f && near(p[x, y], p[x, p.height / 8]) } }
        assertTrue("$tallest px", tallest > 60 * d)
    }

    // Held sideways there is room for the head and a few rows: the list had it all, and "Play next | Add to queue" none.
    @Test @Config(qualifiers = "w915dp-h384dp-land-xxhdpi") fun sidewaysTheListGivesWayNotTheFoot() {
        show(SheetAsk("Blue Hour", "Mara Voss", (1..12).map { SheetEntry("Row $it") {} } + SheetEntry("Play next") {} + SheetEntry("Add to queue") {}))
        val foot = compose.onNode(hasText("Play next"), useUnmergedTree = true).getBoundsInRoot()
        assertTrue("whole and on the screen: $foot", foot.bottom - foot.top > 12.dp && foot.bottom < 384.dp)
        assertTrue("the list still has room", compose.onNodeWithTag("sheet-list", useUnmergedTree = true).getBoundsInRoot().let { it.bottom - it.top } > 96.dp)
        assertTrue("and says it can be scrolled", bar() != null)
    }
}
