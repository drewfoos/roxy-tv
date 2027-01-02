package tv.roxy.tv.ui.phone.listen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.api.ListenChapter
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.ListenPlayer
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.listen.byOf
import tv.roxy.tv.listen.chapterIn
import tv.roxy.tv.listen.clockOf
import tv.roxy.tv.listen.speedSaid
import tv.roxy.tv.listen.speedText
import tv.roxy.tv.ui.Following
import tv.roxy.tv.ui.detectSlides
import tv.roxy.tv.ui.phone.music.LaunchedWhileStarted
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.MusicType
import tv.roxy.tv.ui.phone.music.SWIPE_AWAY
import tv.roxy.tv.ui.phone.music.played
import tv.roxy.tv.ui.phone.takesTouches
import tv.roxy.tv.ui.phone.tight
import tv.roxy.tv.ui.phone.titleWide

/** Above this many chapters, gaps in a line are a smear. */
private const val MARKS = 80

/** Where the chapters begin along the line, 0 to 1; none where there are too many to tell apart. */
internal fun marksOf(chapters: List<ListenChapter>, lengthMs: Long): List<Float> =
    if (chapters.size !in 2..MARKS || lengthMs <= 0) emptyList() else chapters.filter { it.startMs in 1 until lengthMs }.map { it.startMs.toFloat() / lengthMs }

/** What the player says under the name: what went wrong, or what holds the sound back. */
internal fun noteOf(now: ListenNow): String = now.error ?: if (now.held && now.playing) "Held back by another sound. It goes on by itself." else ""

/**
 * The open player of a podcast or a book: its cover, where it is, ten seconds back and
 * thirty on, the speed, the sleep timer, its chapters. It lies over the app; the arrow at
 * its top, Back, or a pull down puts it away. [usual] and [skipsSilence]: how this phone
 * hears things.
 */
@Composable
fun ListenPlayerPage(now: ListenNow, usual: Float, skipsSilence: Boolean, onClose: () -> Unit) {
    val item = now.item ?: return
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus(force = true) }
    var chaptersOpen by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var pull by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val farEnough = with(LocalDensity.current) { SWIPE_AWAY.toPx() }
    val backUp = { settling = scope.launch { animate(pull, 0f) { v, _ -> pull = v } } }
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = pull }) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectVerticalDragGestures(onDragStart = { settling?.cancel() }, onDragEnd = { if (pull > farEnough) onClose() else backUp() }, onDragCancel = { backUp() }) { change, dy ->
                    change.consume()
                    pull = (pull + dy).coerceAtLeast(0f)
                }
            },
        ) { Body(now, item, usual, skipsSilence, onChapters = { chaptersOpen = true }, onClose) }
        if (chaptersOpen && item.chapters.size > 1) {
            BackHandler { chaptersOpen = false }
            Chapters(item) { chaptersOpen = false }
        }
    }
}

