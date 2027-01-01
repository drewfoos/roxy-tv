package tv.roxy.tv.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs

/** How much more sideways than up or down a finger must go to slide after all, once it has gone up or down. */
private const val CLEARLY_SIDEWAYS = 2f

/**
 * A finger that slides a line sideways: the video's seek bar, the song's line. From its first
 * real move to its lift the finger is the line's alone, wherever it goes. Both lie on a page
 * that a swipe down puts away, and the foundation's own sideways drag leaves the page every
 * move that has nothing sideways in it: a slide that strayed straight down put the player
 * away under the finger (the owner, 2027-01-01).
 *
 * One that goes up or down first moves nothing, and still does not reach the page; it slides
 * once it goes clearly sideways. A touch that does not move is left to whoever takes presses.
 *
 * [onSlide] has the finger and how far it went since the last time, without the first bit
 * that only told a slide from a press. [onEnd] comes after every touch, with whether a finger
 * that slid was lifted: not so for a press, or a touch the system took away.
 */
internal suspend fun PointerInputScope.detectSlides(onDown: () -> Unit = {}, onEnd: (letGo: Boolean) -> Unit, onSlide: (finger: PointerInputChange, by: Float) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        // (A mouse does not shake: the page would follow it from its first pixel, and so does the line.)
        val slop = if (down.type == PointerType.Mouse) 0f else viewConfiguration.touchSlop
        var way = Offset.Zero // gone since the touch, or since it was last found to go up or down
        var ours = false
        var slides = false
        var letGo = false
        onDown()
        try {
            while (true) {
                val event = awaitPointerEvent()
                val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                if (finger.isConsumed) break // taken away
                val by = finger.positionChange() // (nothing any more once it is consumed)
                if (ours) event.changes.forEach { it.consume() }
                if (!finger.pressed) { letGo = slides; break }
                if (slides) { onSlide(finger, by.x); continue }
                way += by
                val far = way.getDistance()
                if (far == 0f || far < slop) continue
                slides = abs(way.x) > abs(way.y) * (if (ours) CLEARLY_SIDEWAYS else 1f)
                ours = true
                event.changes.forEach { it.consume() }
                if (slides) onSlide(finger, way.x * (1 - slop / far))
                way = Offset.Zero
            }
        } finally {
            onEnd(letGo)
        }
        // Another finger that is still down does not get to the page either.
        if (ours) while (currentEvent.changes.any { it.pressed }) awaitPointerEvent().changes.forEach { it.consume() }
    }
}
