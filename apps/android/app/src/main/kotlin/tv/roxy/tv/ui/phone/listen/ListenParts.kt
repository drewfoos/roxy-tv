package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.FoundBook
import tv.roxy.tv.api.FoundShow
import tv.roxy.tv.api.ListenBlock
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.ListenShow
import tv.roxy.tv.listen.CopyState
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.listen.begun
import tv.roxy.tv.listen.byOf
import tv.roxy.tv.listen.dayOf
import tv.roxy.tv.listen.factsOf
import tv.roxy.tv.listen.heard
import tv.roxy.tv.listen.howLong
import tv.roxy.tv.listen.lasts
import tv.roxy.tv.listen.numberOf
import tv.roxy.tv.listen.shareOf
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.music.LaunchedWhileStarted
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * What a press on the listening pages does. One set for all of them, made by the phone's
 * shell; a page drawn by itself in a test gives what it wants to see pressed.
 */
class ListenHands(
    /** From its place, or from a moment of it. */
    val play: (id: String, atMs: Long?) -> Unit = { _, _ -> },
    val pause: () -> Unit = {}, val toggle: () -> Unit = {},
    val seek: (Long) -> Unit = {}, val skip: (Long) -> Unit = {}, val chapter: (Int) -> Unit = {},
    val position: () -> Long = { 0 }, val length: () -> Long = { 0 },
    /** [makeUsual]: the speed it has now is the phone's usual one. */
    val setSpeed: (Float) -> Unit = {}, val makeUsual: () -> Unit = {}, val skipSilence: (Boolean) -> Unit = {},
    val sleepIn: (minutes: Int) -> Unit = {}, val setSleep: (Sleep?) -> Unit = {}, val sleepLeft: () -> Long? = { null },
    val addNext: (ListenItem, first: Boolean) -> Unit = { _, _ -> }, val removeNext: (ListenItem) -> Unit = {}, val setNext: (List<String>) -> Unit = {},
    val mark: (ListenItem, heard: Boolean) -> Unit = { _, _ -> },
    val keep: (ListenItem) -> Unit = {}, val unkeep: (ListenItem) -> Unit = {},
    val openItem: (id: String) -> Unit = {}, val openShow: (id: String) -> Unit = {}, val openLine: () -> Unit = {},
)

val LocalListen = staticCompositionLocalOf { ListenHands() }

/** What is in the player of podcasts and books. */
val LocalListenNow = compositionLocalOf { ListenNow() }

/** What is next in line (the ids), and how the copies on the phone stand. */
val LocalListenLine = compositionLocalOf { emptySet<String>() }
val LocalListenKept = compositionLocalOf { emptyMap<String, CopyState>() }

/** A cover, asked for at the width it is drawn; the phone's own copy of it where there is one. */
@Composable
fun ListenCover(image: String?, title: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp), words: Int = 0) {
    RoxyImage(rememberListenArt(image, size), title, modifier.size(size).clip(shape), placeholderTextSize = words)
}

@Composable
internal fun rememberListenArt(image: String?, size: Dp): String? {
    val app = RoxyApp.get(LocalContext.current)
    val px = widthPx(size)
    return remember(image, px) { image?.let { key -> app.listen.copies.cover(key)?.let { android.net.Uri.fromFile(it).toString() } ?: app.api.listen.artUrl(key, px) } }
}

/** [item] as it stands in the player, where it is there: its place now, read again as it goes on. */
@Composable
internal fun rememberLive(item: ListenItem): ListenItem {
    val now = LocalListenNow.current
    if (now.item?.id != item.id) return item
    val hands = LocalListen.current
    val at = remember(item.id) { mutableLongStateOf(hands.position()) }
    LaunchedWhileStarted(item.id) { while (true) { at.longValue = hands.position(); delay(1000) } }
    val length = now.item.lengthMs ?: item.lengthMs
    // (To the second: what is drawn of it is no finer, and is not drawn again for less.)
    val ms = at.longValue / 1000 * 1000
    return remember(item, ms, length) { item.copy(lengthMs = length, place = ListenPlace(ms, length, finished = false, heardAt = item.place?.heardAt.orEmpty())) }
}

/** How an item stands to the player. */
internal enum class Sounds { No, Opening, Paused, Waiting, Playing }

internal fun soundsOf(id: String, now: ListenNow): Sounds = when {
    now.opening == id -> Sounds.Opening
    now.item?.id != id -> Sounds.No
    !now.pauses -> Sounds.Paused
    now.waiting -> Sounds.Waiting
    else -> Sounds.Playing
}

