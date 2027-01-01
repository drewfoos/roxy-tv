package tv.roxy.tv.ui.phone

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

/**
 * Which way up the app is, and whether it is the app that says so.
 *
 * On a phone its pages are upright and a video turns the screen: fullscreen IS the window
 * lying sideways. On a tablet, or a fold that is open, Android 16 does not heed what an app
 * asks of the screen, and in a window beside another app no Android does. Going by the
 * window alone, a video opened on a tablet lying on its side was in fullscreen for good:
 * neither its button nor Back led out of it. So there the pages lie as the device does, and
 * fullscreen is the player page's own doing.
 */
internal object Turning {
    /** From this smallest width (dp) on, a screen is a tablet's to Android. */
    const val BIG = 600

    fun big(smallestDp: Float): Boolean = smallestDp >= BIG

    /** What the app asks of the screen while nothing plays in it. */
    fun resting(big: Boolean): Int = if (big) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
}

/** Whether the device's screen is a big one. Of the screen the window is on, not of the window: a picture-in-picture window is small anywhere. */
@Suppress("DEPRECATION")
internal fun Activity.onBigScreen(): Boolean {
    val (w, h) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
    else DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
    return Turning.big(minOf(w, h) / resources.displayMetrics.density)
}

/** The same for a page; asked again when the screen changes (a fold opens). */
@Composable
internal fun onBigScreen(): Boolean {
    val activity = LocalContext.current.findActivity()
    return remember(activity, LocalConfiguration.current) { activity?.onBigScreen() == true }
}

/** Whether the window turns when the app asks for it. (The picture-in-picture window counts as "multi-window" too; there nothing is asked.) */
internal fun Activity.turnsWhenAsked(): Boolean = !onBigScreen() && (!isInMultiWindowMode || isInPictureInPictureMode)
