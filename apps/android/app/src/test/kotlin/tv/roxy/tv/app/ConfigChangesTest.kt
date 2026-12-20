package tv.roxy.tv.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.MainActivity
import tv.roxy.tv.player.PlayerActivity

/**
 * The two activities that hold a player (the phone's pages, the TV's player) take the
 * changes that come in the middle of a video themselves instead of being rebuilt: a dark
 * theme switched on at sunset (uiMode), a keyboard, game pad or remote that presents as a
 * keyboard connecting (keyboard, navigation), the display size changed (density). Seen on
 * the emulator: `cmd uimode night yes` under a playing episode destroyed and reopened mpv,
 * the sound back 1.9 s later; a stream reopens over the network and a conversion restarts
 * on the server. The app has no night resources and reads none of these itself, so nothing
 * needed the rebuild. The device check: the same switch under a video leaves no
 * "mpv destroyed" in the log.
 *
 * Also the colour mode (Kodi #15889, #24710: a display, or a television behind an AV
 * receiver, that changes the HDR or wide-gamut capability it reports closed Kodi's player
 * activity), and a touchscreen coming or going.
 *
 * And the system's font size, its language (and with it the direction words run in) and
 * the bold text switch (six-area audit L9: `settings put system font_scale 1.15` under a
 * playing episode destroyed mpv and brought the video back paused, up to 10 s earlier).
 * Compose reads the font size from the configuration as it changes (the view's density
 * carries it), the words of the pages are the app's own, and Compose has no use for the
 * bold switch: a rebuild gave nothing but the stop. The device check: Settings, Font size
 * one step up and back while a video plays: it plays on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigChangesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val handled = mapOf(
        "uiMode" to ActivityInfo.CONFIG_UI_MODE,
        "keyboard" to ActivityInfo.CONFIG_KEYBOARD,
        "keyboardHidden" to ActivityInfo.CONFIG_KEYBOARD_HIDDEN,
        "navigation" to ActivityInfo.CONFIG_NAVIGATION,
        "density" to ActivityInfo.CONFIG_DENSITY,
        "orientation" to ActivityInfo.CONFIG_ORIENTATION,
        "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
        "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
        "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT,
        "colorMode" to ActivityInfo.CONFIG_COLOR_MODE,
        "touchscreen" to ActivityInfo.CONFIG_TOUCHSCREEN,
        "fontScale" to ActivityInfo.CONFIG_FONT_SCALE,
        "locale" to ActivityInfo.CONFIG_LOCALE,
        "layoutDirection" to ActivityInfo.CONFIG_LAYOUT_DIRECTION,
        "fontWeightAdjustment" to ActivityInfo.CONFIG_FONT_WEIGHT_ADJUSTMENT,
    )

    private fun missing(activity: Class<*>): List<String> {
        val info = context.packageManager.getActivityInfo(ComponentName(context, activity), 0)
        return handled.filter { (_, flag) -> info.configChanges and flag == 0 }.keys.toList()
    }

    @Test fun thePhonesPagesAreNotRebuiltUnderAVideo() = assertEquals(emptyList<String>(), missing(MainActivity::class.java))

    @Test fun theTvsPlayerIsNotRebuiltUnderAVideo() = assertEquals(emptyList<String>(), missing(PlayerActivity::class.java))
}
