package tv.roxy.tv.ui.phone.listen

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.FoundBook
import tv.roxy.tv.api.FoundShow
import tv.roxy.tv.api.ListenFound
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.listen.Bringing
import tv.roxy.tv.ui.components.ErrorLines
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.columnsFor
import tv.roxy.tv.ui.phone.manga.GridRow
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.phone.rowWidth
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import okio.buffer
import okio.source
import tv.roxy.tv.music.readAtMost
import java.text.Normalizer

/** What the server takes of such a file; a film picked by mistake is not read into memory. */
private const val LIST_MOST_BYTES = 8L * 1024 * 1024

/** What was typed is an address, not something to look for. */
internal fun isAddress(typed: String): Boolean {
    val t = typed.trim()
    if (t.any { it.isWhitespace() }) return false
    return Regex("^(https?|feed|podcast|itpc|pcast):", RegexOption.IGNORE_CASE).containsMatchIn(t) || Regex("""^[\w-]+(\.[\w-]+)+(:\d+)?/\S+$""").matches(t) || Regex("""^(www|feeds?|rss)\.[\w-]+(\.[\w-]+)+$""", RegexOption.IGNORE_CASE).matches(t)
}

private val MARKS = Regex("\\p{Mn}+")
private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

/** Every word typed is in one of its names. */
internal fun named(typed: String, vararg names: String?): Boolean {
    val text = plain(names.filterNotNull().joinToString(" "))
    return plain(typed).split(Regex("\\s+")).filter { it.isNotEmpty() }.all { it in text }
}

/** What the presses on what was found do; each of its things is told by its own address. */
internal class FindHands(
    val openShow: (FoundShow) -> Unit = {}, val followShow: (FoundShow) -> Unit = {}, val openBook: (FoundBook) -> Unit = {},
    val address: (String) -> Unit = {}, val import: () -> Unit = {}, val bringingSeen: () -> Unit = {}, val again: () -> Unit = {},
)

/** Find: what is heard most, and what is typed, among what is here and what there is out there. */
@Composable
fun ListenFindPage(bottomInset: Dp, onAddress: (String) -> Unit) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val side = app.listen
    val hands = LocalListen.current
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf("") }
    var q by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(typed) { if (typed.trim() != q) { if (typed.isNotBlank()) delay(350); q = typed.trim() } }
    BackHandler(enabled = typed.isNotEmpty()) { typed = "" }
    val address = isAddress(q)
    val popular = rememberRead("listen-popular", "what is popular", { side.found[""] }, { side.found[""] = it }) { side.found[""]?.takeIf { side.foundFresh("") } ?: app.api.listen.find("").also { side.foundNow("") } }
    val found = rememberRead("find:$q", "what was found", { side.found[q] }, { side.found[q] = it }, on = q.isNotEmpty() && !address) { side.found[q]?.takeIf { side.foundFresh(q) } ?: app.api.listen.find(q).also { side.foundNow(q) } }
    val version by side.version.collectAsStateWithLifecycle()
    val home = remember(version) { side.homeKept() }
    // What is being taken in just now, and what was followed here: both by their own addresses.
    val busy = remember { mutableStateMapOf<String, Boolean>() }
    val followed = remember { mutableStateMapOf<String, Boolean>() }
    fun taking(key: String, failed: String, what: suspend () -> Unit) {
        if (busy[key] == true) return
        busy[key] = true
        scope.launch { try { side.tried(failed) { what() } } finally { busy.remove(key) } }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) side.bring { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { readAtMost(it.source().buffer(), LIST_MOST_BYTES) } ?: throw java.io.IOException("nothing at it") } }
    }
    val does = FindHands(
        openShow = { f -> taking(f.feed, "${f.title} couldn't be opened.") { hands.openShow(f.showId ?: side.shown(f.feed) ?: app.api.listen.addShow(f.feed, follow = false).also { side.isShown(f.feed, it) }) } },
        followShow = { f -> taking(f.feed, "${f.title} isn't followed.") { side.followFound(f); followed[f.feed] = true } },
        openBook = { b -> taking(b.ref, "${b.title} couldn't be opened.") { hands.openItem(b.bookId ?: app.api.listen.addBook(b.ref).also { side.changed() }) } },
        address = onAddress, import = { pick.launch(arrayOf("*/*")) }, bringingSeen = side::bringingSeen, again = { if (q.isEmpty()) popular.again(byHand = true) else found.again(byHand = true) },
    )
    val bringing by side.bringing.collectAsStateWithLifecycle()
    val read = if (q.isEmpty()) popular else found
    ListenFindBody(typed, { typed = it }, q, read.value, read.error ?: if (read.value == null && rememberAway()) "" else null, home, busy.keys.toSet(), followed.keys.toSet(), bringing, bottomInset, does)
}

