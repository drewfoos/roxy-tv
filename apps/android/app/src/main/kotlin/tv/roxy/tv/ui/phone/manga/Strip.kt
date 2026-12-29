package tv.roxy.tv.ui.phone.manga

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tv.roxy.tv.manga.Drawn
import tv.roxy.tv.manga.PageFiles
import tv.roxy.tv.manga.READING_LINE
import tv.roxy.tv.manga.ZOOM_TAP
import tv.roxy.tv.manga.Zone
import tv.roxy.tv.manga.slicesOf
import tv.roxy.tv.manga.stripHeight
import tv.roxy.tv.manga.stripStart

/** How far about the window a strip's pages are fetched, in windows: a little back, and well ahead. */
private const val BACK = 1.5f
private const val ON = 4f

/** The pieces of a strip as a list holds them: which page each is of, and where the page begins. */
internal class Pieces(model: ReaderModel, val width: Float) {
    val heights = List(model.pages) { stripHeight(model.sizeOf(it), width) }
    val counts = heights.map(::slicesOf)
    /** The first item of each page. */
    val firsts = counts.runningFold(0, Int::plus)
    fun pageOf(item: Int): Int = firsts.binarySearch(item).let { if (it >= 0) it else -it - 2 }.coerceAtMost(heights.size)
    /** Where the list stands with [page] on the reading line. */
    fun start(page: Int, line: Float): Pair<Int, Int> {
        val (p, off) = stripStart(heights, page, line)
        if (p >= heights.size) return 0 to 0
        val piece = heights[p] / counts[p]
        val n = (off / piece).toInt().coerceAtMost(counts[p] - 1)
        return firsts[p] + n to (off - n * piece).toInt()
    }
}

/** How a strip is looked at: how much larger than the window's width, and moved how far sideways. */
@Stable
internal class StripLook(private val width: Float) {
    var scale by mutableFloatStateOf(1f)
        private set
    var x by mutableFloatStateOf(0f)
        private set
    fun pan(by: Float) { x = (x + by).coerceIn(width - width * scale, 0f) }
    /** [by] larger about [at]; answers how far the list goes to keep what is under the fingers. */
    fun zoom(by: Float, at: Offset): Float {
        val was = scale
        scale = (was * by).coerceIn(1f, 3f)
        x = (at.x - (at.x - x) * scale / was).coerceIn(width - width * scale, 0f)
        return at.y / was - at.y / scale
    }
}

/**
 * A volume as one long strip, read down. The page on the reading line, two fifths from the
 * window's top, is the one that is told. A tap brings the controls, two taps or a pinch
 * bring it closer; [seams]: a gap between pages that are not pieces of one drawing.
 */
@Composable
internal fun Strip(model: ReaderModel, files: PageFiles, list: LazyListState, pieces: Pieces, w: Float, h: Float, seams: Boolean, onZone: (Zone) -> Unit, end: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val look = remember(w) { StripLook(w) }
    val ask by rememberUpdatedState(onZone)
    LaunchedEffect(model, list, pieces, h) {
        var first = true
        snapshotFlow {
            val shown = list.layoutInfo.visibleItemsInfo
            // (A little below it: a list stands on whole pixels, and a page put on the line must not count as the one before.)
            val line = h * READING_LINE / look.scale + 2
            val at = shown.firstOrNull { it.offset <= line && it.offset + it.size > line } ?: shown.lastOrNull { it.offset <= line }
            val seen = shown.map { pieces.pageOf(it.index) }.filter { it < model.pages }.distinct()
            at?.let { pieces.pageOf(it.index) } to seen
        }.distinctUntilChanged().collect { (at, seen) ->
            if (at == null) return@collect
            model.reads(at, seen, about(pieces, seen, h), turned = !first) { pieces.width }
            first = false
        }
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().semantics { onClick("the controls") { ask(Zone.Middle); true } }
            .pointerInput(look) {
                // Two fingers are taken before the list sees them; one moves the strip sideways while it is larger than the window, and the list down.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.changes.count { it.pressed } >= 2) {
                            val pan = e.calculatePan()
                            val down = look.zoom(e.calculateZoom(), e.calculateCentroid(useCurrent = false))
                            look.pan(pan.x)
                            list.dispatchRawDelta(down - pan.y / look.scale)
                            e.changes.forEach { it.consume() }
                        } else if (look.scale > 1f) look.pan(e.changes.first().positionChange().x)
                    } while (e.changes.any { it.pressed })
                }
            }
            .pointerInput(look) {
                var single: Job? = null
                awaitEachGesture {
                    val down = awaitFirstDown() // (a tap that stops the list as it runs is not one for the controls)
                    var moved = Offset.Zero
                    var up = false
                    while (!up) {
                        val e = awaitPointerEvent(PointerEventPass.Final)
                        val c = e.changes.first()
                        moved += c.positionChange()
                        if (e.changes.size > 1 || c.isConsumed || moved.getDistance() > viewConfiguration.touchSlop || c.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                        up = !c.pressed
                    }
                    if (single?.isActive == true) {
                        single?.cancel()
                        single = null
                        val by = if (look.scale > 1.02f) 1f / look.scale else ZOOM_TAP
                        list.dispatchRawDelta(look.zoom(by, down.position))
                    } else single = scope.launch { delay(230); ask(Zone.Middle) }
                }
            },
    ) {
        Box(
            with(density) { Modifier.align(Alignment.TopStart).requiredWidth(w.toDp()).requiredHeight((h / look.scale).toDp()) }
                .graphicsLayer { transformOrigin = TransformOrigin(0f, 0f); scaleX = look.scale; scaleY = look.scale; translationX = look.x },
        ) {
            LazyColumn(state = list, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top, modifier = Modifier.fillMaxSize().testTag("manga-strip")) {
                items(pieces.firsts.last(), key = { pieces.pageOf(it).let { p -> p * 100 + it - pieces.firsts[p] } }, contentType = { "piece" }) { i ->
                    val page = pieces.pageOf(i)
                    val n = i - pieces.firsts[page]
                    val of = pieces.counts[page]
                    val d = Drawn(pieces.width, pieces.heights[page] / of)
                    PageLeaf(model, files, page, d, (if (seams && n == 0 && page > 0) Modifier.padding(top = 8.dp) else Modifier).drawnAt(d), n, of)
                }
                item(key = "end", contentType = "end") { Box(with(density) { Modifier.fillMaxWidth().requiredHeight(h.toDp()) }) { end() } }
            }
        }
    }
}

/** The pages about the ones in the window worth fetching, the nearest ahead first. */
internal fun about(pieces: Pieces, seen: List<Int>, h: Float): List<Int> {
    if (seen.isEmpty()) return emptyList()
    val out = ArrayList<Int>()
    var room = h * ON
    var p = seen.last() + 1
    while (p < pieces.heights.size && room > 0) { out += p; room -= pieces.heights[p++] }
    room = h * BACK
    p = seen.first() - 1
    while (p >= 0 && room > 0) { out += p; room -= pieces.heights[p--] }
    return out
}