/** Play or pause one item, with how much of it was heard as a ring around the button. */
@Composable
internal fun PlayRing(item: ListenItem, size: Dp = 40.dp, modifier: Modifier = Modifier, lit: Boolean = false) {
    val hands = LocalListen.current
    val state = soundsOf(item.id, LocalListenNow.current)
    val pauses = state == Sounds.Playing || state == Sounds.Waiting
    val share = shareOf(item)
    val accent = ShowsColors.accent
    val on = state != Sounds.No
    Box(
        modifier.size(size).clip(CircleShape).background(if (lit) accent else Color.White.copy(alpha = if (on) 0.14f else 0.08f))
            .clickable(role = Role.Button) { if (pauses) hands.pause() else hands.play(item.id, null) }
            .semantics { contentDescription = (if (pauses) "Pause " else "Play ") + item.title }.testTag("listen-play"),
        contentAlignment = Alignment.Center,
    ) {
        if (share != null && !lit) Canvas(Modifier.fillMaxSize().padding(1.5.dp)) {
            val line = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Color.White.copy(alpha = 0.14f), 0f, 360f, useCenter = false, style = line)
            drawArc(accent, -90f, 360f * share, useCenter = false, style = line)
        }
        Icon(if (pauses) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null, tint = if (lit) ShowsColors.onAccent else if (on) accent else Color.White, modifier = Modifier.size(size * 0.55f))
        if (state == Sounds.Opening || state == Sounds.Waiting) LoadingCircle(size = size, stroke = 2.dp, color = if (lit) ShowsColors.onAccent else accent, tag = "listen-waiting")
    }
}

/** What an item's row and its page say with a small picture: it is on the phone, or on its way there. */
@Composable
internal fun KeptMark(state: CopyState?, modifier: Modifier = Modifier) {
    when (state) {
        null, CopyState.Failed -> Unit
        CopyState.Here -> Icon(Icons.Filled.DownloadDone, contentDescription = "On this phone", tint = ShowsColors.accent, modifier = modifier.size(15.dp))
        else -> Icon(Icons.Outlined.Downloading, contentDescription = "On its way to this phone", tint = RoxyColors.muted, modifier = modifier.size(15.dp))
    }
}

/**
 * One episode or book on a line: a press opens its page, held down it shows its menu.
 * [ofShow]: on its podcast's own page, without the cover and the podcast's name. [handle]:
 * what carries it, in a list put in order by hand. [facts]: in place of what is said of it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ItemRow(
    item: ListenItem, modifier: Modifier = Modifier, ofShow: Boolean = false, handle: (@Composable () -> Unit)? = null, hidden: Boolean = false, facts: String? = null,
    onMore: (() -> Unit)? = null,
) {
    val hands = LocalListen.current
    val live = rememberLive(item)
    val more = onMore ?: rememberItemMenu(item, ofShow)
    val sounds = soundsOf(item.id, LocalListenNow.current)
    val played = heard(live)
    Row(
        modifier.fillMaxWidth().heightIn(min = 74.dp).combinedClickable(onLongClick = more, onLongClickLabel = "show what can be done with it") { hands.openItem(item.id) }
            .padding(start = if (handle != null) 4.dp else PhonePad, end = 4.dp, top = 9.dp, bottom = 9.dp).testTag("listen-row-" + item.id),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        handle?.invoke()
        if (!hidden) {
            if (!ofShow) ListenCover(item.image, byOf(item).ifEmpty { item.title }, 56.dp, Modifier.padding(end = 12.dp).alpha(if (played) 0.55f else 1f), RoundedCornerShape(7.dp))
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    item.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (sounds != Sounds.No) ShowsColors.accent else if (played) RoxyColors.muted else RoxyColors.onBackground,
                )
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    KeptMark(LocalListenKept.current[item.id], Modifier.padding(end = 4.dp))
                    if (played) Icon(Icons.Filled.Check, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.padding(end = 3.dp).size(14.dp))
                    Text(facts ?: factsOf(live, withShow = !ofShow), fontSize = 12.5.sp, lineHeight = 17.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            PlayRing(live)
            Box(
                Modifier.size(width = 40.dp, height = 44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = more).semantics { contentDescription = "More for " + item.title }.testTag("listen-more"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(22.dp)) }
        } else Spacer(Modifier.weight(1f).height(56.dp))
    }
}

/** The menu of an item, shown by a press on its dots or by holding it down. */
@Composable
internal fun rememberItemMenu(item: ListenItem, ofShow: Boolean = false): () -> Unit {
    val hands = LocalListen.current
    val sheet = LocalSheet.current
    val line = LocalListenLine.current
    val kept = LocalListenKept.current
    return { sheet.show(itemMenu(item, lined = item.id in line, kept = kept[item.id], ofShow = ofShow, hands = hands)) }
}

// ---- tiles

