package tv.roxy.tv.music

import android.os.Handler
import android.os.Looper

/**
 * Music on a TV plays while Roxy is what the TV shows: Home pressed, or another app
 * opened, it played on under whatever came next, with nothing on the screen to stop it by.
 * (On a phone it plays on: that is how a phone is listened to.)
 *
 * The TV's screensaver takes the app off the screen too, and nobody left: the music plays
 * on under it, and is paused only when it ends in something else than the app.
 *
 * Main thread only.
 */
class WhileOpen(private val main: Handler = Handler(Looper.getMainLooper())) {
    private var screens = 0
    private var screensaver = false

    /** Told once the app was left: the music's player, on a TV, while there is one. */
    var left: (() -> Unit)? = null

    /** One of the app's screens is there, or gone. */
    fun setForeground(on: Boolean) { screens = (screens + if (on) 1 else -1).coerceAtLeast(0); lookSoon() }
    fun screensaver(on: Boolean) { screensaver = on; lookSoon() }

    private val away get() = screens == 0 && !screensaver
    private val look = Runnable { if (away) left?.invoke() }
    private fun lookSoon() {
        main.removeCallbacks(look)
        if (away) main.postDelayed(look, LEFT_MS)
    }

    companion object {
        /** The screensaver says that it is there a moment after the app is gone, and one of the app's screens takes the place of another. */
        const val LEFT_MS = 700L
    }
}
