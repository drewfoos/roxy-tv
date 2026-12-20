package tv.roxy.tv.player

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The video's sound turned down under another app's short sound (a navigation prompt, a
 * notification) and back up after it: Android tells the player it "can duck".
 *
 * It was one step to mpv's volume 40 and one step back. mpv's volume is cubic (40 is 0.064
 * of the level: -24 dB, measured in the Kodi audit of 2026-12-19) and is taken at once, so
 * the sound dropped to almost nothing between two samples and jumped back the same way.
 * Android's own duck, and Media3's, go to a fifth of the level (-14 dB) over a ramp: so does
 * this, in a few small steps. (Sound sent to a soundbar as a stream has no volume here and
 * is not turned at all, as before.)
 */
internal object Duck {
    const val FULL = 100
    /** mpv's volume for a fifth of the level: 0.58 cubed is 0.195 (-14.2 dB). */
    const val LOW = 58
    /** A ramp's steps, and the time between two of them: a quarter of a second from full to low. */
    const val STEPS = 6
    const val STEP_MS = 40L

    /**
     * The volumes to set one after another to go from [from] to [to], the last of them [to]:
     * steps of the size that takes [STEPS] from full to low (about 2.4 dB each), so a ramp
     * begun from part of the way (a duck that ends before the sound was all the way down)
     * is as steep and shorter. Nothing when it is there already.
     */
    fun ramp(from: Int, to: Int): List<Int> {
        if (from == to) return emptyList()
        val step = (FULL - LOW).toDouble() / STEPS
        val count = (abs(to - from) / step).let { n -> if (n - n.toInt() > 0.01) n.toInt() + 1 else n.toInt() }.coerceAtLeast(1)
        return (1..count).map { i -> if (i == count) to else (from + (to - from) * i.toDouble() / count).roundToInt() }
    }
}
