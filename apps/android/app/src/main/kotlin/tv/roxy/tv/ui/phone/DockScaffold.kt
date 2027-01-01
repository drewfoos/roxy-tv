package tv.roxy.tv.ui.phone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import kotlin.math.roundToInt

/** How the picture settles at either end of its way, and the docked card in its corner: quick, with no bounce to speak of. */
private val DockSettle = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 320f)
private val CornerSettle = spring<Offset>(dampingRatio = 0.82f, stiffness = 380f)

/**
 * The docked player's moving parts: how far it is between open and docked, the corner the
 * docked picture rests in and how far a finger has moved it from there, and its ways in
 * and out. Not saved: a player that comes back with the app is where [PlayerDock] says.
 */
@Stable
internal class DockMotion(mini: Boolean, rising: Boolean = false) {
    /** The way between open (0) and docked (1). */
    val progress = Animatable(if (mini) 1f else 0f)

    /** The corner the docked picture rests in, and how far it is from there (pixels): changed together, so no frame sees one without the other. */
    var corner by mutableStateOf(DockCorner.BottomEnd)
        private set
    var moved by mutableStateOf(Offset.Zero)
        private set

    /** An opening player's way up from below the screen: 1 when it is there. */
    val risen = Animatable(if (rising) 0f else 1f)

    /** A closing card's way out of the screen: 0 until it is closed. */
    val gone = Animatable(0f)

    /** Where things were at the last layout: the gestures go by these. */
    internal var open = DockFrame(0f, 0f, 1f, 1f)
    internal var rest = DockFrame(0f, 0f, 1f, 1f)
    internal var room = DockRoom(0f, 0f, 1f, 1f)
    internal var screenW = 1f
    internal var margin = 0f
    internal var aspect = 16f / 9f

    private var landing: Job? = null

    /** The docked picture follows a finger. */
    fun dragBy(by: Offset) {
        landing?.cancel()
        moved += by
    }

    /** Let go at ([vx], [vy]) pixels a second: it comes to rest in the corner it is heading for. */
    fun land(scope: CoroutineScope, vx: Float, vy: Float) {
        val at = rest.movedBy(moved.x, moved.y)
        val to = DockLayout.cornerFor(at, vx, vy, room)
        val target = DockLayout.mini(to, screenW, room, margin, aspect)
        corner = to
        moved = Offset(at.x - target.x, at.y - target.y)
        landing?.cancel()
        landing = scope.launch {
            animate(Offset.VectorConverter, moved, Offset.Zero, Offset(vx, vy), CornerSettle) { value, _ -> moved = value }
        }
    }

    /** Open again: the next docking starts from the lower corner, as YouTube's does. */
    fun home() {
        landing?.cancel()
        corner = DockCorner.BottomEnd
        moved = Offset.Zero
    }

    /** The docked card leaves the screen; then it can be closed. */
    suspend fun leave() { gone.animateTo(1f, tween(160, easing = FastOutSlowInEasing)) }
}

private enum class DockSlot { Ground, Page, Video, Card }

/**
 * The player as a layer over the app: the [video], with either its [page] under it and the
 * app covered (open), or alone as a small floating [card] with the app in use around it
 * (docked), or as the whole window ([full]: fullscreen, the picture-in-picture window).
 *
 * The video keeps its place in the tree through all of it: only its box changes, which is
 * all a change of state costs the player (see PictureSurface).
 *
 * Open, a drag down on the video takes it to the dock, following the finger; the page
 * fades out early in the way and the ground behind thins all the way, so the app shows
 * through. Docked, a tap opens it and a drag moves it to another corner.
 * [onMini] hears where a gesture settled; [mini] is where it rests (Back and the page's
 * links change it without a gesture). [bottomInset]: what stands along the bottom under
 * the docked picture (the app's bottom bar), in pixels; the system's bar and the keyboard
 * are added here. [startInset]: the same along the left (a tablet's rail of tabs). [canDock]: there is a player to dock (not an error to read).
 */
