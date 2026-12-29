package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.tv.TvMusicMenu

/**
 * A list opened from a menu stands where the menu stood: its top does not move, whatever
 * its length. (The owner, 2026-12-29: the menus "seem to jump" when the backgrounds are
 * opened from the player's: the shorter list was put in the middle of the screen anew.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class SheetPlaceTest {
    @get:Rule val compose = createComposeRule()

    private val sheet = SheetHost()
    private fun rows(n: Int, title: String) = SheetAsk(title, "A line", (1..n).map { SheetEntry("Row $it") {} })
    private fun box(tag: String): Rect = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot

    private fun opens(first: Int, then: Int, list: String): Pair<Rect, Rect> {
        sheet.show(SheetAsk("Blue Hour", "Mara Voss", (1..first).map { SheetEntry("Row $it") {} } + SheetEntry("Background") { sheet.show(rows(then, "Background")) }))
        compose.waitForIdle()
        val menu = box(list)
        sheet.choose(sheet.ask!!.entries.last())
        compose.waitForIdle()
        return menu to box(list)
    }

    @Test fun aListOpenedFromThePhonesMenuKeepsItsTop() {
        compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        val (menu, list) = opens(first = 9, then = 4, list = "sheet-list")
        assertEquals("its top", menu.top, list.top, 0.6f)
        assertTrue("and it is as long as it needs", list.height < menu.height)
        // Closed, and another opened: in the middle again.
        sheet.close()
        compose.waitForIdle()
        sheet.show(rows(4, "Sort"))
        compose.waitForIdle()
        assertTrue(box("sheet-list").top > list.top + 100)
    }

    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    @Test fun aListOpenedFromTheTvsMenuKeepsItsTop() {
        compose.setContent { TvMusicMenu(sheet) }
        val (menu, list) = opens(first = 9, then = 4, list = "music-menu")
        assertEquals("its top", menu.top, list.top, 0.6f)
        assertTrue(list.height < menu.height)
    }

    @Test fun aLongerOneGoesUpAsFarAsItNeeds() {
        val tall = mutableStateOf(100.dp)
        compose.setContent {
            val place = remember { SheetPlace() }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Box(Modifier.keepsItsTop(place).testTag("window").width(50.dp).height(tall.value)) }
        }
        compose.waitForIdle()
        val d = compose.density.density
        assertEquals("in the middle", (915 - 100) / 2 * d, box("window").top, d)
        tall.value = 700.dp
        compose.waitForIdle()
        assertEquals("its foot at the screen's", 915 * d, box("window").bottom, d)
        tall.value = 60.dp
        compose.waitForIdle()
        assertEquals("back where the first one's top was", (915 - 100) / 2 * d, box("window").top, d)
    }
}
