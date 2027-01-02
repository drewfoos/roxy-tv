package tv.roxy.tv.ui.phone.manga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ContinueReading
import tv.roxy.tv.api.MangaHome
import tv.roxy.tv.api.MangaSeries
import tv.roxy.tv.api.ShelfSeries
import tv.roxy.tv.manga.Featured
import tv.roxy.tv.manga.MANGA_SORTS
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.manga.Run
import tv.roxy.tv.manga.featured
import tv.roxy.tv.manga.found
import tv.roxy.tv.manga.plural
import tv.roxy.tv.manga.sorted
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.BoneLine
import tv.roxy.tv.ui.phone.GridSkeleton
import tv.roxy.tv.ui.phone.KeepsItsStart
import tv.roxy.tv.ui.phone.PageMenu
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.PlayButton
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.phone.takesTouches
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** What the manga Home's presses do. */
class MangaHomeHands(
    val openSeries: (MangaSeries) -> Unit,
    /** Opens the reader on the volume of this id. */
    val read: (String) -> Unit,
    val type: (String) -> Unit = {},
    val look: (MangaLook) -> Unit = {},
    val again: () -> Unit = {},
    val shelfAgain: () -> Unit = {},
)

/**
 * The manga side's Home: what is being read, what was saved, then the whole library as
 * books on a shelf or as covers, with a search and an order. [asked]: words to look for,
 * from a genre pressed on a series' page.
 */
@Composable
fun MangaHomePage(bottomInset: Dp, asked: String?, onAsked: () -> Unit, onOpenSeries: (MangaSeries) -> Unit, onRead: (String) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val reading = app.manga
    val look by app.prefs.mangaLook.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val home = rememberRead("home", "your manga", { reading.homes[""] }, { reading.homes[""] = it }) { reading.places.after { app.api.manga.home() } }
    // Asked for beside the page's own answer, not after it.
    val shelf = rememberRead("shelf", "your shelf", { reading.shelves[""] }, { reading.shelves[""] = it }, on = look.shelf) { reading.places.after { app.api.manga.shelf() } }
    var typed by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(asked) { if (asked != null) { typed = asked; onAsked() } }
    BackHandler(enabled = typed.isNotEmpty()) { typed = "" }
    val hands = MangaHomeHands(
        onOpenSeries, onRead, type = { typed = it }, look = { scope.launch { app.prefs.setMangaLook(it) } },
        again = { home.again(byHand = true); if (look.shelf) shelf.again() }, shelfAgain = { shelf.again() },
    )
    MangaHomeBody(home.value, home.error ?: if (home.value == null && rememberAway()) "" else null, home.refreshing, shelf.value, shelf.error, look, typed, bottomInset, hands)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaHomeBody(
    home: MangaHome?, error: String?, refreshing: Boolean, shelf: List<ShelfSeries>?, shelfError: String?,
    look: MangaLook, typed: String, bottomInset: Dp, hands: MangaHomeHands,
) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    var headPx by remember { mutableIntStateOf(0) }
    val head = maxOf(with(density) { headPx.toDp() }, WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 52.dp)
    Box(Modifier.fillMaxSize().testTag("manga-home")) {
        when {
            home == null && error != null -> LoadError(error, onRetry = hands.again)
            home == null -> HomeSkeleton(head)
            home.series.isEmpty() -> Scene(
                Icons.Outlined.AutoStories, "No manga yet", "Volumes (.cbz, .cbr) in a manga folder show up here, a folder for each series. Folders are added in Roxy on the web, under Library settings.",
                bottomInset = bottomInset, tag = "manga-empty", main = SceneAction("Look again", Icons.Filled.Refresh, onClick = hands.again),
            )
            else -> PullToRefreshBox(isRefreshing = refreshing, onRefresh = hands.again, modifier = Modifier.fillMaxSize()) {
                Library(home, shelf, shelfError, look, typed, bottomInset, head, list, hands)
            }
        }
        // The tab's head lies on the picture at first, and on black once the page has moved under it.
        val dark by remember(home == null) { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 120 || typed.isNotEmpty() } }
        Box(
            Modifier.fillMaxWidth().background(if (dark) SolidColor(RoxyColors.background.copy(alpha = 0.94f)) else Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.62f), Color.Transparent)))
                .statusBarsPadding().onSizeChanged { headPx = it.height }.takesTouches(),
        ) { TabHeader("Manga", cast = false) }
    }
}

