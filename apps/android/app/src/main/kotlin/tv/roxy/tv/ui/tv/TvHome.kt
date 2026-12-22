@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package tv.roxy.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.HomeRow
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.home.HeroPick
import tv.roxy.tv.ui.home.HomeUiState
import tv.roxy.tv.ui.home.HomeViewModel
import tv.roxy.tv.ui.phone.OnUserDataChanged
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.components.retryEachFrame

/** The hero block's height; the first row's title shows under it, as on Crunchyroll. */
private val HeroHeight = 455.dp

/** A focused row is scrolled to sit this far down the page: the row above keeps its captions in view. */
private val RowPin = 105.dp

/**
 * Home: the hero (what you are in the middle of, else the newest arrival: key art, logo,
 * facts, synopsis, START WATCHING / MORE INFO) over the rows from GET /v1/home. Continue
 * Watching is 16:9 cards, the other rows posters.
 */
@Composable
fun TvHome(onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, onUnauthorized: () -> Unit, refreshTick: Int = 0) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val vm: HomeViewModel = viewModel { HomeViewModel(app.api, libraryVersion = { app.items.version }, away = { !app.server.online.value }) }
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val memory = rememberFocusMemory()
    val listState = rememberLazyListState()
    // The rail hands focus to the hero's button, or to the card that had it.
    RegisterPageEntry { memory.restore("hero/play") }
    // Home chosen on the rail while already on Home: reload, back to the top, focus the hero.
    LaunchedEffect(refreshTick) {
        if (refreshTick == 0) return@LaunchedEffect
        vm.load(silent = true)
        listState.scrollToItem(0)
        memory.key = "hero/play"
        retryEachFrame("home: hero after Home on the rail") { memory.restore("hero/play") }
    }

    // (Re)load on every return to the foreground so progress made in the player shows up.
    var resumedAt by remember { mutableStateOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumedAt = android.os.SystemClock.elapsedRealtime()
        vm.load(silent = state is HomeUiState.Ready)
    }
    // Back from the player the window comes back with nothing focused, and the reload that
    // follows can swap the hero (Newly Added -> Continue Watching) under the button. Put focus
    // back on what had it (the button that started playback) once now and after the reload.
    val heroId = (state as? HomeUiState.Ready)?.let { r -> (r.heroes.firstOrNull()?.play ?: r.hero)?.id }
    val readyRows = (state as? HomeUiState.Ready)?.rows
    LaunchedEffect(resumedAt, heroId, readyRows) {
        if (resumedAt == 0L || android.os.SystemClock.elapsedRealtime() - resumedAt > 8_000) return@LaunchedEffect
        // Short budgets here: each miss falls through to the next choice.
        if (retryEachFrame("home: focus after the player", budgetMs = 300) { memory.restore("hero/play") }) return@LaunchedEffect
        // The card that had focus left its row (the finished episode was replaced by the next
        // one in Continue Watching) and the hero is scrolled away: take the row's first card,
        // else go back to the top and the hero. Before, nothing was focused at all.
        val rowKey = memory.key?.substringBefore('/')
        val first = readyRows?.let { tvRows(it) }?.firstOrNull { it.key == rowKey }?.items?.firstOrNull()
        if (first != null && retryEachFrame("home: first card of $rowKey", budgetMs = 300) { memory.restore("$rowKey/${first.id}") }) return@LaunchedEffect
        listState.scrollToItem(0)
        memory.key = "hero/play"
        retryEachFrame("home: hero fallback") { memory.restore("hero/play") }
    }
    OnUserDataChanged { vm.load(silent = true) }
    // Hold OK on an episode or film in a row: play from the start, go to its show / film,
    // mark it watched, file info.
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var menuInContinue by remember { mutableStateOf(false) } // held in Continue Watching: it can be taken off
    // Hold OK on a show or film poster (or the banner): its menu (TvTitleMenu).
    var titleMenuFor by remember { mutableStateOf<Item?>(null) }

    fun open(item: Item) {
        when {
            item.isSeries -> onOpenSeries(item)
            item.isMovie -> onOpenMovie(item)
            item.isEpisode -> scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } }
            item.isSeason -> item.seriesId?.let { onOpenSeries(Item(id = it, type = "series", title = item.seriesTitle ?: item.title)) }
        }
    }

    menuFor?.let { item ->
        TvItemMenu(
            item,
            onPlayFromStart = { scope.launch { playItem(context, item, fromStart = true).onFailure { Timber.w(it, "play failed") } } },
            onGoTo = when {
                item.isEpisode -> item.seriesId?.let { sid -> { onOpenSeries(Item(id = sid, type = "series", title = item.seriesTitle ?: item.title)) } }
                item.isMovie -> { { onOpenMovie(item) } }
                else -> null
            },
            onDismiss = { menuFor = null },
            inContinue = menuInContinue,
        )
    }
    titleMenuFor?.let { item ->
        TvTitleMenu(item, onDismiss = { titleMenuFor = null }, onOpen = { if (item.isMovie) onOpenMovie(item) else onOpenSeries(item) })
    }
    when (val s = state) {
        HomeUiState.Loading -> HomeSkeleton()
        is HomeUiState.Error -> if (s.offline && !s.unauthorized) {
            tv.roxy.tv.ui.components.OnServerBack { vm.load() }
            tv.roxy.tv.ui.components.TvOfflinePage(onRetry = { vm.load() }, takeFocus = false, button = Modifier.focusKey(memory, "retry"))
            LaunchedEffect(Unit) { memory.restore("retry") }
        } else Column(modifier = Modifier.fillMaxSize().padding(start = TvDims.ContentStart, top = 160.dp)) {
            Text(if (s.unauthorized) "Your session has expired." else "Could not load the library", color = RoxyColors.error, fontSize = 20.sp)
            Text(
                s.message,
                color = RoxyColors.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp, bottom = 20.dp),
            )
            // The server restarted or the Wi-Fi dropped: reload once it answers again.
            if (!s.unauthorized) tv.roxy.tv.ui.components.OnServerBack { vm.load() }
            Row {
                if (s.unauthorized) TvButton("Sign in again", onClick = onUnauthorized, modifier = Modifier.focusKey(memory, "retry"))
                else TvButton("Retry", onClick = { vm.load() }, modifier = Modifier.focusKey(memory, "retry"))
            }
            LaunchedEffect(Unit) { memory.restore("retry") }
        }
        is HomeUiState.Ready -> {
            val hero = s.heroes.firstOrNull() ?: s.hero?.let { HeroPick(it, it) }
            val pin = with(LocalDensity.current) { RowPin.roundToPx() }
            // The focused row drives the page scroll through a flow: no recomposition per focus
            // change. The hero pins the page to its top; a row sits RowPin below the top.
            val focusedRow = remember { mutableStateOf(-1) }
            LaunchedEffect(listState) { snapshotFlow { focusedRow.value }.collectLatest { if (it == 0) listState.animateScrollToItem(0) else if (it > 0) listState.animateScrollToItem(it, -pin) } }
            val rows = remember(s.rows) { tvRows(s.rows) }
            // Each row remembers its last focused card, so Up / Down between rows (and Down
            // from the hero) land there instead of on whatever card happens to be nearest.
            // A plain map, read only when the remote moves between rows (see TvRow): a state
            // map read in composition made every card focus recompose every row.
            val lastInRow = remember { HashMap<String, String>() }
            // A remembered card that has since left its row (a show finished and dropped out
            // of Continue Watching) would point Up / Down at nothing: fall back to the first card.
            fun lastKey(i: Int): String? = rows.getOrNull(i)?.let { r ->
                lastInRow[r.key]?.takeIf { k -> r.items.any { "${r.key}/${it.id}" == k } } ?: r.items.firstOrNull()?.let { "${r.key}/${it.id}" }
            }
            RestoreFocus(memory, listState, rows, pin, fallback = "hero/play")
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoBringIntoView) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item(key = "hero") {
                    Hero(
                        pick = hero, api = app.api, memory = memory,
                        onPlay = { play -> if (play.isEpisode || play.isMovie) scope.launch { playItem(context, play).onFailure { Timber.w(it, "play failed") } } else open(play) },
                        onInfo = { title -> open(title) },
                        onHold = { title -> titleMenuFor = title },
                        onFocused = { focusedRow.value = 0 },
                        downKey = { lastKey(0) },
                        upNext = hero != null && rows.firstOrNull { it.key == "continue" }?.items?.any { it.id == hero.play.id } == true,
                    )
                }
                itemsIndexed(rows, key = { _, r -> r.key }) { i, row ->
                    TvRow(
                        title = row.title, rowKey = row.key, items = row.items, api = app.api, memory = memory,
                        onClick = ::open, onRowFocused = { key -> lastInRow[row.key] = key; focusedRow.value = i + 1 }, thumbs = row.key == "continue",
                        upKey = { if (i == 0) "hero/play" else lastKey(i - 1) }, downKey = { lastKey(i + 1) },
                        // Hold OK: episodes (and everything in Continue Watching) open the
                        // options menu; a show or film poster goes on or off the Watchlist.
                        onLongClick = { item -> menuInContinue = row.key == "continue"; if (row.key == "continue" || item.isEpisode) menuFor = item else titleMenuFor = item },
                    )
                }
                item(key = "footer") {
                    if (rows.isEmpty()) PageMessage("The library is empty. Scan a library on the server first.")
                    Spacer(Modifier.height(48.dp))
                }
            }
            }
        }
    }
}

