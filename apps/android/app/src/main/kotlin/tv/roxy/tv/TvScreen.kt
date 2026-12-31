package tv.roxy.tv

import android.content.Context
import android.content.res.Configuration
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.activity.ComponentActivity

/** What the TV's pages are laid out for. */
private const val TV_WIDTH_DP = 960
private const val TV_HEIGHT_DP = 540

/**
 * How many dots an inch a TV of [width] x [height] pixels is drawn at: what makes it 960x540
 * dp, so that the page is the same on every TV, a small one of 720 lines and a large one in 4K.
 *
 * Android TV has it so by itself (320 at 1080 lines). A box or a projector may say anything:
 * one that says 240 at 1080 lines, as a tablet would, had every word and picture a quarter
 * smaller, holes between the posters and lists that began in the middle of the page.
 */
internal fun tvDpi(width: Int, height: Int): Int =
    minOf(maxOf(width, height) * 160 / TV_WIDTH_DP, minOf(width, height) * 160 / TV_HEIGHT_DP)

/**
 * The screen's own size. Asked of the application's context, never of a page's: Android's
 * display service reads the resources of the page it is asked for, and a page whose resources
 * were read takes no scale any more ("getResources() has already been called": the app ended
 * at its start on every screen this is for, on a real Android only).
 */
private fun screen(context: Context): Point? = Point().also {
    @Suppress("DEPRECATION")
    (context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(it)
}.takeIf { it.x > 0 && it.y > 0 }

private fun tvDpi(context: Context): Int? = screen(context)?.let { tvDpi(it.x, it.y) }

/** What a TV's pages are drawn at, for what is worked out away from a page (the pictures read ahead). */
internal fun tvDensity(context: Context): Float = tvDpi(context)?.let { it / 160f } ?: context.resources.displayMetrics.density

/**
 * This page at the TV's own scale (see [tvDpi]), from its beginning: words, pictures, dialogs
 * and menus alike. Called as the activity gets its context, before anything reads it. What it
 * is drawn at, or null: a phone, or a TV that says the right thing by itself.
 */
internal fun ComponentActivity.drawAsTv(base: Context): Int? {
    if (!isTelevision(base)) return null
    val s = screen(base) ?: return null
    val dpi = tvDpi(s.x, s.y)
    if (dpi == base.resources.configuration.densityDpi) return null
    fun dp(px: Int) = px * 160 / dpi
    applyOverrideConfiguration(Configuration().apply {
        densityDpi = dpi
        // (Its pages lie on their side, whatever way up the box starts.)
        screenWidthDp = dp(maxOf(s.x, s.y))
        screenHeightDp = dp(minOf(s.x, s.y))
        smallestScreenWidthDp = dp(minOf(s.x, s.y))
    })
    return dpi
}

/** The screen is another one than the page was made for (the box was put on another TV). */
internal fun ComponentActivity.onAnotherTv(): Boolean =
    isTelevision(this) && tvDpi(this).let { it != null && it != resources.configuration.densityDpi }
