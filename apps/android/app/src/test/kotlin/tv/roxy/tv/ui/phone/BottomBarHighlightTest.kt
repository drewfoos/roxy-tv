package tv.roxy.tv.ui.phone

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.ui.phone.music.MusicLook
import kotlin.math.abs

/**
 * The shows' bottom bar while the music's bar lies on it: it wears the music's colours and
 * its mark of the tab the app is on, a pill behind the icon (MusicBottomBar's). The song's
 * accent alone was the mark, and on many covers it is close to the bar's own colour: no
 * tab looked chosen (Drew 2026-12-18, "otherwise there's no highlight"). Drawn for real, and
 * read back pixel by pixel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BottomBarHighlightTest {
    @get:Rule val compose = createComposeRule()

    /** A warm cover's colours (the one ListBarTest uses). */
    private val look = MusicLook(Color(0xFF9A4A32))

    private fun near(a: Int, b: Int) = listOf(16, 8, 0).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) <= 3 }

    @Test fun inTheMusicsColoursTheTabTheAppIsOnStandsOnTheMusicsPill() {
        compose.setContent { PhoneTheme { BottomBar(Tab.Discover, "Drew", null, look = look, onSelect = {}) } }
        val bar = compose.onNodeWithTag("bar-in-music-colours", useUnmergedTree = true).getBoundsInRoot()
        val pixels = compose.onNodeWithTag("bar-in-music-colours", useUnmergedTree = true).captureToImage().toPixelMap()
        val density = compose.density.density
        // A point beside a tab's icon, inside the box its pill fills (54 wide, the icon 26 in its middle).
        fun besideIcon(label: String): Int {
            val icon: Rect = compose.onNodeWithContentDescription(label, useUnmergedTree = true).getBoundsInRoot().let {
                Rect(it.left.value, it.top.value, it.right.value, it.bottom.value)
            }
            val x = ((icon.left - 8f - bar.left.value) * density).toInt()
            val y = (((icon.top + icon.bottom) / 2f - bar.top.value) * density).toInt()
            return pixels[x, y].toArgb()
        }
        val chosen = besideIcon("Discover")
        val other = besideIcon("Home")
        assertTrue("the tab the app is on stands on the pill: ${Integer.toHexString(chosen)} vs ${Integer.toHexString(look.pill.toArgb())}", near(chosen, look.pill.toArgb()))
        assertTrue("another tab stands on the bar: ${Integer.toHexString(other)}", near(other, look.bar.toArgb()))
        assertTrue("and the two can be told apart", !near(look.pill.toArgb(), look.bar.toArgb()))
        compose.onAllNodes(hasTestTag("tab-pill"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun inItsOwnColoursTheBarIsAsItWas() {
        compose.setContent { PhoneTheme { BottomBar(Tab.Discover, "Drew", null, onSelect = {}) } }
        compose.onAllNodes(hasTestTag("tab-pill"), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("bar-in-its-own-colours", useUnmergedTree = true).assertExists()
    }

    @Test fun theAccountTabTooWhenItIsTheOneOpen() {
        compose.setContent { PhoneTheme { BottomBar(Tab.Account, "Drew", null, look = look, onSelect = {}) } }
        compose.onAllNodes(hasTestTag("tab-pill"), useUnmergedTree = true).assertCountEquals(1)
        assertEquals(1, compose.onAllNodes(hasTestTag("tab-pill"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
