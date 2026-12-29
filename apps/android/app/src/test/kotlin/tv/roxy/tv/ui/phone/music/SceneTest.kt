package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The player's moving scenes, drawn for real: they fill their place though they are drawn small, and stand still under a menu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneTest {
    @get:Rule val compose = createComposeRule()

    private val menu = mutableStateOf(false)

    private fun scene(kind: String) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // (Sides that are no whole number of the small picture's pixels: 407 by 603.)
            Box(Modifier.testTag("page").width(203.5.dp).height(301.5.dp).background(Color.Red)) {
                PlayerBackdrop(kind, null, MusicLook(Color(0xFF4A78C8)), { Shade(0f, 0f) }, moves = false, held = { menu.value })
            }
        }
        go(400)
    }

    private fun go(ms: Int) = repeat(ms / 50) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(50)
    }

    private fun picture(): IntArray = compose.onNodeWithTag("page").captureToImage().asAndroidBitmap().let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } }

    /** How much two pictures differ: the mean of their pixels' differences, of 255. */
    private fun apart(a: IntArray, b: IntArray): Double {
        fun of(p: Int, q: Int, by: Int) = kotlin.math.abs(((p shr by) and 0xFF) - ((q shr by) and 0xFF))
        return a.indices.sumOf { i -> (of(a[i], b[i], 16) + of(a[i], b[i], 8) + of(a[i], b[i], 0)) / 3.0 } / a.size
    }

    @Test fun theLightsFillTheirPlace() = fills("lights")
    @Test fun theDiscsFillTheirPlace() = fills("bokeh")

    private fun fills(kind: String) {
        scene(kind)
        val red = picture().count { ((it shr 16) and 0xFF) > 200 && ((it shr 8) and 0xFF) < 60 && (it and 0xFF) < 60 }
        assertEquals("nothing of the page shows at an edge", 0, red)
    }

    @Test fun underAMenuTheSceneStandsAndGoesOnFromThereAfterIt() {
        scene("lights")
        val before = picture()
        go(1500)
        assertTrue("it moves", apart(before, picture()) > 0.2)
        menu.value = true
        go(300)
        val under = picture()
        go(3000)
        assertEquals("not a pixel of it", 0.0, apart(under, picture()), 0.0)
        menu.value = false
        go(200)
        val after = picture()
        // From where it stood: about 1 of 255 in this fifth of a second; run on unseen for those three seconds it is 9 away.
        assertTrue("on from there: ${apart(under, after)}", apart(under, after) in 0.01..3.0)
        go(1500)
        assertTrue(apart(under, picture()) > 5.0)
    }
}
