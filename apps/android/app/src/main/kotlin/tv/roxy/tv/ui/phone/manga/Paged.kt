package tv.roxy.tv.ui.phone.manga

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.manga.Drawn
import tv.roxy.tv.manga.PageFiles
import tv.roxy.tv.manga.View
import tv.roxy.tv.manga.ZOOM_TAP
import tv.roxy.tv.manga.Zone
import tv.roxy.tv.manga.fit
import tv.roxy.tv.manga.held
import tv.roxy.tv.manga.openingOf
import tv.roxy.tv.manga.roomX
import tv.roxy.tv.manga.zoneOf
import tv.roxy.tv.manga.zoomed
import kotlin.math.abs

/** A tap in the middle waits this long for a second one, which zooms. */
private const val SECOND_TAP_MS = 230L

/**
 * A volume page by page: an opening (one page, or two side by side) on each page of a
 * pager, which a finger swipes and a tap at a side turns. After the last opening comes
 * [end]. [onZone]: a tap that asks for something ([Zone.Middle]: the controls).
 */
@Composable
internal fun Paged(model: ReaderModel, files: PageFiles, pager: PagerState, w: Float, h: Float, whole: Boolean, onZone: (Zone) -> Unit, end: @Composable () -> Unit) {
    val all = model.all
    fun fitOf(opening: List<Int>): List<Drawn> = fit(opening.map(model::sizeOf), w, h, whole)
    fun widthOf(page: Int): Float = all.getOrNull(openingOf(all, page))?.let { o -> fitOf(o).getOrNull(o.indexOf(page))?.w } ?: w
    LaunchedEffect(model, all, pager, w, h, whole) {
        // (What is on screen first is where it was opened, or where it was before the phone was turned: nobody turned to it.)
        var first = true
        var last = -1
        snapshotFlow { pager.currentPage to pager.settledPage }.collect { (now, settled) ->
            // Fetched as soon as it comes into view; reached when it lies still.
            val turned = !first && settled == now && settled != last
            if (first || turned) last = settled
            model.shows(now, turned = turned, ::widthOf)
            first = false
        }
    }
    HorizontalPager(
        pager, reverseLayout = model.rtl, beyondViewportPageCount = 1, key = { all.getOrNull(it)?.first() ?: "end" }, modifier = Modifier.fillMaxSize().testTag("manga-pager"),
    ) { at ->
        val opening = all.getOrNull(at)
        if (opening == null) {
            val ask by rememberUpdatedState(onZone)
            Box(Modifier.pointerInput(model.rtl, w) { detectTapGestures { ask(zoneOf(it.x, w, model.rtl)) } }) { end() }
            return@HorizontalPager
        }
        val drawn = fitOf(opening)
        Zoomable(drawn.sumOf { it.w.toDouble() }.toFloat(), drawn.first().h, w, h, key = at, here = pager.currentPage == at, zone = { x -> zoneOf(x, w, model.rtl) }, onZone = onZone) { close ->
            Row {
                // (Two pages lie as they are read: the first at the right.)
                for (i in if (model.rtl) opening.indices.reversed() else opening.indices) {
                    val d = drawn[i]
                    val of = tv.roxy.tv.manga.slicesOf(d.h)
                    if (of == 1) PageLeaf(model, files, opening[i], d, Modifier.drawnAt(d), close = close)
                    else androidx.compose.foundation.layout.Column { repeat(of) { n -> PageLeaf(model, files, opening[i], d, Modifier.drawnAt(Drawn(d.w, d.h / of)), n, of) } }
                }
            }
        }
    }
}

/** How a page is looked at: its [view], moved by fingers and by what they let go of. */
@Stable
internal class Look(private val scope: CoroutineScope, private val w: Float, private val h: Float, private val width: Float, private val height: Float) {
    /** A page higher than the window is read from its top. */
    private val rest = held(View(1f, 0f, Float.MAX_VALUE), w, h, width, height)
    var view by mutableStateOf(rest)
        private set
    private var moving: Job? = null
    val near: Boolean get() = view.scale > 1.02f
    /** So close that a page's own pixels are wanted. */
    val close by derivedStateOf { view.scale > 1.15f }

