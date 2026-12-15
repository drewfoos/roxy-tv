package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue

/*
 * The queue: the songs in the order they will play, the one that plays marked. A press on
 * a row plays from there (on the row that plays: pause or go on); a row is moved by its
 * handle or from its menu, and taken out from its menu. As the web's queue
 * (apps/web/src/music/MusicBar.tsx, "the queue").
 */

/** How tall a row of the queue is with the gap under it: a row that is carried moves by whole rows. */
val QueueRowHeight = 72.dp

/**
 * How many places a row carried [offsetPx] from where it lay has moved: it takes a
 * neighbour's place once it is past that neighbour's middle.
 */
fun carried(offsetPx: Float, rowPx: Float): Int = if (rowPx <= 0f) 0 else ((offsetPx + (if (offsetPx < 0) -rowPx else rowPx) / 2) / rowPx).toInt()

/** What the queue's head says: how many songs, and how long what is still to come is. */
fun queueSays(queue: PlayQueue): String {
    val left = queue.entries.drop(queue.index + 1).sumOf { it.track.measuredMs ?: it.track.durationMs }
    return plural(queue.entries.size, "song") + if (left > 0) "  ·  " + longDuration(left) + " left" else ""
}

/**
 * What a queue row's menu offers for the entry [key]: "Move to next" (for a song that is
 * neither the one playing nor next already), "Move to the end" (not for the last), and
 * "Remove from the queue". Where the entry lies is looked up when one is chosen: the queue
 * may have moved on under the open menu.
 */
fun queueEntries(key: Long, queue: () -> PlayQueue, hands: PlayerHands): List<SheetEntry> {
    val q = queue()
    val i = q.entries.indexOfFirst { it.key == key }
    if (i < 0) return emptyList()
    fun now() = queue().let { it.entries.indexOfFirst { e -> e.key == key } to it }
    return buildList {
        if (i > q.index + 1) add(SheetEntry("Move to next") { now().let { (at, it) -> if (at > it.index + 1) hands.move(at, it.index + 1) } })
        if (i < q.entries.lastIndex) add(SheetEntry("Move to the end") { now().let { (at, it) -> if (at in 0 until it.entries.lastIndex) hands.move(at, it.entries.lastIndex) } })
        add(SheetEntry("Remove from the queue", danger = true) { now().let { (at, _) -> if (at >= 0) hands.remove(at) } })
    }
}

/** The queue as a page over the now-playing page. */
@Composable
fun QueuePage(queue: PlayQueue, now: NowPlaying, hands: PlayerHands, onClose: () -> Unit) {
    val look = LocalMusicLook.current
    val sheet = LocalSheet.current
    val menus = LocalMenus.current
    val latest by rememberUpdatedState(queue)
    // Opened on the song that plays, not at the top of a long queue.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (queue.index - 2).coerceAtLeast(0))
    // The row that is carried by its handle, and how far from where it lies now.
    var carrying by remember { mutableStateOf<Long?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val rowPx = with(LocalDensity.current) { QueueRowHeight.toPx() }
    Column(modifier = Modifier.fillMaxSize().background(look.page).statusBarsPadding().navigationBarsPadding().testTag("music-queue")) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Back to the player" }.testTag("queue-close"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = look.text, modifier = Modifier.size(26.dp)) }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text("Queue", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = look.text)
                Text(queueSays(queue), fontSize = 12.sp, color = look.soft, modifier = Modifier.testTag("queue-says"))
            }
            // The queue as a playlist of its own (its name is asked for).
            if (menus != null) Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { menus.saveQueue(latest.entries.map { it.track }) }
                    .semantics { contentDescription = "Save the queue as a playlist" }.testTag("queue-save"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = look.text, modifier = Modifier.size(22.dp)) }
            Text(
                "Clear", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = look.accent,
                modifier = Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = hands.clear).padding(horizontal = 14.dp, vertical = 8.dp).testTag("queue-clear"),
            )
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            itemsIndexed(queue.entries, key = { _, e -> e.key }, contentType = { _, _ -> "song" }) { i, e ->
                val current = i == queue.index
                Row(
                    modifier = Modifier.fillMaxWidth().height(QueueRowHeight).padding(bottom = 8.dp)
                        .zIndex(if (carrying == e.key) 1f else 0f)
                        .graphicsLayer { translationY = if (carrying == e.key) offset else 0f }
                        // What was played already steps back; what plays and what is to come do not.
                        .alpha(if (i < queue.index) 0.55f else 1f)
                        .testTag("queue-row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(44.dp).semantics { contentDescription = "Move " + e.track.title }.testTag("queue-handle")
                            .pointerInput(e.key) {
                                detectDragGestures(
                                    onDragStart = { carrying = e.key; offset = 0f },
                                    onDragEnd = { carrying = null; offset = 0f },
                                    onDragCancel = { carrying = null; offset = 0f },
                                ) { change, by ->
                                    change.consume()
                                    offset += by.y
                                    val at = latest.entries.indexOfFirst { it.key == e.key }
                                    val to = (at + carried(offset, rowPx)).coerceIn(0, latest.entries.lastIndex)
                                    if (at >= 0 && to != at) {
                                        hands.move(at, to)
                                        // It lies in its new place now: what is left of the carry is counted from there.
                                        offset -= (to - at) * rowPx
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.DragHandle, contentDescription = null, tint = look.soft, modifier = Modifier.size(22.dp)) }
                    TrackCard(
                        e.track, modifier = Modifier.weight(1f), current = current, playing = current && (now.playing || now.loading), heart = false,
                        onClick = { if (current) hands.toggle() else hands.jump(i) },
                    )
                    Box(
                        modifier = Modifier.size(44.dp).clip(CircleShape)
                            // The song's menu, with the queue's own entries at its end.
                            .clickable(role = Role.Button) { queueEntries(e.key, { latest }, hands).let { own -> sheet.show(menus?.song(e.track, own) ?: SheetAsk(e.track.title, e.track.artist, own)) } }
                            .semantics { contentDescription = "More for " + e.track.title }.testTag("queue-more"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = look.soft, modifier = Modifier.size(22.dp)) }
                }
            }
        }
    }
}