@Composable
private fun Body(now: ListenNow, item: ListenItemPage, usual: Float, skipsSilence: Boolean, onChapters: () -> Unit, onClose: () -> Unit) {
    val look = LocalMusicLook.current
    val hands = LocalListen.current
    val sheet = LocalSheet.current
    val kept = LocalListenKept.current[item.id]
    val position = rememberListenPosition(item.id, everyMs = 250)
    val length = hands.length().takeIf { it > 0 } ?: item.lengthMs ?: 0
    // While the line is dragged it shows the finger's place, and the sound goes there when it is let go.
    var dragged by remember(item.id) { mutableStateOf<Float?>(null) }
    val shownAt = { dragged ?: played(position.longValue, length) }
    val shownMs = { dragged?.let { (it * length).toLong() } ?: position.longValue }
    // Wider than high: the cover stands beside the rest. A phone on its side has no height to give away.
    val beside = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenWidthDp >= 560 }
    val low = LocalConfiguration.current.screenHeightDp < 480
    Box(Modifier.fillMaxSize().background(look.page)) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(if (beside && low) 0.87f else if (beside) 0.76f else 0.583f).clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).drawBehind { drawRect(Brush.verticalGradient(listOf(look.panelTop(0.52f), look.panelFoot(0.06f)))) })
    }
    val head = @Composable {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            ListenButton(Icons.Filled.KeyboardArrowDown, "Put the player away", 44.dp, "listen-player-close", tint = look.mid, onClick = onClose)
            Text(
                if (item.isBook) "Audiobook" else "Podcast", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(1f),
            )
            ListenButton(Icons.Filled.MoreHoriz, "More for this", 44.dp, "listen-player-more", tint = look.mid) { sheet.show(playerMenu(now, kept, hands)) }
        }
    }
    val cover = @Composable {
        BoxWithConstraints(contentAlignment = Alignment.Center) { ListenCover(item.image, byOf(item).ifEmpty { item.title }, minOf(maxWidth, maxHeight), Modifier.shadow(14.dp, RoundedCornerShape(16.dp), clip = false), RoundedCornerShape(16.dp), words = 20) }
    }
    val rest = @Composable {
        Column(Modifier.fillMaxWidth().padding(top = if (low) 0.dp else 18.dp)) {
            val large = titleWide()
            Text(
                item.title, fontSize = if (large) 24.sp else 18.sp, lineHeight = if (large) 30.sp else 23.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = "open its page") { hands.openItem(item.id) }.testTag("listen-player-title"),
            )
            val by = byOf(item)
            if (by.isNotEmpty()) Text(
                by, fontSize = if (large) 17.sp else 14.sp, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(6.dp)).then(if (item.showId != null) Modifier.clickable(onClickLabel = "open the podcast") { hands.openShow(item.showId) } else Modifier).padding(vertical = 2.dp).testTag("listen-player-show"),
            )
            // (Its place is kept while there is nothing to say: the page does not jump when there is.)
            Text(noteOf(now), fontSize = MusicType.small, lineHeight = 16.sp, color = look.accent, minLines = if (low) 1 else 2, maxLines = if (low) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).testTag("listen-player-note"))
        }
        if (item.chapters.size > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ListenButton(Icons.Filled.SkipPrevious, "The chapter before", 40.dp, "listen-chapter-before", tint = look.soft) { hands.chapter(-1); position.longValue = hands.position() }
            Following({ chapterIn(item, shownMs()) }) { i ->
                Text(
                    item.chapters.getOrNull(i)?.title?.ifEmpty { null } ?: "Chapter ${i + 1}", fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = "show its chapters", onClick = onChapters).padding(vertical = 10.dp, horizontal = 4.dp).testTag("listen-player-chapter"),
                )
            }
            ListenButton(Icons.Filled.SkipNext, "The chapter after", 40.dp, "listen-chapter-after", tint = look.soft) { hands.chapter(1); position.longValue = hands.position() }
        }
        val marks = remember(item.chapters, length) { marksOf(item.chapters, length) }
        Following(shownAt) { at ->
            ListenSeek(
                at, marks, enabled = length > 0, held = dragged != null, says = clockOf(shownMs()) + " of " + clockOf(length), step = if (length > 0) ListenPlayer.AHEAD_MS.toFloat() / length else 0f, onDrag = { dragged = it },
                onLetGo = {
                    dragged?.let { to -> val ms = (to * length).toLong(); hands.seek(ms); position.longValue = ms }
                    dragged = null
                },
                modifier = Modifier.fillMaxWidth().height(40.dp).testTag("listen-seek"),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Following({ clockOf(shownMs()) }) { Text(it, fontSize = 12.sp, color = if (dragged != null) look.text else look.soft, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f).testTag("listen-player-at")) }
            // (What is left, at the speed it is heard at: that is how long it will take.)
            Following({ if (length > 0) "-" + clockOf(((length - shownMs()).coerceAtLeast(0) / now.speed).toLong()) else "" }) { Text(it, fontSize = 12.sp, color = look.soft, textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f).testTag("listen-player-left")) }
        }
        val between = if (tight()) 14.dp else 26.dp
        Row(Modifier.fillMaxWidth().padding(top = if (low) 0.dp else 8.dp, bottom = if (low) 4.dp else 12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            ListenButton(Icons.Filled.Replay10, "10 seconds back", 58.dp, "listen-back", glyph = 0.68f) { hands.skip(-ListenPlayer.BACK_MS); position.longValue = hands.position() }
            Spacer(Modifier.width(between))
            ListenPlayPause(now, 72.dp, "listen-player")
            Spacer(Modifier.width(between))
            ListenButton(Icons.Filled.Forward30, "30 seconds on", 58.dp, "listen-on", glyph = 0.68f) { hands.skip(ListenPlayer.AHEAD_MS); position.longValue = hands.position() }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = if (low) 2.dp else 14.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
            fun showSpeed(silence: Boolean) { sheet.show(speedMenu(if (item.isBook) "this book" else item.showTitle ?: "this podcast", usual, silence, hands, ::showSpeed)) }
            Extra(null, speedText(now.speed), "Speed", now.speed != 1f, "listen-speed", Modifier.weight(1f).semantics { stateDescription = speedSaid(now.speed) }) { showSpeed(skipsSilence) }
            SleepExtra(now, Modifier.weight(1f)) { sheet.show(sleepMenu(now, hands)) }
            if (item.chapters.size > 1) Extra(Icons.AutoMirrored.Filled.FormatListBulleted, null, "Chapters", false, "listen-chapters", Modifier.weight(1f), onChapters)
            Extra(Icons.AutoMirrored.Filled.PlaylistPlay, null, "Up Next", false, "listen-line", Modifier.weight(1f), hands.openLine)
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp).testTag("listen-player"), horizontalAlignment = Alignment.CenterHorizontally) {
        head()
        if (beside) Row(Modifier.weight(1f).fillMaxWidth().padding(bottom = if (low) 4.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(0.46f).fillMaxHeight().padding(vertical = if (low) 6.dp else 12.dp), contentAlignment = Alignment.Center) { cover() }
            Column(Modifier.weight(0.54f).padding(start = 44.dp, end = 12.dp)) { rest() }
        } else {
            Box(Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { cover() }
            Column(Modifier.widthIn(max = 640.dp)) { rest() }
        }
    }
}

