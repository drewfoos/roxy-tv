package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ListenChapter
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.listen.Copy
import tv.roxy.tv.listen.CopyState
import tv.roxy.tv.listen.begun
import tv.roxy.tv.listen.chapterIn
import tv.roxy.tv.listen.clockOf
import tv.roxy.tv.listen.heard
import tv.roxy.tv.listen.howLong
import tv.roxy.tv.listen.shareOf
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.PlayButton
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.LocalToast
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** An episode or a book: where one is in it, what can be done with it, its chapters and its notes. */
@Composable
fun ListenItemView(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val side = RoxyApp.get(context).listen
    val app = RoxyApp.get(context)
    val sheet = LocalSheet.current
    val toast = LocalToast.current
    val listen = LocalListen.current
    val scope = rememberCoroutineScope()
    // (A copy on the phone has its page with it: there with the server away.)
    val read = rememberRead("listen-item:$id", "this", { side.items[id] ?: side.copies.all.value[id]?.page?.let { it.copy(place = side.asKnownHere(it.item)) } }, { side.items[id] = it }) { side.places.tellUnsent(); app.api.listen.item(id) }
    val version by side.version.collectAsStateWithLifecycle()
    ReadsWhenChanged(version) { read.again() }
    val copies by side.copies.all.collectAsStateWithLifecycle()
    val page = remember(read.value, version) { read.value?.let { it.copy(place = side.asKnown(it.item).place) } }
    fun more() {
        val p = page ?: return
        sheet.show(
            SheetAsk(
                p.title, p.showTitle ?: p.author,
                buildList {
                    add(SheetEntry("Play next", Icons.AutoMirrored.Filled.PlaylistAdd) { listen.addNext(p.item, true) })
                    if (begun(p.item) || listen.position() > 0 && side.player.state.value.item?.id == p.id) add(SheetEntry("Start over", Icons.Outlined.Replay) { listen.play(p.id, 0) })
                    if (p.showId != null) add(SheetEntry("Go to the podcast", Icons.Outlined.Podcasts) { listen.openShow(p.showId) })
                    p.link?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { link ->
                        add(SheetEntry("Its website", Icons.AutoMirrored.Outlined.OpenInNew) { runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link))) }.onFailure { toast.show("There is no app here that opens it") } })
                    }
                    if (p.free) add(SheetEntry("Remove this book", Icons.Outlined.DeleteOutline, danger = true, detail = "From the server", opens = true) {
                        sheet.show(SheetAsk("Remove this book?", p.title, listOf(
                            SheetEntry("Remove it", Icons.Outlined.DeleteOutline, danger = true, second = true) { scope.launch { if (side.removeBook(p.item)) onBack() } },
                            SheetEntry("Keep it") {},
                        ), note = "It goes from everybody's library, with the place in it. It can be found and added again."))
                    })
                },
                picture = { size -> ListenCover(p.image, p.title, size) },
            ),
        )
    }
    ListenItemBody(page, read.error ?: if (page == null && rememberAway()) "" else null, copies[id], onBack, { read.again(byHand = true) }, ::more)
}

/** So many chapters are shown at first: the notes stand under them. */
private const val CHAPTERS_SHOWN = 6

@Composable
internal fun ListenItemBody(page: ListenItemPage?, error: String?, copy: Copy?, onBack: () -> Unit, onRetry: () -> Unit, onMore: () -> Unit) {
    val foot = tv.roxy.tv.ui.phone.LocalBarsInset.current
    val state = rememberLazyListState()
    Box(Modifier.fillMaxSize().testTag("listen-item")) {
        when {
            page == null && error != null -> LoadError(error, onRetry = onRetry)
            page == null -> HeadBones(rows = 4)
            else -> Loaded(page, copy, state, foot, onMore)
        }
        PageTop(page?.title.orEmpty(), state, onBack)
    }
}

@Composable
private fun Loaded(page: ListenItemPage, copy: Copy?, state: androidx.compose.foundation.lazy.LazyListState, foot: androidx.compose.ui.unit.Dp, onMore: () -> Unit) {
    val listen = LocalListen.current
    val now = LocalListenNow.current
    val here = now.item?.id == page.id
    val live = rememberLive(page.item)
    // (What is in the player knows more: how long its copy is, and the chapters in it.)
    val chapters = now.item?.takeIf { here && it.chapters.isNotEmpty() }?.chapters ?: page.chapters
    val length = live.lengthMs ?: 0
    val at = if (here || begun(live)) chapterIn(page.copy(chapters = chapters), live.place?.positionMs ?: 0) else -1
    var all by rememberSaveable { mutableStateOf(false) }
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = foot + 20.dp), modifier = Modifier.fillMaxSize().testTag("listen-item-list")) {
        item("head") {
            Head(
                page.image, page.showTitle ?: page.title,
                over = {
                    val over = page.showTitle ?: page.series?.let { s -> s + page.seriesPart?.takeIf { it.isNotEmpty() }?.let { ", book $it" }.orEmpty() } ?: if (page.isBook) "Audiobook" else ""
                    if (over.isNotEmpty()) Text(
                        over, fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(4.dp)).then(if (page.showId != null) Modifier.clickable(role = Role.Button, onClickLabel = "open the podcast") { listen.openShow(page.showId) } else Modifier).testTag("listen-item-show"),
                    )
                },
                title = page.title, by = if (page.isBook) listOf(page.author.orEmpty(), page.reader?.let { "Read by $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n") else "",
                facts = pageFacts(live.copy(place = null)),
            )
        }
        item("do") { Begin(page, live, Modifier.padding(horizontal = PhonePad).padding(top = 16.dp)) }
        item("acts") { Acts(page, live, copy, onMore) }
        if (chapters.size > 1) {
            item("chapters") { PartHead(if (page.isBook) "Chapters" else "In this episode", Modifier.padding(top = 10.dp), count = chapters.size) }
            val (from, to) = if (all || chapters.size <= CHAPTERS_SHOWN + 2) 0 to chapters.size else (at - 1).coerceIn(0, chapters.size - CHAPTERS_SHOWN).let { it to it + CHAPTERS_SHOWN }
            itemsIndexed(chapters.subList(from, to), key = { i, _ -> "chapter-${from + i}" }, contentType = { _, _ -> "chapter" }) { i, c -> ChapterRow(from + i, c, longOf(chapters, from + i, length), from + i == at) { listen.play(page.id, c.startMs) } }
            if (chapters.size > CHAPTERS_SHOWN + 2) item("chapters-all") { WordButton(if (all) "Show fewer" else "Show all ${chapters.size}", Modifier.padding(start = 6.dp), tag = "listen-chapters-all") { all = !all } }
        }
        if (page.notes.isNotEmpty()) {
            item("notes") { PartHead(if (page.isBook) "About the book" else "Notes", Modifier.padding(top = 10.dp)) }
            items(page.notes, contentType = { "note" }) { Note(it, Modifier.padding(horizontal = PhonePad, vertical = 5.dp), onTime = { ms -> listen.play(page.id, ms) }) }
        }
    }
}