    fun stop() { moving?.cancel() }
    fun rests() { stop(); view = rest }
    fun pinch(by: Float, at: Offset, pan: Offset) {
        val v = zoomed(view, by, at.x - width / 2, at.y - height / 2)
        view = held(v.copy(x = v.x + pan.x, y = v.y + pan.y), w, h, width, height)
    }
    fun pan(by: Offset) { view = held(view.copy(x = view.x + by.x, y = view.y + by.y), w, h, width, height) }
    fun canPan(by: Offset): Boolean {
        val next = held(view.copy(x = view.x + by.x, y = view.y + by.y), w, h, width, height)
        // (Sideways at its edge the page turns; the way a finger mostly goes decides.)
        return if (abs(by.x) > abs(by.y)) next.x != view.x else next.y != view.y || roomX(w, width, view.scale) > 0f
    }
    fun fling(v: Offset) {
        moving = scope.launch {
            var last = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, v).animateDecay(exponentialDecay(1.4f)) { pan(value - last); last = value }
        }
    }
    /** In about a point of the window, or back out. */
    fun toggle(at: Offset) {
        stop()
        val from = view
        val to = if (near) rest else held(zoomed(from, ZOOM_TAP, at.x - width / 2, at.y - height / 2), w, h, width, height)
        moving = scope.launch { animate(0f, 1f, animationSpec = tween(220)) { t, _ -> view = View(from.scale + (to.scale - from.scale) * t, from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t) } }
    }
}

/**
 * Something [w] x [h] large in a window of [width] x [height]: pinched and double tapped
 * closer, moved about while it is larger than the window, and tapped. A finger that moves
 * where there is nowhere to go is left to the pager around it.
 */
@Composable
private fun Zoomable(w: Float, h: Float, width: Float, height: Float, key: Any, here: Boolean, zone: (Float) -> Zone, onZone: (Zone) -> Unit, content: @Composable (close: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val look = remember(key, w, h, width, height) { Look(scope, w, h, width, height) }
    LaunchedEffect(here, look) { if (!here) look.rests() }
    val ask by rememberUpdatedState(onZone)
    val where by rememberUpdatedState(zone)
    Box(Modifier.fillMaxSize().semantics { onClick("the controls") { ask(Zone.Middle); true } }.pointerInput(look) { pageGestures(scope, look, { where(it) }) { ask(it) } }, contentAlignment = Alignment.Center) {
        Box(Modifier.wrapContentSize(unbounded = true).graphicsLayer { val v = look.view; scaleX = v.scale; scaleY = v.scale; translationX = v.x; translationY = v.y }) { content(here && look.close) }
    }
}

private suspend fun PointerInputScope.pageGestures(scope: CoroutineScope, look: Look, zone: (Float) -> Zone, onZone: (Zone) -> Unit) {
    var single: Job? = null
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        look.stop()
        val speed = VelocityTracker()
        var moved = Offset.Zero
        var mine = false // the page is being moved, or pinched
        var gone = false // the finger went somewhere that is not this page's
        var held = false
        while (true) {
            val e = awaitPointerEvent()
            val fingers = e.changes.count { it.pressed }
            if (fingers >= 2) {
                mine = true
                look.pinch(e.calculateZoom(), e.calculateCentroid(useCurrent = false), e.calculatePan())
                e.changes.forEach { it.consume() }
                speed.resetTracking()
                continue
            }
            val c = e.changes.firstOrNull { it.id == down.id } ?: e.changes.first()
            if (!mine && c.isConsumed) gone = true
            val by = c.positionChange()
            if (mine) {
                look.pan(by)
                speed.addPosition(c.uptimeMillis, c.position)
                c.consume()
            } else if (!gone) {
                moved += by
                if (moved.getDistance() > viewConfiguration.touchSlop) if (look.canPan(moved)) { mine = true; look.pan(moved); c.consume() } else gone = true
            }
            if (c.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) held = true
            if (e.changes.all { it.changedToUp() || !it.pressed }) break
        }
        if (mine) { speed.calculateVelocity().let { v -> look.fling(Offset(v.x, v.y)) }; return@awaitEachGesture }
        if (gone || held) return@awaitEachGesture
        val z = if (look.near) Zone.Middle else zone(down.position.x)
        when {
            z != Zone.Middle -> { single?.cancel(); single = null; onZone(z) }
            single?.isActive == true -> { single?.cancel(); single = null; look.toggle(down.position) }
            else -> single = scope.launch { delay(SECOND_TAP_MS); onZone(Zone.Middle) }
        }
    }
}