/** A square with a picture, a name and a line under it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    title: String, sub: String, image: @Composable () -> Unit, width: Dp, tag: String, modifier: Modifier = Modifier, dim: Boolean = false, onHold: (() -> Unit)? = null,
    over: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {}, onClick: () -> Unit,
) {
    Column(modifier.width(width).clip(RoundedCornerShape(10.dp)).combinedClickable(onLongClick = onHold, onClick = onClick).testTag(tag)) {
        Box(Modifier.size(width).clip(RoundedCornerShape(10.dp)).alpha(if (dim) 0.5f else 1f)) { image(); over() }
        Text(title, fontSize = 13.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp, end = 2.dp))
        if (sub.isNotEmpty()) Text(sub, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 2.dp))
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.HeardLine(item: ListenItem) {
    val share = shareOf(item) ?: return
    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) { Box(Modifier.fillMaxWidth(share).height(4.dp).background(ShowsColors.accent)) }
}

/** Something begun: its cover with Play on it, how far it is, what is left. */
@Composable
internal fun BegunTile(item: ListenItem, width: Dp) {
    val hands = LocalListen.current
    val live = rememberLive(item)
    Tile(
        item.title, listOf(howLong(live), byOf(item)).filter { it.isNotEmpty() }.joinToString(" · "), { ListenCover(item.image, byOf(item).ifEmpty { item.title }, width) }, width, "listen-begun-" + item.id, onHold = rememberItemMenu(item),
        over = {
            HeardLine(live)
            Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.62f))) { PlayRing(live.copy(place = null), 38.dp) }
        },
    ) { hands.openItem(item.id) }
}

@Composable
internal fun BookTile(book: ListenItem, width: Dp) {
    val hands = LocalListen.current
    val live = rememberLive(book)
    val sub = if (begun(live)) listOf(howLong(live), book.author.orEmpty()) else listOf(book.author.orEmpty(), book.lengthMs?.let(::lasts).orEmpty())
    Tile(
        book.title, sub.filter { it.isNotEmpty() }.joinToString(" · "), { ListenCover(book.image, book.title, width, words = 13) }, width, "listen-book-" + book.id, onHold = rememberItemMenu(book),
        over = { if (heard(live)) Corner(Icons.Filled.Check, "Played") else HeardLine(live) },
    ) { hands.openItem(book.id) }
}

@Composable
internal fun ShowTile(show: ListenShow, width: Dp) {
    val hands = LocalListen.current
    Tile(
        show.title, if (show.trouble != null) "Can't be read right now" else show.author.orEmpty(), { ListenCover(show.image, show.title, width, words = 13) }, width, "listen-show-" + show.id,
        over = {
            if (show.new > 0) Text(
                if (show.new > 99) "99+" else show.new.toString(), fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, color = ShowsColors.onAccent,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(ShowsColors.accent).widthIn(min = 22.dp).padding(horizontal = 7.dp, vertical = 3.dp).semantics { contentDescription = "${show.new} new" },
            )
        },
    ) { hands.openShow(show.id) }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Corner(icon: androidx.compose.ui.graphics.vector.ImageVector, says: String) {
    Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = says, tint = Color.White, modifier = Modifier.size(17.dp)) }
}

/** A podcast found out there: a press looks at it, the round button follows it at once. [busy]: one of the two is under way. */
@Composable
internal fun FoundShowTile(found: FoundShow, width: Dp, followed: Boolean, busy: Boolean, onFollow: () -> Unit, onOpen: () -> Unit) {
    Tile(
        found.title, found.author ?: found.genre.orEmpty(), { FoundCover(found.image, found.title, width) }, width, "listen-found", dim = busy,
        over = {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(4.dp).size(48.dp).clip(CircleShape).clickable(enabled = !followed && !busy, role = Role.Button, onClick = onFollow)
                    .semantics { contentDescription = (if (followed) "Following " else "Follow ") + found.title }.testTag("listen-found-follow"),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(if (followed) Color.Black.copy(alpha = 0.7f) else ShowsColors.accent), contentAlignment = Alignment.Center) {
                    Icon(if (followed) Icons.Filled.Check else Icons.Filled.Add, contentDescription = null, tint = if (followed) Color.White else ShowsColors.onAccent, modifier = Modifier.size(21.dp))
                }
            }
            if (busy) Box(Modifier.align(Alignment.Center)) { LoadingCircle(34.dp) }
        },
        onClick = onOpen,
    )
}

/** A free audiobook: a press takes it in and opens it. */
@Composable
internal fun FoundBookTile(found: FoundBook, width: Dp, busy: Boolean, onOpen: () -> Unit) {
    Tile(
        found.title, listOf(found.author.orEmpty(), found.lengthMs?.let(::lasts).orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), { FoundCover(found.image, found.title, width) }, width, "listen-found-book", dim = busy,
        over = {
            if (found.bookId != null) Corner(Icons.Filled.Check, "In your library")
            if (busy) Box(Modifier.align(Alignment.Center)) { LoadingCircle(34.dp) }
        },
        onClick = onOpen,
    )
}