/** How long a chapter lasts: to the one after it, or to the end. */
internal fun longOf(chapters: List<ListenChapter>, i: Int, length: Long): Long = ((chapters.getOrNull(i + 1)?.startMs ?: length) - chapters[i].startMs).coerceAtLeast(0)

/** A chapter to press; [on]: the one it is in. */
@Composable
internal fun ChapterRow(i: Int, c: ListenChapter, longMs: Long, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.heightIn(min = 48.dp).padding(horizontal = PhonePad, vertical = 7.dp).testTag("listen-chapter-$i"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${i + 1}", fontSize = 13.sp, color = if (on) ShowsColors.accent else RoxyColors.muted, modifier = Modifier.width(34.dp))
        Text(c.title.ifEmpty { "Chapter ${i + 1}" }, fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) ShowsColors.accent else RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (longMs > 0) Text(clockOf(longMs), fontSize = 12.5.sp, color = RoxyColors.muted, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Play, go on, pause or hear it again; and where one is in it. */
@Composable
private fun Begin(page: ListenItemPage, live: tv.roxy.tv.api.ListenItem, modifier: Modifier) {
    val listen = LocalListen.current
    val sounds = soundsOf(page.id, LocalListenNow.current)
    val pauses = sounds == Sounds.Playing || sounds == Sounds.Waiting
    Column(modifier.fillMaxWidth()) {
        PlayButton(
            if (pauses) "Pause" else if (begun(live)) "Continue" else if (heard(live)) "Play again" else "Play", Modifier.fillMaxWidth().testTag("listen-item-play"), icon = if (pauses) Icons.Filled.Pause else Icons.Filled.PlayArrow, height = 46.dp, pill = true,
            container = ShowsColors.accent, content = ShowsColors.onAccent, loading = sounds == Sounds.Opening,
        ) { if (pauses) listen.pause() else listen.play(page.id, null) }
        shareOf(live)?.let { share ->
            Row(Modifier.padding(top = 12.dp).testTag("listen-item-at"), verticalAlignment = Alignment.CenterVertically) {
                HeardBar(share, Modifier.weight(1f))
                Text(howLong(live), fontSize = 13.sp, color = RoxyColors.muted, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun Acts(page: ListenItemPage, live: tv.roxy.tv.api.ListenItem, copy: Copy?, onMore: () -> Unit) {
    val listen = LocalListen.current
    val lined = page.id in LocalListenLine.current
    val played = heard(live)
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            Act(if (lined) Icons.AutoMirrored.Filled.PlaylistAddCheck else Icons.AutoMirrored.Filled.PlaylistAdd, if (lined) "In Up Next" else "Up Next", lined, "listen-act-next", Modifier.weight(1f)) { if (lined) listen.removeNext(page.item) else listen.addNext(page.item, false) }
            when (copy?.state) {
                null, CopyState.Failed -> Act(Icons.Outlined.DownloadForOffline, "Keep", false, "listen-act-keep", Modifier.weight(1f)) { listen.keep(page.item) }
                CopyState.Here -> Act(Icons.Filled.DownloadDone, "On this phone", true, "listen-act-keep", Modifier.weight(1f)) { listen.unkeep(page.item) }
                else -> Act(Icons.Outlined.Downloading, copy.part?.takeIf { copy.state == CopyState.Fetching }?.let { "${(it * 100).toInt()}%" } ?: "Waiting", true, "listen-act-keep", Modifier.weight(1f)) { listen.unkeep(page.item) }
            }
            Act(if (played) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, if (played) "Played" else "Mark played", played, "listen-act-played", Modifier.weight(1f)) { listen.mark(page.item, !played) }
            Act(Icons.Outlined.MoreHoriz, "More", false, "listen-act-more", Modifier.weight(1f), onMore)
        }
        if (copy?.state == CopyState.Failed) Text(copy.why ?: "It couldn't be downloaded.", fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(top = 6.dp).testTag("listen-copy-failed"))
    }
}

/** One thing to do with it: a picture over its word. */
@Composable
private fun Act(icon: ImageVector, label: String, on: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.padding(vertical = 9.dp, horizontal = 2.dp).testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, tint = if (on) ShowsColors.accent else Color.White, modifier = Modifier.size(25.dp))
        Text(label, fontSize = 12.sp, lineHeight = 15.sp, color = if (on) ShowsColors.accent else RoxyColors.muted, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
    }
}
