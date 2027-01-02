package tv.roxy.tv.ui.phone.listen

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.listen.lasts
import tv.roxy.tv.listen.leftOf
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.music.QueueDrag
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.theme.RoxyColors
import kotlin.math.roundToInt

/** Up Next: what plays after this, in the order it is put in by hand. */
@Composable
fun ListenNextPage(bottomInset: Dp, onHome: () -> Unit) {
    val (read, home) = rememberListenHome()
    ListenNextBody(home?.next, read.error ?: if (home == null && rememberAway()) "" else null, bottomInset, onRetry = { read.again(byHand = true) }, onHome)
}

/** "3 to hear · 2 hr 12 min", of what is left of each. */
internal fun nextSays(line: List<ListenItem>): String {
    val left = line.sumOf { leftOf(it) ?: 0 }
    return listOf("${line.size} to hear", if (left > 0) lasts(left) else "").filter { it.isNotEmpty() }.joinToString(" · ")
}

private val EDGE = 72.dp
private val SCROLL_MOST = 14.dp

@Composable
internal fun ListenNextBody(line: List<ListenItem>?, error: String?, bottomInset: Dp, onRetry: () -> Unit, onHome: () -> Unit, /** Hands the page's carry to a test. */ onDrag: (QueueDrag) -> Unit = {}) {
    Column(Modifier.fillMaxSize().statusBarsPadding().testTag("listen-next")) {
        TabHeader("Up Next", cast = false)
        when {
            line == null && error != null -> LoadError(error, onRetry = onRetry)
            line == null -> RowBones(6, Modifier.padding(top = 12.dp).testTag("listen-loading"))
            line.isEmpty() -> Scene(
                Icons.AutoMirrored.Outlined.PlaylistPlay, "Nothing in line", "What you add to Up Next plays by itself when what you're hearing is over. Hold an episode down to add it.", bottomInset = bottomInset, tag = "listen-next-empty",
                main = SceneAction("See what's new", Icons.Filled.Home, onClick = onHome),
            )
            else -> Line(line, bottomInset, onDrag)
        }
    }
}

@Composable
private fun Line(line: List<ListenItem>, bottomInset: Dp, onDrag: (QueueDrag) -> Unit) {
    val hands = LocalListen.current
    val latest by rememberUpdatedState(line)
    val list = rememberLazyListState()
    // A row carried by its handle, as in the music's queue (QueueDrag.kt): the line is told one order, where it is let go.
    val drag = remember(list) { QueueDrag(list) }.also(onDrag)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    SideEffect { drag.landed(line) }
    LaunchedEffect(drag.key != null && !drag.holding) { if (drag.key != null && !drag.holding) { delay(1_500); drag.landed(latest, giveUp = true) } }
    LaunchedEffect(drag.holding) {
        if (!drag.holding) return@LaunchedEffect
        val (edge, most) = with(density) { EDGE.toPx() to SCROLL_MOST.toPx() }
        while (true) {
            withFrameNanos { }
            val speed = drag.scrollSpeed(edge, most)
            if (speed != 0f) { list.scrollBy(speed); if (drag.aim()) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
    }
    val move = { from: Int, to: Int -> latest.map { it.id }.toMutableList().let { ids -> if (from in ids.indices && to in ids.indices) { ids.add(to, ids.removeAt(from)); hands.setNext(ids) } } }
    val stepping = drag.stepping(line)
    val inHand = if (stepping) line.firstOrNull { it.id == drag.key } else null
    Text(nextSays(line), fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = PhonePad, bottom = 6.dp).testTag("listen-next-says"))
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            itemsIndexed(line, key = { _, x -> x.id }, contentType = { _, _ -> "row" }) { i, x ->
                val hidden = inHand?.id == x.id
                val aside by animateFloatAsState(drag.shift(i, line), if (stepping) spring(stiffness = Spring.StiffnessMediumLow) else snap(), label = "aside")
                // Its place is pinned while the finger holds it: the list keeps it out of view, and the finger keeps hold of it.
                val pins = LocalPinnableContainer.current
                DisposableEffect(hidden && drag.holding, pins) {
                    val pinned = if (hidden && drag.holding) pins?.pin() else null
                    onDispose { pinned?.release() }
                }
                ItemRow(
                    x, hidden = hidden,
                    modifier = Modifier.graphicsLayer { translationY = if (stepping) aside else 0f; alpha = if (hidden) 0f else 1f }
                        // (For those who cannot drag: a screen reader offers both as things to do with the row.)
                        .semantics {
                            customActions = listOfNotNull(
                                if (i > 0) CustomAccessibilityAction("Move up") { move(i, i - 1); true } else null,
                                if (i < line.lastIndex) CustomAccessibilityAction("Move down") { move(i, i + 1); true } else null,
                            )
                        },
                    handle = {
                        Handle(
                            x,
                            Modifier.pointerInput(x.id) {
                                detectDragGestures(
                                    onDragStart = { drag.start(x.id, latest); haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDragEnd = { scope.launch { drag.drop({ latest }, move) } },
                                    onDragCancel = { drag.cancel() },
                                ) { change, by ->
                                    change.consume()
                                    if (drag.drag(by.y)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        )
                    },
                )
            }
        }
        // The row in the hand, drawn over the list where the finger holds it.
        if (inHand != null) ItemRow(
            inHand, modifier = Modifier.offset { IntOffset(0, drag.top.roundToInt()) }.zIndex(1f).shadow(10.dp).background(RoxyColors.surfaceHigh).testTag("listen-carried"), handle = { Handle(inHand, Modifier) },
        )
    }
}

@Composable
private fun Handle(item: ListenItem, modifier: Modifier) {
    Box(Modifier.size(width = 40.dp, height = 56.dp).semantics { contentDescription = "Move " + item.title }.testTag("listen-handle").then(modifier), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.DragHandle, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(22.dp))
    }
}