@Composable
internal fun ListenFindBody(
    typed: String, onType: (String) -> Unit, q: String, found: ListenFound?, error: String?, home: ListenHome?, busy: Set<String>, followed: Set<String>, bringing: Bringing?, bottomInset: Dp, hands: FindHands,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().testTag("listen-find")) {
        TabHeader("Find", cast = false)
        FindField(typed, onType, "A podcast, an audiobook, an address", "listen-search", Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(bottom = 10.dp))
        if (isAddress(q)) return@Column Scene(
            Icons.Outlined.Podcasts, "That's an address", "Roxy can follow the podcast at it.", bottomInset = bottomInset, tag = "listen-address", main = SceneAction("Add this podcast", Icons.Filled.Add, tag = "listen-address-add") { hands.address(q) },
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = columnsFor(3)
            val tile = (maxWidth - PhonePad * 2 - 8.dp * (columns - 1)) / columns
            LazyColumn(contentPadding = PaddingValues(bottom = bottomInset + 20.dp), modifier = Modifier.fillMaxSize().testTag("listen-find-list")) {
                if (bringing != null) item("bringing") { BringingCard(bringing, hands.bringingSeen) }
                if (q.isEmpty()) popular(found, error, home, busy, followed, hands) else results(q, found, error, home, busy, followed, hands, columns, tile)
            }
        }
    }
}

/** The ones followed already, by the podcasts' own ids. */
private fun mine(home: ListenHome?): Set<String> = home?.shows.orEmpty().map { it.id }.toSet()

private fun LazyListScope.popular(found: ListenFound?, error: String?, home: ListenHome?, busy: Set<String>, followed: Set<String>, hands: FindHands) {
    item("ways") {
        Column(Modifier.padding(top = 2.dp)) {
            Way(Icons.Filled.Link, "Add a podcast by its address", "A paid one has an address of your own.", "listen-way-address") { hands.address("") }
            Way(Icons.Filled.FileOpen, "Bring your podcasts from another app", "From the OPML file it saves.", "listen-way-import", hands.import)
        }
    }
    when {
        found == null && error != null -> item("error") { NoAnswer(error.ifEmpty { "Can't reach your Roxy server." }, hands.again) }
        found == null -> item("bones") { Column(Modifier.padding(top = 20.dp)) { TileBones(columnsFor(3), 2) } }
        else -> {
            if (found.shows.isNotEmpty()) item("shows") { TileRow("Popular podcasts", found.shows, { it.feed }) { FoundShowTile(it, findTile(), it.showId in mine(home) || it.feed in followed, it.feed in busy, { hands.followShow(it) }, { hands.openShow(it) }) } }
            found.showsError?.let { item("shows-error") { PartHead("Popular podcasts", Modifier.padding(top = 18.dp)); NoAnswer(it, hands.again) } }
            if (found.books.isNotEmpty()) item("books") { TileRow("Free audiobooks", found.books, { it.ref }) { FoundBookTile(it, findTile(), it.ref in busy) { hands.openBook(it) } } }
            found.booksError?.let { item("books-error") { PartHead("Free audiobooks", Modifier.padding(top = 18.dp)); NoAnswer(it, hands.again) } }
        }
    }
}

@Composable
private fun findTile(): Dp = (rowWidth() - PhonePad - 10.dp * 2) / 2.5f