@Composable
internal fun DockScaffold(
    motion: DockMotion,
    mini: Boolean,
    full: Boolean,
    aspect: Float,
    ground: Color,
    bottomInset: () -> Int,
    canDock: Boolean,
    onMini: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    startInset: () -> Int = { 0 },
    page: @Composable () -> Unit,
    video: @Composable () -> Unit,
    card: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val flingPx = with(density) { DockLayout.FLING_DP_PER_S.dp.toPx() }
    val marginPx = with(density) { DockLayout.Margin.toPx() }
    val radiusPx = with(density) { DockLayout.Radius.toPx() }
    val statusBars = WindowInsets.statusBars
    val navigationBars = WindowInsets.navigationBars
    val keyboard = WindowInsets.ime
    val settled by rememberUpdatedState(onMini)

    // Where it rests follows [mini]; back open, the next docking starts from the lower corner.
    LaunchedEffect(mini) {
        motion.progress.animateTo(if (mini) 1f else 0f, DockSettle)
        if (!mini) motion.home()
    }
    LaunchedEffect(Unit) { if (motion.risen.value < 1f) motion.risen.animateTo(1f, tween(300, easing = FastOutSlowInEasing)) }

    // The docked card's own parts exist from the first step of the way (they fade in at its end).
    val onTheWay by remember { derivedStateOf { motion.progress.value > 0f } }

    val pull = rememberDraggableState { dy ->
        val travel = DockLayout.travel(motion.open, motion.rest)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { motion.progress.snapTo((motion.progress.value + dy / travel).coerceIn(0f, 1f)) }
    }

    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            // The ground: what covers the app while the player is open. It takes the touches too.
            Box(
                Modifier.layoutId(DockSlot.Ground).testTag("dock-ground")
                    .graphicsLayer { alpha = if (full) 1f else DockLayout.groundAlpha(motion.progress.value) }
                    .background(if (full) Color.Black else ground)
                    .pointerInput(Unit) { detectTapGestures { } },
            )
            Box(Modifier.layoutId(DockSlot.Page).testTag("dock-page").graphicsLayer { alpha = DockLayout.pageAlpha(motion.progress.value) }) { page() }
            Box(
                Modifier.layoutId(DockSlot.Video).testTag("dock-video")
                    .draggable(
                        pull, Orientation.Vertical, enabled = canDock && !full && !mini,
                        onDragStopped = { velocity ->
                            val to = DockLayout.settle(motion.progress.value, velocity, flingPx)
                            settled(to == 1f)
                            motion.progress.animateTo(to, DockSettle, initialVelocity = velocity / DockLayout.travel(motion.open, motion.rest))
                        },
                    )
                    .graphicsLayer {
                        val r = if (full) 0f else radiusPx * DockLayout.rounding(motion.progress.value)
                        clip = r > 0.5f
                        shape = if (r > 0.5f) RoundedCornerShape(r) else RectangleShape
                    },
            ) { video() }
            if (onTheWay && !full) {
                Box(
                    Modifier.layoutId(DockSlot.Card).testTag("dock-card")
                        .graphicsLayer {
                            alpha = DockLayout.cardAlpha(motion.progress.value)
                            clip = true
                            shape = RoundedCornerShape(radiusPx * DockLayout.rounding(motion.progress.value))
                        }
                        // (For a screen reader the card is a button that opens the player; its own two buttons are inside it.)
                        .semantics { onClick(label = "Open the player") { settled(false); true } }
                        .pointerInput(Unit) { detectTapGestures(onTap = { settled(false) }) }
                        .pointerInput(Unit) {
                            val tracker = VelocityTracker()
                            var at = Offset.Zero
                            detectDragGestures(
                                onDragStart = { tracker.resetTracking(); at = Offset.Zero },
                                onDrag = { change, by ->
                                    change.consume()
                                    // The card moves under the finger, so the finger's place on it says nothing: the way it has come does.
                                    at += by
                                    tracker.addPosition(change.uptimeMillis, at)
                                    motion.dragBy(by)
                                },
                                onDragEnd = { tracker.calculateVelocity().let { motion.land(scope, it.x, it.y) } },
                                onDragCancel = { motion.land(scope, 0f, 0f) },
                            )
                        },
                    content = card,
                )
            }
        },
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val p = motion.progress.value
        val top = statusBars.getTop(this).toFloat()
        val foot = maxOf(bottomInset(), navigationBars.getBottom(this), keyboard.getBottom(this)).toFloat()
        val room = DockRoom(startInset().toFloat(), top, w.toFloat(), (h - foot).coerceAtLeast(top))
        // The page under the picture, or on a tablet lying on its side beside it.
        val beside = DockLayout.beside(w.toFloat(), h.toFloat(), top, aspect, density.density)
        val open = DockLayout.open(w.toFloat(), top, aspect, h.toFloat(), beside)
        val cardOf = minOf(w.toFloat(), DockLayout.MiniOf.toPx())
        val rest = DockLayout.mini(motion.corner, cardOf, room, marginPx, aspect)
        motion.open = open; motion.rest = rest; motion.room = room
        motion.screenW = cardOf; motion.margin = marginPx; motion.aspect = aspect
        val moved = motion.moved
        val frame = if (full) DockFrame(0f, 0f, w.toFloat(), h.toFloat()) else DockLayout.between(open, rest.movedBy(moved.x, moved.y), p)
        // An opening player comes up from below; a closed card goes out the way it is nearest to.
        val rise = if (full) 0 else ((1f - motion.risen.value) * h).roundToInt()
        val out = if (full) 0 else (motion.gone.value * (if (motion.corner.atTop) -(rest.bottom) else h - rest.y)).roundToInt()
        val fw = frame.w.roundToInt().coerceAtLeast(1)
        val fh = frame.h.roundToInt().coerceAtLeast(1)
        val fx = frame.x.roundToInt()
        val fy = frame.y.roundToInt() + rise + out
        fun slot(s: DockSlot) = measurables.firstOrNull { it.layoutId == s }
        val groundP = slot(DockSlot.Ground)?.measure(Constraints.fixed(w, h))
        val pageP = slot(DockSlot.Page)?.measure(
            if (beside > 0f) Constraints.fixed(beside.roundToInt(), (h - top.roundToInt()).coerceAtLeast(0))
            else Constraints.fixed(w, (h - open.bottom.roundToInt()).coerceAtLeast(0)),
        )
        val videoP = slot(DockSlot.Video)?.measure(Constraints.fixed(fw, fh))
        val cardP = slot(DockSlot.Card)?.measure(Constraints.fixed(fw, fh))
        layout(w, h) {
            // Docked, the ground and the page are not there at all: the app under them is drawn and touched as usual.
            if (full || p < 1f) groundP?.place(0, rise)
            if (!full && DockLayout.pageAlpha(p) > 0f) if (beside > 0f) pageP?.place(w - beside.roundToInt(), fy) else pageP?.place(0, fy + fh)
            videoP?.place(fx, fy)
            cardP?.place(fx, fy)
        }
    }
}