@Composable
private fun Library(
    home: MangaHome, shelf: List<ShelfSeries>?, shelfError: String?, look: MangaLook, typed: String, bottomInset: Dp, head: Dp,
    list: androidx.compose.foundation.lazy.LazyListState, hands: MangaHomeHands,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val room = maxWidth - PhonePad * 2
    val searching = typed.isNotBlank()
    val shown = remember(home, typed, look.sort) { sorted(found(home.series, typed), look.sort) }
    val saved = remember(home) { home.series.filter { it.favorite } }
    val also = home.`continue`.drop(1)
    val books = remember(shelf, shown) {
        val byId = shelf.orEmpty().associateBy { it.id }
        shown.mapNotNull { s -> byId[s.id]?.takeIf { it.volumes.isNotEmpty() }?.let { Run(s.id, it.volumes, s.title, it.backs) } }
    }
    val boards = rememberBoards(books, room)
    val state = rememberShelf()
    val shelfHands = remember(home, hands) { ShelfHands(open = { hands.read(it.id) }, series = { id -> home.series.find { it.id == id }?.let(hands.openSeries) }) }
    val (columns, cover) = gridOf(room)
    val rowCover = ((maxWidth - PhonePad - 20.dp) / 2.7f).coerceAtMost(168.dp)
    val pad = Modifier.padding(horizontal = PhonePad)
    LazyColumn(state = list, contentPadding = PaddingValues(bottom = bottomInset + 20.dp), modifier = Modifier.fillMaxSize().putsBooksBack(state).testTag("manga-list")) {
        if (searching) item("head") { Spacer(Modifier.height(head + 8.dp)) }
        else {
            featured(home)?.let { item("hero") { Hero(it, head, hands) } }
            if (also.isNotEmpty()) item("also") {
                CoverRow("Also reading", also, { it.series.id }) { ContinueTile(it, rowCover, Modifier.width(rowCover)) { hands.read(it.volume.id) } }
            }
            if (saved.isNotEmpty() && saved.size < home.series.size) item("saved") {
                CoverRow("Saved", saved, { it.id }) { SeriesTile(it, rowCover, Modifier.width(rowCover)) { hands.openSeries(it) } }
            }
        }
        item("library") { LibraryHead(if (searching) "Found" else "All manga", shown.size, typed, look, hands, pad.padding(top = if (searching) 0.dp else 28.dp)) }
        when {
            shown.isEmpty() -> item("none") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing called \"${typed.trim()}\"", fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground)
                    Text("Search looks through titles, authors and genres.", fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 6.dp))
                }
            }
            look.shelf && shelf == null && shelfError != null -> item("shelf-error") {
                // (The library is there and its shelf is not: said in its place, the covers one press away.)
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp).testTag("manga-shelf-error"), horizontalAlignment = Alignment.CenterHorizontally) {
                    tv.roxy.tv.ui.components.ErrorLines(shelfError, color = RoxyColors.onBackground, fontSize = 15.sp, lineHeight = 21.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    tv.roxy.tv.ui.phone.GreyButton("Try again", Modifier.padding(top = 14.dp), icon = Icons.Filled.Refresh, onClick = hands.shelfAgain)
                }
            }
            look.shelf && shelf == null -> items(3, key = { "bone-$it" }) { BoardBone(boards.high, pad) }
            look.shelf -> boardItems("wall", boards, state, shelfHands, pad)
            else -> items(shown.chunked(columns), key = { it.first().id }, contentType = { "covers" }) { row ->
                GridRow(row, columns, pad.padding(bottom = 14.dp)) { s, m -> SeriesTile(s, cover, m) { hands.openSeries(s) } }
            }
        }
    }
}