/**
 * Puts focus back where it was when the page is (re)created: the hero's button at first,
 * the last focused card after a title page. A card in a row that is not composed yet is
 * reached by scrolling its row into place first.
 */
@Composable
private fun RestoreFocus(memory: FocusMemory, listState: LazyListState, rows: List<HomeRow>, pin: Int, fallback: String) {
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(rows.isNotEmpty()) {
        if (done || rows.isEmpty()) return@LaunchedEffect
        val key = memory.key
        val rowIndex = key?.let { k -> rows.indexOfFirst { k.startsWith(it.key + "/") } } ?: -1
        if (rowIndex >= 0) listState.scrollToItem(rowIndex + 1, -pin)
        repeat(6) {
            withFrameNanos { }
            if (memory.restore(fallback)) { done = true; return@LaunchedEffect }
        }
    }
}

/**
 * The same rows as the phone's Home, from the server's: Recently added (shows and movies
 * together, newest first), Continue Watching, then Series and Movies. The server's
 * new-episodes row is not shown.
 */
private fun tvRows(rows: List<HomeRow>): List<HomeRow> {
    fun row(key: String) = rows.firstOrNull { it.key == key }?.items.orEmpty()
    val recent = (row("series") + row("recentMovies")).sortedByDescending { it.dateCreated.orEmpty() }.take(20)
    return buildList {
        if (recent.isNotEmpty()) add(HomeRow("recent", "Recently added", recent))
        row("continue").takeIf { it.isNotEmpty() }?.let { add(HomeRow("continue", "Continue Watching", it)) }
        row("series").takeIf { it.isNotEmpty() }?.let { add(HomeRow("series", "Series", it)) }
        row("movies").takeIf { it.isNotEmpty() }?.let { add(HomeRow("movies", "Movies", it)) }
    }
}

