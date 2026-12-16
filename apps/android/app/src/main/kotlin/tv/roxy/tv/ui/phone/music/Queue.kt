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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue

/*
 * The queue: the songs in the order they will play, the one that plays marked. A press on
 * a row plays from there (on the row that plays: pause or go on); a row is moved by its
 * handle or from its menu, and taken out from its menu. As the web's queue
 * (apps/web/src/music/MusicBar.tsx, "the queue").
 */

/** The air under a row of the queue, and how tall a row is with it. */
val QueueRowGap = 8.dp
val QueueRowHeight = SongRowHeight + QueueRowGap

/** How near the list's top or foot a carried row makes it scroll, and how fast at most (a frame). */
private val QueueEdge = 72.dp
private val QueueScrollMost = 14.dp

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
fun QueuePage(queue: PlayQueue, now: NowPlaying, hands: PlayerHands, onClose: () -> Unit, /** Hands the page's carry to a test. */ onDrag: (QueueDrag) -> Unit = {}) {
    val look = LocalMusicLook.current
    val sheet = LocalSheet.current
    val menus = LocalMenus.current
    val latest by rememberUpdatedState(queue)
    // Opened on the song that plays, not at the top of a long queue.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (queue.index - 2).coerceAtLeast(0))
    // A row carried by its handle (QueueDrag.kt): the page's own order while it is carried, told to the player where it is let go.
    val drag = remember(list) { QueueDrag(list) }.also { onDrag(it) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    LaunchedEffect(queue) { drag.settled(queue) }
    // Let go and the player did not answer with that order (it moved on under it): the queue's own order after a while.
    LaunchedEffect(drag.order != null && drag.carrying == null) {
        if (drag.order != null && drag.carrying == null) { delay(1_500); drag.settled(latest, giveUp = true) }
    }
    // Held near the list's top or foot, the list scrolls under the row, and the row takes the places it passes.
    LaunchedEffect(drag.carrying) {
        if (drag.carrying == null) return@LaunchedEffect
        val edge = with(density) { QueueEdge.toPx() }
        val most = with(density) { QueueScrollMost.toPx() }
        while (true) {
            withFrameNanos { }
            if (drag.recover()) continue
            val speed = drag.scrollSpeed(edge, most)
            if (speed != 0f) { list.scrollBy(speed); if (drag.pass()) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
    }
    // What is shown: the page's own order while a row is carried; the song that plays is marked by its entry, so the mark goes with it.
    val shown = drag.order ?: queue.entries
    val playingKey = queue.entries.getOrNull(queue.index)?.key
    val playingAt = shown.indexOfFirst { it.key == playingKey }
    // What reads as played steps back. While a row is carried, what read as played when it was taken up still does:
    // carrying the song that plays, every row it passed turned from played to to-come at once, and a quick carry
    // made the rows blink. Once it is let go they fade to how they stand.
    val playedAtTakeUp = remember(drag.carrying) { if (drag.carrying == null) null else shown.take(playingAt.coerceAtLeast(0)).map { it.key }.toSet() }
    // The reference's queue: a sheet with round shoulders that rises over the player (whose top shows above it), and its buttons as pills along its foot.
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 10.dp).clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(look.page).navigationBarsPadding().testTag("music-queue")) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Back to the player" }.testTag("queue-close"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = look.text, modifier = Modifier.size(26.dp)) }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text("Queue", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = look.text)
                Text(queueSays(queue), fontSize = MusicType.small, color = look.soft, modifier = Modifier.testTag("queue-says"))
            }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(shown, key = { _, e -> e.key }, contentType = { _, _ -> "song" }) { i, e ->
                val current = e.key == playingKey
                val carried = drag.carrying == e.key
                val played = !carried && (playedAtTakeUp?.contains(e.key) ?: (playingAt >= 0 && i < playingAt))
                val stepBack by animateFloatAsState(if (played) 0.55f else 1f, tween(250), label = "played")
                // The carried row is pinned: the list keeps it while it is out of view, and the finger keeps hold of it (QueueDrag.recover).
                val pins = LocalPinnableContainer.current
                DisposableEffect(carried, pins) {
                    val pinned = if (carried) pins?.pin() else null
                    onDispose { pinned?.release() }
                }
                // A row is a rounded card with air around it, as the reference draws its queues; the one that plays is filled with the colour from end to end.
                Row(
                    // The others slide to their places; the carried one goes with the finger, lifted over them.
                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = if (carried) null else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold))
                        .zIndex(if (carried) 1f else 0f)
                        .graphicsLayer { translationY = drag.lift(e.key) }
                        .fillMaxWidth().height(QueueRowHeight).padding(start = 8.dp, end = 8.dp, bottom = QueueRowGap)
                        .shadow(if (carried) 12.dp else 0.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp))
                        .then(if (current) Modifier.background(Brush.linearGradient(0.6f to look.fill, 1f to look.fillEnd)) else Modifier.background(look.card))
                        // What was played already steps back; what plays and what is to come do not.
                        .graphicsLayer { alpha = stepBack }
                        .semantics { listOfNotNull("Carried".takeIf { carried }, "Played".takeIf { played }).joinToString(", ").takeIf { it.isNotEmpty() }?.let { stateDescription = it } }
                        .testTag("queue-row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(44.dp).semantics { contentDescription = "Move " + e.track.title }.testTag("queue-handle")
                            .pointerInput(e.key) {
                                detectDragGestures(
                                    onDragStart = { drag.start(e.key, drag.order ?: latest.entries); haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDragEnd = { scope.launch { drag.drop({ latest }, hands.move) } },
                                    onDragCancel = { drag.cancel() },
                                ) { change, by ->
                                    change.consume()
                                    if (drag.drag(by.y)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.DragHandle, contentDescription = null, tint = if (current) look.onFill.copy(alpha = 0.8f) else look.soft, modifier = Modifier.size(22.dp)) }
                    // The song's menu, with the queue's own entries at its end: from its dots, and from the row held down.
                    val more = { queueEntries(e.key, { latest }, hands).let { own -> sheet.show(menus?.song(e.track, own) ?: SheetAsk(e.track.title, e.track.artist, own)) } }
                    TrackCard(
                        e.track, modifier = Modifier.weight(1f), current = current, playing = current && (now.playing || now.loading), heart = false, plain = true, onHold = more,
                        onClick = { if (current) hands.toggle() else latest.entries.indexOfFirst { it.key == e.key }.takeIf { it >= 0 }?.let(hands.jump) },
                    )
                    Box(
                        modifier = Modifier.size(44.dp).clip(CircleShape)
                            .clickable(role = Role.Button, onClick = more)
                            .semantics { contentDescription = "More for " + e.track.title }.testTag("queue-more"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = if (current) look.onFill.copy(alpha = 0.8f) else look.soft, modifier = Modifier.size(22.dp)) }
                }
            }
        }
        // The queue's own buttons, as pills along its foot: empty it, or keep it as a playlist (its name is asked for).
        Row(modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (menus != null) QueuePill("Save as playlist", Icons.AutoMirrored.Filled.PlaylistAdd, "Save the queue as a playlist", "queue-save") { menus.saveQueue(latest.entries.map { it.track }) }
            QueuePill("Clear", Icons.Filled.Close, "Clear the queue", "queue-clear", onClick = hands.clear)
        }
    }
}

/** A button of the queue's foot: a picture and a word in a rounded frame. */
@Composable
private fun QueuePill(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, says: String, tag: String, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Row(
        modifier = Modifier.height(36.dp).clip(MusicShape.button).background(look.tint).border(0.5.dp, look.line, MusicShape.button)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.padding(horizontal = 14.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = look.accent, modifier = Modifier.size(18.dp))
        Text(text, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.padding(start = 7.dp))
    }
}