@Composable
private fun <T> CoverRow(title: String, all: List<T>, id: (T) -> String, tile: @Composable (T) -> Unit) {
    Column(Modifier.padding(top = 26.dp)) {
        Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(start = PhonePad, bottom = 10.dp))
        val state = rememberLazyListState()
        KeepsItsStart(state, all.map(id))
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(all, key = id) { tile(it) } }
    }
}

/**
 * What the page opens with: the volume being read (or a series to begin), over the series'
 * banner, or its cover blurred. A press anywhere on it opens the series; the button reads.
 */
@Composable
private fun Hero(it: Featured, head: Dp, hands: MangaHomeHands) {
    val app = RoxyApp.get(LocalContext.current)
    val s = it.series
    val e = it.entry
    Box(Modifier.fillMaxWidth().clickable(onClickLabel = "open the series") { hands.openSeries(s) }.testTag("manga-hero")) {
        Backdrop(s, Modifier.matchParentSize(), veil = 0.68f)
        Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = head + 34.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
            val picture = s.cover ?: e?.volume?.cover
            RoxyImage(picture?.let { c -> app.api.manga.artUrl(c, widthPx(112.dp)) }, s.title, Modifier.width(112.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(if (e == null) "START SOMETHING" else if (e.next) "NEXT UP" else "CONTINUE READING", fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp, color = ShowsColors.accent)
                Text(s.title, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                Text(heroFacts(s), fontSize = 13.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                if (e != null) Place(e, Modifier.padding(top = 8.dp))
                PlayButton(
                    if (e == null) "Take a look" else if (e.next) "Read ${e.volume.name}" else "Continue", Modifier.padding(top = 12.dp).testTag("manga-hero-read"), icon = Icons.AutoMirrored.Filled.MenuBook, height = 42.dp, pill = true,
                    container = ShowsColors.accent, content = ShowsColors.onAccent,
                ) { if (e == null) hands.openSeries(s) else hands.read(e.volume.id) }
            }
        }
    }
}

private fun heroFacts(s: MangaSeries): String = (listOfNotNull(tv.roxy.tv.ui.ratingLine(s.score), s.year?.toString()) + s.genres.take(3)).joinToString(" · ")

/** The volume, how far into it, and the bar that says the same. */
@Composable
private fun Place(e: ContinueReading, modifier: Modifier) {
    val page = e.volume.progress?.page ?: 0
    Column(modifier) {
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp))
                append(e.volume.name)
                pop()
                append("   " + if (e.next) plural(e.volume.pages, "page") else "Page ${page + 1} of ${e.volume.pages}".replace(' ', '\u00A0')) // (kept together: it is the whole of it that goes to the next line)
            },
            fontSize = 13.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.72f), maxLines = 2,
        )
        if (!e.next && e.volume.pages > 0) Bar((page + 1f) / e.volume.pages, Modifier.padding(top = 7.dp))
    }
}

@Composable
internal fun Bar(part: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))) {
        Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(ShowsColors.accent))
    }
}

