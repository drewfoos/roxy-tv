package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.listen.byOf
import tv.roxy.tv.listen.dayOf
import tv.roxy.tv.listen.howLong
import tv.roxy.tv.listen.numberOf
import tv.roxy.tv.listen.shareOf
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.BoneLine
import tv.roxy.tv.ui.phone.KeepsItsStart
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.Read
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.phone.rowWidth
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** What a page opens with, and why: what was heard last, else what is next in line, else the newest. */
internal fun opensWith(home: ListenHome): Pair<ListenItem, String>? =
    home.`continue`.firstOrNull()?.let { it to "Continue listening" } ?: home.next.firstOrNull()?.let { it to "Up next" } ?: home.new.firstOrNull()?.let { it to "New" }

/**
 * The side's Home as the server last said it, with the places this phone knows better: read
 * as a page of it opens, when one comes back to it, and whenever something was changed from
 * here (ListenSide.version).
 */
@Composable
internal fun rememberListenHome(): Pair<Read<ListenHome>, ListenHome?> {
    val side = RoxyApp.get(LocalContext.current).listen
    val read = rememberRead("listen-home", "your podcasts", side::homeKept, {}) { side.readHome() }
    val version by side.version.collectAsStateWithLifecycle()
    ReadsWhenChanged(version) { read.again() }
    val line by side.line.collectAsStateWithLifecycle()
    return read to remember(read.value, version, line) { read.value?.let { h -> h.copy(`continue` = h.`continue`.map(side::asKnown), next = line.map(side::asKnown), new = h.new.map(side::asKnown), books = h.books.map(side::asKnown)) } }
}

/** [again] at every other [version] than the one this page began with. */
@Composable
internal fun ReadsWhenChanged(version: Int, again: () -> Unit) {
    val seen = remember { intArrayOf(version) }
    LaunchedEffect(version) { if (version != seen[0]) { seen[0] = version; again() } }
}

/** The side's Home: what was begun, what is new, the podcasts and the books. */
@Composable
fun ListenHomePage(bottomInset: Dp, onFind: () -> Unit, onAddress: () -> Unit, onLibrary: (LibraryPart) -> Unit) {
    val (read, home) = rememberListenHome()
    ListenHomeBody(home, read.error ?: if (home == null && rememberAway()) "" else null, read.refreshing, bottomInset, onRefresh = { read.again(byHand = true) }, onFind, onAddress, onLibrary)
}

/** So many new episodes are shown at first. */
private const val NEW_SHOWN = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenHomeBody(home: ListenHome?, error: String?, refreshing: Boolean, bottomInset: Dp, onRefresh: () -> Unit, onFind: () -> Unit, onAddress: () -> Unit, onLibrary: (LibraryPart) -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().testTag("listen-home")) {
        TabHeader("Podcasts", cast = false)
        when {
            home == null && error != null -> LoadError(error, onRetry = onRefresh)
            home == null -> HomeBones()
            home.empty -> Scene(
                Icons.Outlined.Podcasts, "Nothing here yet", "Follow a podcast and its new episodes show up here. There are free audiobooks too, and your own from the server's folders.", bottomInset = bottomInset, tag = "listen-empty",
                main = SceneAction("Find something", Icons.Filled.Search, tag = "listen-empty-find", onClick = onFind), second = SceneAction("Add by address", Icons.Filled.Link, tag = "listen-empty-address", onClick = onAddress),
            )
            else -> PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) { HomeList(home, bottomInset, onLibrary) }
        }
    }
}