private fun LazyListScope.results(q: String, found: ListenFound?, error: String?, home: ListenHome?, busy: Set<String>, followed: Set<String>, hands: FindHands, columns: Int, tile: Dp) {
    val shows = home?.shows.orEmpty().filter { named(q, it.title, it.author) }
    val books = home?.books.orEmpty().filter { named(q, it.title, it.author, it.reader, it.series) }
    val here = shows.map { it.id }.toSet() + books.map { it.id }
    val pad = Modifier.padding(horizontal = PhonePad).padding(bottom = 16.dp)
    val yours: List<Any> = shows + books
    if (yours.isNotEmpty()) {
        item("yours") { PartHead("Yours") }
        items(yours.chunked(columns), contentType = { "tiles" }) { row -> GridRow(row, columns, pad) { x, m -> Box(m) { if (x is tv.roxy.tv.api.ListenShow) ShowTile(x, tile) else BookTile(x as tv.roxy.tv.api.ListenItem, tile) } } }
    }
    if (found == null) {
        if (error != null) item("error") { if (yours.isEmpty()) Box(Modifier.fillParentMaxSize()) { LoadError(error, onRetry = hands.again) } else NoAnswer(error.ifEmpty { "Can't reach your Roxy server." }, hands.again) }
        else item("bones") { TileBones(columns, 3, Modifier.padding(top = 10.dp).testTag("listen-finding")) }
        return
    }
    val outShows = found.shows.filter { it.showId == null || it.showId !in here }
    val outBooks = found.books.filter { it.bookId == null || it.bookId !in here }
    if (outShows.isNotEmpty() || found.showsError != null) item("out-shows") { PartHead("Podcasts") }
    items(outShows.chunked(columns), contentType = { "tiles" }) { row -> GridRow(row, columns, pad) { f, m -> Box(m) { FoundShowTile(f, tile, f.showId in mine(home) || f.feed in followed, f.feed in busy, { hands.followShow(f) }, { hands.openShow(f) }) } } }
    found.showsError?.let { item("shows-error") { NoAnswer(it, hands.again) } }
    if (outBooks.isNotEmpty() || found.booksError != null) item("out-books") { PartHead("Free audiobooks") }
    items(outBooks.chunked(columns), contentType = { "tiles" }) { row -> GridRow(row, columns, pad) { b, m -> Box(m) { FoundBookTile(b, tile, b.ref in busy) { hands.openBook(b) } } } }
    found.booksError?.let { item("books-error") { NoAnswer(it, hands.again) } }
    if (yours.isEmpty() && outShows.isEmpty() && outBooks.isEmpty() && found.showsError == null && found.booksError == null) item("nothing") {
        Box(Modifier.fillParentMaxSize()) { Scene(Icons.Outlined.SearchOff, "Nothing called \"$q\"", "Try fewer words, or the podcast's address.", tag = "listen-nothing") }
    }
}

/** A way to bring podcasts in, as a line to press. */
@Composable
private fun Way(icon: ImageVector, title: String, line: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = PhonePad, vertical = 8.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(RoxyColors.surfaceHigh), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(22.dp)) }
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground)
            Text(line, fontSize = 12.5.sp, lineHeight = 17.sp, color = RoxyColors.muted)
        }
    }
}

/** A place asked out there did not answer: said where its finds would be. */
@Composable
private fun NoAnswer(why: String, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = 8.dp, top = 6.dp).testTag("listen-no-answer"), verticalAlignment = Alignment.CenterVertically) {
        ErrorLines(why, color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        WordButton("Try again", tag = "listen-again", onClick = onRetry)
    }
}

/** How far the podcasts of another app's file are, and which could not be added. */
@Composable
private fun BringingCard(b: Bringing, onSeen: () -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(bottom = 12.dp).clip(RoundedCornerShape(16.dp)).background(RoxyColors.surfaceHigh).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("listen-bringing")) {
        val title = when {
            b.error != null -> b.error
            !b.over -> if (b.of > 0) "Adding ${b.done + 1} of ${b.of}" else "Reading the file…"
            b.failed.isEmpty() -> if (b.added == 1) "1 podcast added" else "${b.added} podcasts added"
            else -> "${b.added} added, ${b.failed.size} couldn't be"
        }
        Text(title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground)
        if (!b.over && b.of > 0) {
            Text(b.now.orEmpty(), fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            HeardBar(b.done.toFloat() / b.of, Modifier.padding(top = 10.dp))
        }
        for ((name, why) in if (all) b.failed else b.failed.take(3)) Column(Modifier.padding(top = 10.dp)) {
            Text(name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(why, fontSize = 12.5.sp, lineHeight = 17.sp, color = RoxyColors.muted)
        }
        Row(Modifier.padding(top = 6.dp)) {
            if (b.failed.size > 3) WordButton(if (all) "Show fewer" else "Show all ${b.failed.size}") { all = !all }
            Spacer(Modifier.weight(1f))
            WordButton(if (b.over) "Close" else "Stop", tag = "listen-bringing-close", onClick = onSeen)
        }
    }
}
