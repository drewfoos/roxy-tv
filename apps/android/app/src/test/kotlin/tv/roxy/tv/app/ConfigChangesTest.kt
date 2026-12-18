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
    )

    private fun missing(activity: Class<*>): List<String> {
        val info = context.packageManager.getActivityInfo(ComponentName(context, activity), 0)
        return handled.filter { (_, flag) -> info.configChanges and flag == 0 }.keys.toList()
    }

    @Test fun thePhonesPagesAreNotRebuiltUnderAVideo() = assertEquals(emptyList<String>(), missing(MainActivity::class.java))

    @Test fun theTvsPlayerIsNotRebuiltUnderAVideo() = assertEquals(emptyList<String>(), missing(PlayerActivity::class.java))
}
