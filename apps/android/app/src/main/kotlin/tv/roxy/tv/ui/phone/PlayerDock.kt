package tv.roxy.tv.ui.phone

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp

/** What the player plays: the episode page's arguments. [key] makes each opening a player of its own. */
data class DockRequest(val id: String, val title: String, val fromStart: Boolean = false, val startMs: Long = -1, val key: Int = 0)

/**
 * The player's place in the phone app. It is not a page among the others but a layer over
 * them, the way YouTube's is: open, it covers the app; swiped down (or Back) it is docked
 * as a small floating picture and the pages under it are used as before, the video playing
 * on; tapped there it opens again; closed, it is gone and the playing ends.
 *
 * It was a page: leaving it for anything else (the show's page, a search, Home) ended
 * the video.
 */
@Stable
class PlayerDock(request: DockRequest? = null, mini: Boolean = false) {
    var request: DockRequest? by mutableStateOf(request)
        private set

    /** Docked as the floating picture (true) or open over the app (false). Only means something while [request] is set. */
    var mini: Boolean by mutableStateOf(mini)
        private set

    private var keys = request?.key ?: 0

    /** The key of an opening that came over pages in use (not in place of an open player): that one comes up from below. */
    private var risingKey = -1

    val isOpen: Boolean get() = request != null

    /** Plays [id] in the open player: another opening is another player (the one before it ends). */
    fun open(id: String, title: String, fromStart: Boolean = false, startMs: Long? = null) {
        val overPages = request == null || mini
        request = DockRequest(id, title, fromStart, startMs ?: -1, ++keys)
        if (overPages) risingKey = keys
        mini = false
    }

    /**
     * Whether the player of [key] is to come up from below the screen: once, for an opening
     * over pages that were in use. A player that takes an open one's place (the next
     * episode's row) is simply there, and so is one restored with the app.
     */
    fun rises(key: Int): Boolean = (risingKey == key).also { if (it) risingKey = -1 }

    fun minimize() { if (request != null) mini = true }
    fun expand() { if (request != null) mini = false }
    fun close() { request = null; mini = false }

    companion object {
        /** Kept across the activity being made again (the system ended the app in the background): the player comes back as it was. */
        val Saver: Saver<PlayerDock, Any> = listSaver(
            save = { d -> d.request?.let { listOf(it.id, it.title, it.fromStart, it.startMs, it.key, d.mini) } ?: emptyList() },
            restore = { l -> if (l.isEmpty()) PlayerDock() else PlayerDock(DockRequest(l[0] as String, l[1] as String, l[2] as Boolean, l[3] as Long, l[4] as Int), l[5] as Boolean) },
        )
    }
}

/** A box on the screen, in pixels. */
data class DockFrame(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val centreX: Float get() = x + w / 2f
    val centreY: Float get() = y + h / 2f
    fun movedBy(dx: Float, dy: Float): DockFrame = copy(x = x + dx, y = y + dy)
}

