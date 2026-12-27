package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.Side
import tv.roxy.tv.ui.phone.Tab
import kotlin.math.abs

/**
 * The pictures that stand in a row are as large as one another (the owner, 2026-12-27:
 * "icons on home bar for music feel like they are different size"). The account's was 24 dp
 * across beside icons of 17, and the lists' lines were three quarters as tall as the house
 * beside them. Measured on what is drawn, not on the box it is drawn in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h2600dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicIconSizeTest {
    @get:Rule val compose = createComposeRule()

    /** How wide and how high what is drawn is, in pixels: all that differs from the ground at the picture's corner. */
    private fun drawn(p: PixelMap, fromX: Int = 0, untilX: Int = p.width, untilY: Int = p.height): Pair<Int, Int> {
        val ground = p[fromX, 0]
        var l = Int.MAX_VALUE; var r = -1; var t = Int.MAX_VALUE; var b = -1
        for (y in 0 until untilY) for (x in fromX until untilX) {
            val c = p[x, y]
            if (abs(c.red - ground.red) + abs(c.green - ground.green) + abs(c.blue - ground.blue) < 0.3f) continue
            if (x < l) l = x
            if (x > r) r = x
            if (y < t) t = y
            if (y > b) b = y
        }
        return r - l + 1 to b - t + 1
    }

    @Test fun theIconsOfABarAndOfHomesHeadFillTheirBoxAlike() {
        val icons = mapOf("home" to MusicIcons.Home, "library" to MusicIcons.Library, "playlists" to MusicIcons.Playlists, "search" to MusicIcons.Search, "chart" to MusicIcons.Chart, "sliders" to MusicIcons.Sliders)
        compose.setContent { Column { for ((name, icon) in icons) Box(Modifier.size(96.dp).background(Color.Black).testTag(name)) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(96.dp)) } } }
        for (name in icons.keys) {
            val p = compose.onNodeWithTag(name).captureToImage().toPixelMap()
            val (w, h) = drawn(p).let { (w, h) -> w * 24f / p.width to h * 24f / p.height }
            assertTrue("$name is $w wide of 24", w in 17.2f..18.9f)
            assertTrue("$name is $h high of 24", h in 17.2f..18.9f)
        }
    }

    @Test fun onTheMusicsBarNoTabStandsOutTheAccountsPictureEither() {
        val tabs = Side.Music.tabs
        // None of them is the one the app is on: its pill would be measured.
        compose.setContent { PhoneTheme { Box(Modifier.testTag("bar")) { MusicBottomBar(tabs, null, profileName = "Ann", avatarUrl = null, onSelect = {}) } } }
        val p = compose.onNodeWithTag("bar").captureToImage().toPixelMap()
        val d = compose.density.density
        val each = p.width / tabs.size
        // The picture's part of a tab, over its name.
        val sizes = tabs.mapIndexed { i, tab -> tab to drawn(p, i * each, (i + 1) * each, untilY = (33 * d).toInt()).let { (w, h) -> maxOf(w, h) / d } }
        for ((tab, size) in sizes) assertTrue("$tab is $size dp: $sizes", size in 18.5f..21.5f)
        assertTrue("the account's too", sizes.any { it.first == Tab.Account })
    }
}