/**
 * Home while the server answers (slow Wi-Fi, a server waking up): the hero's copy and
 * buttons and the first row of posters as blocks in their real places, so nothing jumps
 * when the page arrives. One slow pulse, drawn only (see [SkeletonBlock]).
 */
@Composable
private fun HomeSkeleton() {
    val pulse = rememberSkeletonPulse()
    Box(modifier = Modifier.fillMaxSize()) {
        // Where the key art will be: a faint panel at the right of the hero.
        Box(modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.58f).height(HeroHeight).background(Brush.horizontalGradient(0f to Color.Transparent, 1f to RoxyColors.surface)))
        Column(modifier = Modifier.padding(start = TvDims.ContentStart, top = 112.dp)) {
            SkeletonBlock(pulse, Modifier.width(130.dp).height(16.dp))
            Spacer(Modifier.height(18.dp))
            SkeletonBlock(pulse, Modifier.width(250.dp).height(76.dp))
            Spacer(Modifier.height(16.dp))
            SkeletonBlock(pulse, Modifier.width(320.dp).height(16.dp))
            Spacer(Modifier.height(14.dp))
            SkeletonBlock(pulse, Modifier.width(440.dp).height(15.dp))
            Spacer(Modifier.height(8.dp))
            SkeletonBlock(pulse, Modifier.width(360.dp).height(15.dp))
            Spacer(Modifier.height(26.dp))
            Row {
                SkeletonBlock(pulse, Modifier.width(210.dp).height(TvDims.HeroButtonHeight), radius = 2.dp)
                Spacer(Modifier.width(18.dp))
                SkeletonBlock(pulse, Modifier.width(150.dp).height(TvDims.HeroButtonHeight), radius = 2.dp)
            }
        }
        Column(modifier = Modifier.padding(top = HeroHeight + 10.dp)) {
            SkeletonBlock(pulse, Modifier.padding(start = TvDims.ContentStart).width(170.dp).height(20.dp))
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.padding(start = TvDims.ContentStart), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(7) {
                    Column {
                        SkeletonBlock(pulse, Modifier.width(TvDims.PosterCardWidth).aspectRatio(2f / 3f), radius = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        SkeletonBlock(pulse, Modifier.width(TvDims.PosterCardWidth * 0.7f).height(13.dp))
                    }
                }
            }
        }
    }
}