/** (A find's picture is the server's own copy too: its key, as every other cover's.) */
@Composable
private fun FoundCover(image: String?, title: String, width: Dp) = ListenCover(image, title, width, words = 13)

// ---- notes

/** A paragraph of a podcast's or a book's notes: an address in it opens, a time in it ([onTime]) is gone to. */
@Composable
internal fun Note(block: ListenBlock, modifier: Modifier = Modifier, onTime: ((Long) -> Unit)? = null) {
    val accent = ShowsColors.accent
    val words = remember(block, accent, onTime != null) {
        val linked = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold))
        buildAnnotatedString {
            if (block.kind == "li") append("•  ")
            for (s in block.spans) when {
                s.atMs != null && onTime != null -> withLink(LinkAnnotation.Clickable("time-${s.atMs}", linked) { onTime(s.atMs) }) { append(s.text) }
                // (Web and mail addresses only: nothing else the notes could hold is ever opened from here.)
                s.href != null && SAFE_LINK.containsMatchIn(s.href) -> withLink(LinkAnnotation.Url(s.href, linked)) { append(s.text) }
                s.bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.text) }
                else -> append(s.text)
            }
        }
    }
    val head = block.kind == "h"
    Text(words, fontSize = if (head) 16.sp else 14.5.sp, lineHeight = if (head) 21.sp else 21.sp, fontWeight = if (head) FontWeight.Bold else FontWeight.Normal, color = if (head) RoxyColors.onBackground else RoxyColors.onBackground.copy(alpha = 0.82f), modifier = modifier)
}

private val SAFE_LINK = Regex("^(https?|mailto):", RegexOption.IGNORE_CASE)

/** An episode's number and its day, or a book's year, and how long it is. */
internal fun pageFacts(item: ListenItem): String =
    listOf(numberOf(item), dayOf(item.publishedAt), item.year?.takeIf { it > 0 }?.toString().orEmpty(), item.lengthMs?.takeIf { it > 0 }?.let(::lasts).orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")

/** The head of a part of a page, with how many there are and something at its end. */
@Composable
internal fun PartHead(title: String, modifier: Modifier = Modifier, count: Int? = null, end: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = PhonePad, end = if (end != null) 8.dp else PhonePad).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (count != null) Text("$count", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(start = 8.dp))
        }
        end?.invoke()
    }
}

/** A word to press at the end of a head, or under a list ("See all", "Show fewer"). */
@Composable
internal fun WordButton(text: String, modifier: Modifier = Modifier, tag: String = "listen-word", onClick: () -> Unit) {
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, maxLines = 1, modifier = modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp).testTag(tag))
}

/** Rows that are on their way. */
@Composable
internal fun RowBones(count: Int, modifier: Modifier = Modifier, cover: Boolean = true) {
    Column(modifier.fillMaxWidth().padding(horizontal = PhonePad).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        repeat(count) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (cover) tv.roxy.tv.ui.phone.Bone(Modifier.size(56.dp), RoundedCornerShape(7.dp))
                Column(Modifier.padding(start = if (cover) 12.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { tv.roxy.tv.ui.phone.BoneLine(210.dp); tv.roxy.tv.ui.phone.BoneLine(130.dp, 12.dp) }
            }
        }
    }
}

/** Tiles that are on their way. */
@Composable
internal fun TileBones(columns: Int, rows: Int, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = PhonePad).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(columns) { Column(Modifier.weight(1f)) { tv.roxy.tv.ui.phone.Bone(Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(10.dp)); tv.roxy.tv.ui.phone.BoneLine(70.dp, 12.dp, Modifier.padding(top = 9.dp)) } }
            }
        }
    }
}

/** A field to look for something in, with a cross to empty it. */
@Composable
internal fun FindField(typed: String, onType: (String) -> Unit, hint: String, tag: String, modifier: Modifier = Modifier) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    Row(modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(12.dp)).background(RoxyColors.surfaceHigh).padding(start = 12.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (typed.isEmpty()) Text(hint, fontSize = 15.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.foundation.text.BasicTextField(
                value = typed, onValueChange = onType, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = RoxyColors.onBackground, fontSize = 15.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(ShowsColors.accent),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint }.testTag(tag),
            )
        }
        if (typed.isNotEmpty()) Icon(
            Icons.Filled.Close, contentDescription = "Clear the search", tint = RoxyColors.muted,
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { onType("") }.padding(12.dp).testTag("$tag-clear"),
        )
    }
}
