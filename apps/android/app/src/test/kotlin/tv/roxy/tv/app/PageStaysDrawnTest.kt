package tv.roxy.tv.app

import android.content.pm.PackageManager
import android.graphics.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.MainActivity

/**
 * The page is drawn whole whatever the window's focus.
 *
 * With a video playing, the window losing the focus is all the app hears of the Home
 * gesture that makes it the floating window, and for a while the whole page was made
 * see-through on that word, so that the video alone flew to its corner. A screenshot, the
 * notification shade and the swipe to the recent apps say the same word: each of them
 * showed a video over nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageStaysDrawnTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** A corner of the window, a moment on: the page's own colour, or nothing where the page was taken away. */
    private fun corner(): Color {
        // With the clock in the test's hands a state written from here is not seen until it is announced.
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(300)
        val px = compose.onRoot().captureToImage().toPixelMap()
        return px[4, px.height - 4]
    }

    @Test fun losingTheFocusWithAVideoPlayingTakesNothingOfThePageAway() {
        // The app opens on its splash, which never stands still: the clock is the test's.
        compose.mainClock.autoAdvance = false
        val activity = compose.activity
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        val page = Any()
        compose.runOnUiThread {
            activity.claimPip(page) {}
            activity.updatePip(page, true, Rect(0, 100, 720, 505))
        }
        val before = corner()
        assertEquals("the page paints its own ground: $before", 1f, before.alpha)

        compose.runOnUiThread { activity.onWindowFocusChanged(false) }
        assertTrue("the app takes that as maybe being left", activity.pipLeaving)
        assertEquals("and the page is as it was", before, corner())
    }
}