/** A series' banner, or its cover blurred, fading into the page. */
@Composable
internal fun Backdrop(s: MangaSeries, modifier: Modifier, /** How dark it is where words begin on it: a banner may be white there. */ veil: Float = 0.45f) {
    val app = RoxyApp.get(LocalContext.current)
    val tint = remember(s.color) { s.color?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() } ?: RoxyColors.accentDark }
    Box(modifier.background(Brush.verticalGradient(listOf(androidx.compose.ui.graphics.lerp(tint, RoxyColors.background, 0.62f), RoxyColors.background)))) {
        val picture = s.banner ?: s.cover
        if (picture != null) AsyncImage(
            // (A cover is spread thin here: the smallest copy there is.)
            model = app.api.manga.artUrl(picture, if (s.banner != null) 1920 else 160), contentDescription = null, contentScale = ContentScale.Crop,
            alignment = androidx.compose.ui.BiasAlignment(0f, -0.4f),
            modifier = Modifier.fillMaxSize().then(if (s.banner == null) Modifier.blur(22.dp) else Modifier),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to RoxyColors.background.copy(alpha = 0.10f), 0.35f to RoxyColors.background.copy(alpha = veil), 0.72f to RoxyColors.background.copy(alpha = 0.86f), 1f to RoxyColors.background)))
    }
}

@Composable
private fun LibraryHead(title: String, count: Int, typed: String, look: MangaLook, hands: MangaHomeHands, modifier: Modifier) {
    Column(modifier.padding(bottom = if (look.shelf) 6.dp else 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1)
            Text("$count", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(start = 8.dp).testTag("manga-count"))
            Spacer(Modifier.weight(1f))
            ShelfSwitch(look.shelf, onChange = { hands.look(look.copy(shelf = it)) })
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val focus = LocalFocusManager.current
            Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(RoxyColors.surfaceHigh).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (typed.isEmpty()) Text("Title, author, genre", fontSize = 15.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicTextField(
                        value = typed, onValueChange = hands.type, singleLine = true, textStyle = TextStyle(color = RoxyColors.onBackground, fontSize = 15.sp), cursorBrush = SolidColor(ShowsColors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search your manga" }.testTag("manga-search"),
                    )
                }
                if (typed.isNotEmpty()) Icon(
                    Icons.Filled.Close, contentDescription = "Clear the search", tint = RoxyColors.muted,
                    modifier = Modifier.size(36.dp).clip(CircleShape).clickable { hands.type("") }.padding(8.dp).testTag("manga-search-clear"),
                )
            }
            Box(Modifier.padding(start = 6.dp).widthIn(max = 150.dp)) {
                var open by remember { mutableStateOf(false) }
                Row(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.DropdownList, onClickLabel = "change the order") { open = true }.padding(start = 10.dp, end = 2.dp).testTag("manga-sort"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(MANGA_SORTS.find { it.first == look.sort }?.second ?: MANGA_SORTS[0].second, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(22.dp))
                }
                PageMenu(expanded = open, onDismissRequest = { open = false }) {
                    for ((by, words) in MANGA_SORTS) MenuLine(words, on = by == look.sort) { open = false; hands.look(look.copy(sort = by)) }
                }
            }
        }
    }
}

/** The page before its first answer: each thing where it will be. */
@Composable
private fun HomeSkeleton(head: Dp) {
    Column(Modifier.fillMaxSize().padding(top = head + 34.dp).testTag("manga-loading")) {
        Row(Modifier.padding(horizontal = PhonePad), verticalAlignment = Alignment.Bottom) {
            Bone(Modifier.width(112.dp).aspectRatio(2f / 3f), RoundedCornerShape(8.dp))
            Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BoneLine(130.dp); BoneLine(200.dp, 22.dp); BoneLine(160.dp)
                Bone(Modifier.width(140.dp).height(42.dp), CircleShape)
            }
        }
        BoneLine(130.dp, 18.dp, Modifier.padding(start = PhonePad, top = 30.dp, bottom = 12.dp))
        GridSkeleton(rows = 2)
    }
}

/** An empty board: the shelf is on its way. */
@Composable
private fun BoardBone(high: Int, modifier: Modifier) {
    Column(modifier.padding(top = 26.dp)) {
        Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) { repeat(9) { Bone(Modifier.width(24.dp).height(high.dp), RoundedCornerShape(2.dp)) } }
        Spacer(Modifier.height(7.dp))
        Box(Modifier.fillMaxWidth().height(20.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF22222A)))
    }
}