/** The room the docked picture has: the screen less what stands at its edges (the status bar, the bottom bar, the keyboard). */
data class DockRoom(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** The corner the docked picture rests in. */
enum class DockCorner(val atTop: Boolean, val atStart: Boolean) {
    TopStart(true, true), TopEnd(true, false), BottomStart(false, true), BottomEnd(false, false);

    companion object {
        fun of(atTop: Boolean, atStart: Boolean): DockCorner = entries.first { it.atTop == atTop && it.atStart == atStart }
    }
}

/**
 * Where the picture is while the player is open, docked and between the two. The way
 * between is one number, 0 (open) to 1 (docked): the finger moves it, and letting go
 * settles it.
 *
 * The docked picture is YouTube's, measured on a phone (1440 px wide at 3.5 px a dp, app
 * version 21.47): a card 692 px wide (48% of the screen), 28 px (8 dp) from the screen's
 * edge and 30 px (8 dp) above the bottom bar, its corners rounded by 28 px (8 dp); pause at its upper
 * left and close at its upper right, each 85 px (24 dp) in from the edges; a thin line of
 * progress along its foot. It rests in the lower right corner and can be dragged to any
 * of the four; tapped, it opens; dragged down it comes back (only its close button ends it).
 */
object DockLayout {
    /** The docked picture's width, as a share of the screen's. */
    const val MINI_WIDTH = 0.48f

    /** Its distance from the edges of its room. */
    val Margin = 8.dp

    /** How round its corners are. */
    val Radius = 8.dp

    /** Its buttons: how far their centres are in from the card's edges, and their size. */
    val ButtonInset = 24.dp
    val ButtonSize = 24.dp

    /** A fling faster than this (dp a second) settles the way it goes, wherever it was let go. */
    const val FLING_DP_PER_S = 500f

    /** How far ahead (seconds) a thrown card is looked for when its corner is chosen. */
    const val THROW_S = 0.15f

    /** The widest screen (dp) the docked picture goes by: on a tablet it is a card in a corner too, not half the page. */
    val MiniOf = 640.dp

    /** The player's page beside the picture: this much of the screen, and no narrower or wider than a phone's page (dp). */
    const val BESIDE = 0.34f
    val BesideLeast = 340.dp
    val BesideMost = 420.dp

    /**
     * How wide the player's page is beside the picture, or 0 where it stands under it, which
     * is anywhere but on a big screen lying on its side: there the picture at the screen's
     * width left the page a strip at the foot. [dp]: pixels to a dp.
     */
    fun beside(screenW: Float, screenH: Float, top: Float, aspect: Float, dp: Float): Float {
        val under = screenH - top - screenW / aspect.coerceAtLeast(0.1f)
        if (screenW <= screenH || screenW < 800f * dp || under >= screenH * 0.35f) return 0f
        return (screenW * BESIDE).coerceIn(BesideLeast.value * dp, BesideMost.value * dp)
    }

    /**
     * The open player's picture: the screen's width under the status bar, as tall as its
     * shape makes it; with the page [beside] it, the width that leaves (and no taller than the screen).
     */
    fun open(screenW: Float, top: Float, aspect: Float, screenH: Float = Float.MAX_VALUE, beside: Float = 0f): DockFrame {
        val shape = aspect.coerceAtLeast(0.1f)
        val room = screenW - beside
        if (beside == 0f) return DockFrame(0f, top, room, room / shape)
        val w = minOf(room, (screenH - top) * shape)
        return DockFrame((room - w) / 2f, top, w, w / shape)
    }

    /** The docked picture: [MINI_WIDTH] of the screen wide, of the picture's own shape, [margin] inside the [corner] of its [room]. */
    fun mini(corner: DockCorner, screenW: Float, room: DockRoom, margin: Float, aspect: Float): DockFrame {
        val w = screenW * MINI_WIDTH
        val h = w / aspect.coerceAtLeast(0.1f)
        val x = if (corner.atStart) room.left + margin else room.right - margin - w
        val y = if (corner.atTop) room.top + margin else room.bottom - margin - h
        return DockFrame(x, y, w, h)
    }

    /**
     * The picture [p] of the way from [open] to [mini] (clamped to the way's ends). It
     * shrinks and goes down evenly; sideways it starts late, so the first part of the way
     * it shrinks about its own middle, and only then heads for its corner.
     */
    fun between(open: DockFrame, mini: DockFrame, p: Float): DockFrame {
        val t = p.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float, by: Float) = a + (b - a) * by
        val w = mix(open.w, mini.w, t)
        val h = mix(open.h, mini.h, t)
        val centreX = mix(open.centreX, mini.centreX, t * t)
        return DockFrame(centreX - w / 2f, mix(open.y, mini.y, t), w, h)
    }

    /** How far a finger moves between open and docked: the way of the picture's upper edge. */
    fun travel(open: DockFrame, mini: DockFrame): Float = kotlin.math.abs(mini.y - open.y).coerceAtLeast(1f)

    /**
     * Where a drag let go at [p] moving at [velocity] (pixels a second, towards docked
     * positive) settles: docked (1) or open (0). A fling decides by its direction; a slow
     * release by which end is nearer.
     */
    fun settle(p: Float, velocity: Float, flingPx: Float): Float = when {
        velocity > flingPx -> 1f
        velocity < -flingPx -> 0f
        p >= 0.5f -> 1f
        else -> 0f
    }

    /**
     * The corner a docked picture let go at [frame], moving at ([vx], [vy]) pixels a
     * second, comes to rest in: the one nearest to where it is heading.
     */
    fun cornerFor(frame: DockFrame, vx: Float, vy: Float, room: DockRoom): DockCorner {
        val x = frame.centreX + vx * THROW_S
        val y = frame.centreY + vy * THROW_S
        return DockCorner.of(atTop = y < (room.top + room.bottom) / 2f, atStart = x < (room.left + room.right) / 2f)
    }

    /** The page under the open picture is gone a third of the way down. */
    fun pageAlpha(p: Float): Float = (1f - p / 0.35f).coerceIn(0f, 1f)

    /** The ground behind the open player thins out all the way, so the app shows through as the player goes down. */
    fun groundAlpha(p: Float): Float = (1f - p).coerceIn(0f, 1f)

    /** The corners round off over the first half of the way. */
    fun rounding(p: Float): Float = (p * 2f).coerceIn(0f, 1f)

    /** The docked picture's own parts (its buttons, its line of progress) come in over the last tenth of the way. */
    fun cardAlpha(p: Float): Float = ((p - 0.9f) * 10f).coerceIn(0f, 1f)
}
