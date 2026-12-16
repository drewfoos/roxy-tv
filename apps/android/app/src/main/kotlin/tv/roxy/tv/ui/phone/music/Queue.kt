package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.SideEffect
import tv.roxy.tv.music.QueueEntry
import kotlin.math.roundToInt
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.takesTouches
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
    // A row carried by its handle (QueueDrag.kt): nothing moves in the list while it is carried; the player is told one move where it is let go.
    val drag = remember(list) { QueueDrag(list) }.also { onDrag(it) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    // The player's queue has the move (or changed otherwise): the carry ends in this very drawing, the list held where it is.
    SideEffect { drag.landed(queue.entries) }
    // Let go, and the player did not answer: the rows go back after a while.
    LaunchedEffect(drag.key != null && !drag.holding) {
        if (drag.key != null && !drag.holding) { delay(1_500); drag.landed(latest.entries, giveUp = true) }
    }
    // Held near the list's top or foot, the list scrolls under the row, and the place it would land follows.
    LaunchedEffect(drag.holding) {
        if (!drag.holding) return@LaunchedEffect
        val edge = with(density) { QueueEdge.toPx() }
        val most = with(density) { QueueScrollMost.toPx() }
        while (true) {
            withFrameNanos { }
            val speed = drag.scrollSpeed(edge, most)
            if (speed != 0f) { list.scrollBy(speed); if (drag.aim()) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
    }
    val entries = queue.entries
    val stepping = drag.stepping(entries)
    // The song that plays is marked by its entry, wherever it is drawn.
    val playingKey = entries.getOrNull(queue.index)?.key
    val inHand = if (stepping) entries.firstOrNull { it.key == drag.key } else null
    // The reference's queue: a sheet with round shoulders that rises over the player (whose top shows above it), and its buttons as pills along its foot.
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 10.dp).clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(look.page).navigationBarsPadding().takesTouches().testTag("music-queue")) {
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
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
                itemsIndexed(entries, key = { _, e -> e.key }, contentType = { _, _ -> "song" }) { i, e ->
                    val current = e.key == playingKey
                    val hidden = inHand?.key == e.key
                    // What was played steps back (the list does not change while a row is carried: nor does this).
                    val played = !hidden && i < queue.index
                    val stepBack by animateFloatAsState(if (played) 0.55f else 1f, tween(250), label = "played")
                    // The rows between where the carried one was and where it would land step aside into the room it left.
                    val aside by animateFloatAsState(drag.shift(i, entries), if (stepping) spring(stiffness = Spring.StiffnessMediumLow) else snap(), label = "aside")
                    // Its place is pinned while the finger holds it: the list keeps it out of view, and the finger keeps hold of it.
                    val pins = LocalPinnableContainer.current
                    DisposableEffect(hidden && drag.holding, pins) {
                        val pinned = if (hidden && drag.holding) pins?.pin() else null
                        onDispose { pinned?.release() }
                    }
                    // The song's menu, with the queue's own entries at its end: from its dots, and from the row held down.
                    val more = { queueEntries(e.key, { latest }, hands).let { own -> sheet.show(menus?.song(e.track, own) ?: SheetAsk(e.track.title, e.track.artist, own)) } }
                    QueueRow(
                        e, current = current, playing = current && (now.playing || now.loading), played = played, stepBack = stepBack, hidden = hidden,
                        // Placed where the list lays them, never slid there by the list itself: the carry slides the rows
                        // aside on its own, and the one change at its end lands every row where it is drawn already. The
                        // list's own sliding remembered the carried song's place from before (far down, out of view) and,
                        // a moment after it was let go at the head, flew it up from there, a gap in its row meanwhile.
                        modifier = Modifier.graphicsLayer { translationY = if (stepping) aside else 0f; alpha = if (hidden) 0f else 1f },
                        handle = Modifier.pointerInput(e.key) {
                            detectDragGestures(
                                onDragStart = { drag.start(e.key, latest.entries); haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onDragEnd = { scope.launch { drag.drop({ latest }, hands.move) } },
                                onDragCancel = { drag.cancel() },
                            ) { change, by ->
                                change.consume()
                                if (drag.drag(by.y)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        more = more,
                        // The song that plays: back to the player (Drew 2026-12-16: "I dont pause songs from queue ever"; pausing is
                        // the player's big button, just under the queue). Another: it plays from its start.
                        onClick = { if (current) onClose() else latest.entries.indexOfFirst { it.key == e.key }.takeIf { it >= 0 }?.let(hands.jump) },
                    )
                }
            }
            // The row in the hand, drawn over the list where the finger holds it, lifted.
            if (inHand != null) QueueRow(
                inHand, current = inHand.key == playingKey, playing = inHand.key == playingKey && (now.playing || now.loading), played = false, stepBack = 1f, lifted = true,
                modifier = Modifier.offset { IntOffset(0, drag.top.roundToInt()) }.zIndex(1f),
            )
        }
        // The queue's own buttons, as pills along its foot: empty it, or keep it as a playlist (its name is asked for).
        Row(modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (menus != null) QueuePill("Save as playlist", Icons.AutoMirrored.Filled.PlaylistAdd, "Save the queue as a playlist", "queue-save") { menus.saveQueue(latest.entries.map { it.track }) }
            QueuePill("Clear", Icons.Filled.Close, "Clear the queue", "queue-clear", onClick = hands.clear)
        }
    }
}

/**
 * A row of the queue: a rounded card with air around it, as the reference draws its queues;
 * the one that plays is filled with the colour from end to end. [handle]: what the handle
 * does (the list's rows; the row drawn in the hand has none, nor anything to press).
 * [hidden]: it is in the hand, drawn over the list, and its place says nothing.
 */
@Composable
private fun QueueRow(
    e: QueueEntry, current: Boolean, playing: Boolean, played: Boolean, stepBack: Float, modifier: Modifier = Modifier,
    lifted: Boolean = false, hidden: Boolean = false, handle: Modifier? = null, more: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
    val look = LocalMusicLook.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier.fillMaxWidth().height(QueueRowHeight).padding(start = 8.dp, end = 8.dp, bottom = QueueRowGap)
            .shadow(if (lifted) 12.dp else 0.dp, shape)
            .clip(shape)
            .then(if (current) Modifier.background(Brush.linearGradient(0.6f to look.fill, 1f to look.fillEnd)) else Modifier.background(look.card))
            // What was played already steps back; what plays and what is to come do not.
            .graphicsLayer { alpha = stepBack }
            .semantics { listOfNotNull("Carried".takeIf { lifted }, "Played".takeIf { played }).joinToString(", ").takeIf { it.isNotEmpty() }?.let { stateDescription = it } }
            .testTag(if (lifted) "queue-carried" else "queue-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (current) look.onFill.copy(alpha = 0.8f) else look.soft
        Box(
            modifier = Modifier.size(44.dp).then(if (handle != null) Modifier.semantics { contentDescription = "Move " + e.track.title }.testTag("queue-handle").then(handle) else Modifier),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.DragHandle, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
        // In the hand, its place keeps only its handle (which holds the finger): the song is drawn over the list.
        if (hidden) Spacer(Modifier.weight(1f))
        else TrackCard(e.track, modifier = Modifier.weight(1f), current = current, playing = playing, heart = false, plain = true, onHold = more, onClick = onClick)
        Box(
            modifier = Modifier.size(44.dp).clip(CircleShape)
                .then(if (more != null && !hidden) Modifier.clickable(role = Role.Button, onClick = more).semantics { contentDescription = "More for " + e.track.title }.testTag("queue-more") else Modifier),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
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