/** The sleep timer's button: what it has left, each second. */
@Composable
private fun SleepExtra(now: ListenNow, modifier: Modifier, onClick: () -> Unit) {
    val hands = LocalListen.current
    val left = remember(now.sleep) { mutableLongStateOf(hands.sleepLeft() ?: 0) }
    if (now.sleep is Sleep.At) LaunchedWhileStarted(now.sleep) { while (true) { left.longValue = hands.sleepLeft() ?: 0; delay(1000) } }
    Following({ left.longValue }) { ms ->
        val word = when (now.sleep) { null -> "Sleep"; is Sleep.At -> clockOf(ms + 999); Sleep.Chapter -> "Chapter"; Sleep.End -> "At the end" }
        Extra(if (now.sleep == null) Icons.Outlined.Bedtime else Icons.Filled.Bedtime, null, word, now.sleep != null, "listen-sleep", modifier.semantics { stateDescription = sleepSays(now.sleep, ms) }, onClick)
    }
}

/** One of the buttons at the player's foot: a picture, or a word in its place, over its name. */
@Composable
private fun Extra(icon: ImageVector?, word: String?, name: String, on: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    val tint = if (on) look.accent else look.mid
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp).testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp)) else Text(word.orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = tint, maxLines = 1)
        }
        Text(name, fontSize = 11.5.sp, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
    }
}

/**
 * The line of where it is, with a gap where a chapter begins: a press or a drag along it
 * goes there when the finger lifts. A touch on it is the line's alone (detectSlides): one
 * that wanders up or down never pulls the player away under the finger.
 */
@Composable
internal fun ListenSeek(at: Float, marks: List<Float>, enabled: Boolean, held: Boolean, says: String, step: Float, onDrag: (Float?) -> Unit, onLetGo: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    val drag by rememberUpdatedState(onDrag)
    val letGo by rememberUpdatedState(onLetGo)
    val done = look.accent
    val rest = look.text.copy(alpha = 0.22f)
    Canvas(
        modifier.semantics {
            contentDescription = "Where it is"
            stateDescription = says
            progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f, if (step > 0) (1 / step).toInt().coerceIn(0, 2000) else 0)
            if (enabled) setProgress { v -> drag(v.coerceIn(0f, 1f)); letGo(); true }
        }
            .pointerInput(enabled) { if (enabled) detectTapGestures { o -> drag((o.x / size.width).coerceIn(0f, 1f)); letGo() } }
            .pointerInput(enabled) { if (enabled) detectSlides(onEnd = { lifted -> if (lifted) letGo() else drag(null) }) { finger, _ -> drag((finger.position.x / size.width).coerceIn(0f, 1f)) } },
    ) {
        val tall = (if (held) 7.dp else 5.dp).toPx()
        val gap = 2.dp.toPx()
        val y = (size.height - tall) / 2
        val x = at * size.width
        val edges = listOf(0f) + marks.map { it * size.width } + size.width
        for (i in 0 until edges.size - 1) {
            val from = edges[i] + if (i > 0) gap / 2 else 0f
            val to = edges[i + 1] - if (i < edges.size - 2) gap / 2 else 0f
            if (to <= from) continue
            drawRoundRect(rest, Offset(from, y), Size(to - from, tall), CornerRadius(tall / 2))
            if (x > from) drawRoundRect(done, Offset(from, y), Size(minOf(x, to) - from, tall), CornerRadius(tall / 2))
        }
        drawCircle(done, radius = (if (held) 10.dp else 7.dp).toPx(), center = Offset(x.coerceIn(0f, size.width), size.height / 2))
    }
}

/** Its chapters over the player, from the one it is in. */
@Composable
private fun Chapters(item: ListenItemPage, onClose: () -> Unit) {
    val look = LocalMusicLook.current
    val hands = LocalListen.current
    val position = rememberListenPosition(item.id, everyMs = 1000)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (chapterIn(item, position.longValue) - 2).coerceAtLeast(0))
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 10.dp).clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(look.page).navigationBarsPadding().takesTouches().testTag("listen-chapters-page")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 10.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            ListenButton(Icons.Filled.KeyboardArrowDown, "Back to the player", 44.dp, "listen-chapters-close", onClick = onClose)
            Column(Modifier.padding(start = 8.dp)) {
                Text("Chapters", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = look.text)
                Text(item.title, fontSize = MusicType.small, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Following({ chapterIn(item, position.longValue) }) { at ->
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(item.chapters, key = { i, _ -> i }) { i, c -> ChapterRow(i, c, longOf(item.chapters, i, hands.length()), i == at) { hands.play(item.id, c.startMs); position.longValue = c.startMs } }
            }
        }
    }
}