/**
 * What lies over the docked picture: pause or play at its upper left (none while there is
 * nothing to pause: [paused] null), close at its upper right, and a thin line along its
 * foot for how far the video is ([fraction], null when that is not known).
 */
@Composable
internal fun BoxScope.DockCardParts(paused: Boolean?, fraction: Float?, onPlayPause: () -> Unit, onClose: () -> Unit) {
    if (paused != null) DockButton(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) "Play" else "Pause", Alignment.TopStart, "dock-play", onPlayPause)
    DockButton(Icons.Filled.Close, "Close the player", Alignment.TopEnd, "dock-close", onClose)
    if (fraction != null) {
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.28f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(ShowsColors.accent).testTag("dock-progress"))
        }
    }
}

/** A button of the docked card: a 24 dp sign whose middle is 24 dp in from the card's edges, with room around it to press. */
@Composable
private fun BoxScope.DockButton(icon: ImageVector, label: String, corner: Alignment, tag: String, onClick: () -> Unit) {
    val reach = DockLayout.ButtonInset * 2
    Box(
        Modifier.align(corner).size(reach).testTag(tag).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // A shade under the sign, so it reads over a bright picture.
        Icon(icon, contentDescription = null, tint = Color.Black.copy(alpha = 0.45f), modifier = Modifier.size(DockLayout.ButtonSize).offset(x = 0.75.dp, y = 0.75.dp))
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(DockLayout.ButtonSize))
    }
}