/**
 * Crunchyroll's hero: full-bleed key art fading into the page at the bottom and under the
 * copy at the left; the logo (or the name), the facts line, two lines of synopsis, then
 * START WATCHING / CONTINUE and MORE INFO.
 */
@Composable
private fun Hero(pick: HeroPick?, api: RoxyApi, memory: FocusMemory, onPlay: (Item) -> Unit, onInfo: (Item) -> Unit, onFocused: () -> Unit, downKey: () -> String?, upNext: Boolean = false, onHold: (Item) -> Unit = {}) {
    Box(modifier = Modifier.fillMaxWidth().height(HeroHeight)) {
        if (pick == null) {
            Column(modifier = Modifier.padding(start = TvDims.ContentStart, top = 160.dp)) {
                Text("Nothing to show yet", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text("Add media on the server and scan the library.", color = RoxyColors.muted, fontSize = 16.sp)
            }
            return
        }
        val title = pick.title
        val play = pick.play
        val art = api.imageUrl(title, "backdrop", widthPx(960.dp)) ?: api.imageUrl(play, "thumb", widthPx(960.dp))
        RoxyImage(art, "", modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
        // Dark under the copy (left) and into the page (bottom); near-black under the rail.
        // Each scrim covers only the strip it tints (left 55 %, bottom 45 %): fill rate is the TV's budget.
        // Near-solid under the copy's column so the facts and synopsis read over bright art.
        Box(modifier = Modifier.fillMaxWidth(0.62f).fillMaxHeight().background(Brush.horizontalGradient(0f to RoxyColors.background.copy(alpha = 0.97f), 0.5f to RoxyColors.background.copy(alpha = 0.85f), 1f to Color.Transparent)))
        Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.45f).align(Alignment.BottomCenter).background(Brush.verticalGradient(0f to Color.Transparent, 1f to RoxyColors.background)))

        Column(modifier = Modifier.padding(start = TvDims.ContentStart, top = 112.dp).widthIn(max = 460.dp)) {
            // Part-way through, or the next episode of a show in Continue Watching.
            val tag = if ((play.userData?.positionMs ?: 0L) > 0 || upNext) "Continue Watching" else "Newly Added"
            Text(tag, color = RoxyColors.onBackground, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Box(modifier = Modifier.height(90.dp).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
                val logo = api.imageUrl(title, "logo", widthPx(420.dp))
                if (logo != null) {
                    AsyncImage(model = logo, contentDescription = title.title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, modifier = Modifier.fillMaxWidth(0.5f).heightIn(max = 90.dp))
                } else {
                    Text(title.title, fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(14.dp))
            FactsLine(title, play)
            Spacer(Modifier.height(10.dp))
            val synopsis = title.overview?.takeIf { it.isNotBlank() } ?: play.overview.orEmpty()
            Text(synopsis, color = TvCopy, fontSize = 17.sp, lineHeight = 20.sp, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TvShadowed)
            Spacer(Modifier.height(24.dp))
            Row {
                val started = (play.userData?.positionMs ?: 0L) > 0
                val label = if (play.isEpisode && (started || (play.indexAired ?: 1) > 1)) "Continue: ${episodeShort(play)}" else if (started) "Continue" else "Start watching"
                // Focus on either button pins the page to the top.
                val down = Modifier.moveVertically(memory, up = { null }, down = downKey)
                // Holding OK on either button puts the show or film on the Watchlist (or takes it off).
                TvButton(label, play = true, onClick = { onPlay(play) }, modifier = Modifier.focusKey(memory, "hero/play").then(down), onFocused = onFocused, onLongClick = { onHold(title) })
                Spacer(Modifier.width(18.dp))
                TvButton("More info", onClick = { onInfo(title) }, modifier = Modifier.focusKey(memory, "hero/info").then(down), onFocused = onFocused, onLongClick = { onHold(title) })
            }
        }
    }
}