@Composable
private fun HomeList(home: ListenHome, bottomInset: Dp, onLibrary: (LibraryPart) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    val top = opensWith(home)
    val also = home.`continue`.filter { it.id != top?.first?.id }
    val fresh = home.new.filter { it.id != top?.first?.id }
    val tile = (rowWidth() - PhonePad - 10.dp * 2) / 2.5f
    LazyColumn(contentPadding = PaddingValues(bottom = bottomInset + 20.dp), modifier = Modifier.fillMaxSize().testTag("listen-list")) {
        if (top != null) item("hero") { Hero(top.first, top.second) }
        if (also.isNotEmpty()) item("also") { TileRow("Also begun", also, { it.id }) { BegunTile(it, tile) } }
        if (fresh.isNotEmpty()) {
            item("new") { PartHead("New episodes", Modifier.padding(top = 18.dp), count = fresh.size) }
            items(if (all) fresh else fresh.take(NEW_SHOWN), key = { "new-" + it.id }, contentType = { "row" }) { ItemRow(it) }
            if (fresh.size > NEW_SHOWN) item("more") { WordButton(if (all) "Show fewer" else "Show all ${fresh.size}", Modifier.padding(start = 6.dp), tag = "listen-new-all") { all = !all } }
        }
        if (home.shows.isNotEmpty()) item("shows") { TileRow("Your podcasts", home.shows, { it.id }, onAll = { onLibrary(LibraryPart.Podcasts) }) { ShowTile(it, tile) } }
        if (home.books.isNotEmpty()) item("books") { TileRow("Your audiobooks", home.books, { it.id }, onAll = { onLibrary(LibraryPart.Books) }) { BookTile(it, tile) } }
    }
}

@Composable
internal fun <T> TileRow(title: String, all: List<T>, id: (T) -> String, onAll: (() -> Unit)? = null, tile: @Composable (T) -> Unit) {
    Column(Modifier.padding(top = 18.dp)) {
        PartHead(title, end = onAll?.let { { WordButton("See all", tag = "listen-all", onClick = it) } })
        val state = rememberLazyListState()
        KeepsItsStart(state, all.map(id))
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) { items(all, key = id) { tile(it) } }
    }
}

/** The one to go on with, large, in the light of its cover. A press anywhere on it opens its page; the button plays. */
@Composable
private fun Hero(item: ListenItem, says: String) {
    val hands = LocalListen.current
    val live = rememberLive(item)
    Box(Modifier.fillMaxWidth().padding(horizontal = PhonePad).clip(RoundedCornerShape(18.dp)).clickable(onClickLabel = "open its page") { hands.openItem(item.id) }.testTag("listen-hero")) {
        CoverLight(item.image, Modifier.matchParentSize())
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            ListenCover(item.image, byOf(item).ifEmpty { item.title }, 112.dp, shape = RoundedCornerShape(12.dp))
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(says.uppercase(), fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp, color = ShowsColors.accent)
                Text(item.title, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                Text(listOf(byOf(item), numberOf(item), dayOf(item.publishedAt)).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 12.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayRing(live, 46.dp, lit = true)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(howLong(live), fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        shareOf(live)?.let { HeardBar(it, Modifier.padding(top = 7.dp)) }
                    }
                }
            }
        }
    }
}

/** How far into it one is, as a line. */
@Composable
internal fun HeardBar(share: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))) { Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(ShowsColors.accent)) }
}

/** What a podcast's or a book's head lies on: its cover, blurred and darkened; [fades]: into the page at its foot. */
@Composable
internal fun CoverLight(image: String?, modifier: Modifier, fades: Boolean = false) {
    Box(modifier.background(RoxyColors.surfaceHigh)) {
        // (Spread thin: the smallest copy there is.)
        rememberListenArt(image, 48.dp)?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.3f), modifier = Modifier.fillMaxSize().blur(28.dp)) }
        Box(Modifier.fillMaxSize().background(if (fades) Brush.verticalGradient(0f to RoxyColors.background.copy(alpha = 0.45f), 0.6f to RoxyColors.background.copy(alpha = 0.78f), 1f to RoxyColors.background) else Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.52f), Color.Black.copy(alpha = 0.66f)))))
    }
}

/** The page before its first answer: each thing where it will be. */
@Composable
private fun HomeBones() {
    Column(Modifier.fillMaxSize().testTag("listen-loading")) {
        Bone(Modifier.fillMaxWidth().padding(horizontal = PhonePad).height(140.dp), RoundedCornerShape(18.dp))
        BoneLine(140.dp, 18.dp, Modifier.padding(start = PhonePad, top = 28.dp, bottom = 16.dp))
        RowBones(5)
    }
}
