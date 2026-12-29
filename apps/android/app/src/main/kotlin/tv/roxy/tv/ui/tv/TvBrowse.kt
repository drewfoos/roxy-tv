package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.LibrarySearch
import tv.roxy.tv.ui.Searched
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.searched
import tv.roxy.tv.ui.whyLine
import tv.roxy.tv.ui.theme.RoxyColors

/*
 * Browse and Search, as Crunchyroll's TV app lays them out: a category list at the left
 * (Newly Added, A-Z, Series, Movies, then every genre in the library) with the accent focus
 * bar, and five posters across at the right. Both pages read one list of the library's
 * titles, sorted and filtered off the main thread.
 */

private val CategoryWidth = 230.dp
private val CategoryStart = TvDims.RailWidth + 15.dp
private const val BrowseColumns = 5
private const val SearchColumns = 6

/** A way of slicing the library: a label, an icon for the fixed ones, and the rule. */
private class Category(val key: String, val label: String, val icon: ImageVector? = null, val pick: (List<Item>) -> List<Item>)

private fun categories(all: List<Item>): List<Category> {
    val byTitle = compareBy<Item> { it.sortTitle ?: it.title.lowercase() }
    val fixed = listOf(
        Category("new", "Newly Added", Icons.Filled.Bolt) { it.sortedByDescending { x -> x.dateCreated.orEmpty() } },
        Category("az", "A-Z", Icons.Filled.SortByAlpha) { it.sortedWith(byTitle) },
        Category("series", "Series", Icons.Filled.Tv) { it.filter { x -> x.isSeries }.sortedWith(byTitle) },
        Category("movies", "Movies", Icons.Filled.Movie) { it.filter { x -> x.isMovie }.sortedWith(byTitle) },
    )
    val genres = all.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
    return fixed + genres.map { g -> Category("genre:$g", g) { it.filter { x -> g in x.genres }.sortedWith(byTitle) } }
}

/** The library list Browse and Search share, kept across visits for a few minutes. */
private object LibraryCache {
    const val FRESH_MS = 5 * 60_000L
    @Volatile var items: List<Item>? = null
    @Volatile var at = 0L
    /** What Browse's grid showed last, and of which category: a page come back to has its cards in the first frame, and the remote its card. */
    @Volatile var shown: Pair<String, List<Item>>? = null
    private var whose = ""

    /** Kept for [who] (a server and a profile on it): another's library and watched marks are not shown for these minutes. */
    fun of(who: String): LibraryCache {
        if (who != whose) { whose = who; items = null; at = 0; shown = null }
        return this
    }
}

/** The library for Browse and Search: the titles, the error when they could not be read, and a way to ask again. */
private class Library(val items: List<Item>?, val error: String?, val retry: () -> Unit) {
    operator fun component1() = items
    operator fun component2() = error
    operator fun component3() = retry
}

/**
 * The library's series and movies. Shown from [LibraryCache] at once; asked again only when
 * that is a few minutes old. It used to be fetched on every resume, so each return from a
 * title page downloaded the whole library again.
 */
@Composable
private fun rememberLibrary(): Library {
    val app = RoxyApp.get(LocalContext.current)
    // The page's own scope: leaving the page cancels the fetch instead of finishing it into nothing.
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(LibraryCache.of(app.prefs.session.value.let { "${it.serverId.ifEmpty { it.serverUrl }}/${it.profileId}" }).items) }
    var error by remember { mutableStateOf<String?>(null) }
    fun fetch() = scope.launch {
        runCatching { app.api.allItems(type = "series,movie", recursive = true, sort = "title").items }
            .onSuccess { items = it; error = null; LibraryCache.items = it; LibraryCache.at = System.currentTimeMillis() }
            .onFailure { if (items == null) error = tv.roxy.tv.data.friendlyError(it, "the library") }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (LibraryCache.items != null && System.currentTimeMillis() - LibraryCache.at < LibraryCache.FRESH_MS) {
            items = LibraryCache.items
            return@LifecycleEventEffect
        }
        fetch()
    }
    // Failed while the server was away: fill in once it answers again.
    tv.roxy.tv.ui.components.OnServerBack { if (items == null) fetch() }
    // A film finished or marked: its "Watched" badge must not wait out the cache.
    tv.roxy.tv.ui.phone.OnUserDataChanged { LibraryCache.at = 0; fetch() }
    // Asked again by hand: the error goes (the page shows it is loading) until the answer.
    return Library(items, error, retry = { error = null; fetch() })
}

@Composable
fun TvBrowse(onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit) {
    val (all, error, retry) = rememberLibrary()
    val memory = rememberFocusMemory()
    var selected by rememberSaveable { mutableStateOf("new") }
    RegisterPageEntry { memory.restore("cat/$selected") }
    val cats = remember(all) { categories(all.orEmpty()) }
    // What the grid shows, and of which category. Sorting and filtering happen off the main
    // thread; the grid keeps the last result meanwhile.
    var shown by remember { mutableStateOf(LibraryCache.shown?.takeIf { it.first == selected } ?: ("" to emptyList())) }
    // A category's list is a list of its own, begun at its top with its first card there; the one
    // come back to from a title is where it was left. (One state for all of them was sent to its
    // top when the category changed, a moment before its cards did: it ended a row or more down.)
    val gridState = rememberSaveable(shown.first, saver = LazyGridState.Saver) { LazyGridState() }
    val lastCard = remember { arrayOfNulls<String>(1) }
    // Right from a category: the card last focused in the grid when it is still on screen,
    // else the first card on screen. A fixed "first card" was a dead end once the grid had
    // scrolled (the card was no longer composed).
    fun gridTarget(): androidx.compose.ui.focus.FocusRequester {
        val onScreen = gridState.layoutInfo.visibleItemsInfo.map { "browse/${it.key}" }
        val k = lastCard[0]?.takeIf { it in onScreen } ?: onScreen.firstOrNull() ?: "browse/first"
        return memory.requester(k)
    }
    LaunchedEffect(all, selected) {
        val source = all ?: return@LaunchedEffect
        val cat = cats.firstOrNull { it.key == selected } ?: cats.first()
        shown = cat.key to withContext(Dispatchers.Default) { cat.pick(source) }
        LibraryCache.shown = shown
    }
    Column(modifier = Modifier.fillMaxSize()) {
        PageTitle("Browse")
        if (all == null && error != null) { tv.roxy.tv.ui.components.TvPageError(error, onRetry = retry); return@Column }
        Row(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.width(CategoryStart + CategoryWidth).fillMaxHeight(), contentPadding = PaddingValues(start = CategoryStart, bottom = 24.dp)) {
                items(cats, key = { it.key }) { c ->
                    TvListRow(
                        label = c.label, icon = c.icon, selected = c.key == selected, height = if (c.icon != null) 56.dp else 48.dp, startPadding = if (c.icon != null) 22.dp else 22.dp,
                        onClick = { selected = c.key }, onFocused = { selected = c.key },
                        modifier = Modifier.focusKey(memory, "cat/${c.key}").focusProperties { right = gridTarget() },
                    )
                }
            }
            PosterGrid(shown.second, memory, key = "browse", onOpenSeries = onOpenSeries, onOpenMovie = onOpenMovie, state = gridState, lastCard = lastCard,
                // Left from the grid's first column: the selected category (the two lists do
                // not find each other on their own on this TV; focus was simply dropped).
                leftTarget = { memory.requester("cat/$selected") })
        }
    }
}

/**
 * A text field over the grid: with nothing typed the whole library, the newest first; with
 * words what the server finds for them, best first (other names, people, episodes, a word
 * spelled wrong: LibrarySearch), and until it answers the titles that have the words.
 */
@Composable
fun TvSearch(onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, onOpenEpisode: ((Item) -> Unit)? = null) {
    val (all, error, retry) = rememberLibrary()
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val scope = rememberCoroutineScope()
    val memory = rememberFocusMemory()
    var query by rememberSaveable { mutableStateOf("") }
    val search = viewModel(key = "library-search") { LibrarySearch { words -> if (app.server.online.value) app.api.search(words) else null } }
    val answer by search.answer.collectAsStateWithLifecycle()
    val q = query.trim()
    LaunchedEffect(q) { search.look(q) }
    // An episode watched from here has its bar moved; a server that is back has more to say than the titles here.
    tv.roxy.tv.ui.phone.OnUserDataChanged { search.again() }
    tv.roxy.tv.ui.components.OnServerBack { search.again() }
    val gridState = rememberLazyGridState()
    val lastCard = remember { arrayOfNulls<String>(1) }
    val focusedCard = remember { arrayOfNulls<String>(1) }
    // Down from the field: the card last focused when it is on screen, else the first card
    // showing. A fixed "first result" was a dead end once the grid had scrolled. (The lines
    // over the cards are not cards: nothing can stand on them.)
    fun gridTarget(): String? {
        val onScreen = gridState.layoutInfo.visibleItemsInfo.filter { it.contentType != NO_CARD }.map { "search/${it.key}" }
        return lastCard[0]?.takeIf { it in onScreen } ?: onScreen.firstOrNull()
    }
    // Back from the rail: the card last focused when it is on screen, else the field. (Not
    // "whatever had focus": closing the rail drops focus on the field first, so that would
    // always be the field.)
    RegisterPageEntry {
        val k = lastCard[0]?.takeIf { it == gridTarget() }
        if (k != null) runCatching { memory.requester(k).requestFocus() }.getOrDefault(false) else memory.restore("search/field")
    }
    val newest = remember(all) { all?.sortedByDescending { it.dateCreated.orEmpty() } }
    val next = remember(q, newest, answer) { searched(q, newest, answer) ?: Searched(newest) }
    // Drawn one step behind: an answer that comes while the remote is on a card already, and
    // has that card no more, hands the focus to the field first. A focused card that simply
    // went left the focus nowhere.
    var shown by remember { mutableStateOf(next) }
    LaunchedEffect(next) {
        val on = focusedCard[0]
        if (on != null && next.titles.orEmpty().none { "search/${it.id}" == on } && next.episodes.none { "search/${it.id}" == on }) runCatching { memory.requester("search/field").requestFocus() }
        shown = next
    }
    // Another answer is read from its top (the grid would follow the card it had first to wherever that now stands).
    val shows = q + "\n" + answer?.words.orEmpty()
    var showed by rememberSaveable { mutableStateOf(shows) }
    LaunchedEffect(shows) { if (shows != showed) { showed = shows; if (focusedCard[0] == null) gridState.scrollToItem(0) } }
    Column(modifier = Modifier.fillMaxSize().padding(start = TvDims.RailWidth)) {
        Spacer(Modifier.height(40.dp))
        TvTextField(query, { query = it }, placeholder = "Titles, people, episodes, genres", imeAction = ImeAction.Search, modifier = Modifier.padding(start = 15.dp, end = 85.dp).width(520.dp).focusKey(memory, "search/field").focusProperties { gridTarget()?.let { down = memory.requester(it) } })
        Spacer(Modifier.height(24.dp))
        when {
            shown.isEmpty && all == null && error != null -> tv.roxy.tv.ui.components.TvPageError(error, onRetry = { retry(); search.again() })
            shown.isEmpty && q.isNotEmpty() && shown.titles != null -> PageMessage(if (shown.over) "Nothing in your library for \u201c$q\u201d. Discover looks beyond it." else "Searching\u2026")
            // Six posters across at full card size: the Browse grid's five narrow posters sit beside
            // its category list; here the cells were wider than the posters and the focus frame
            // stood out past them.
            else -> PosterGrid(
                shown.titles.orEmpty(), memory, key = "search", onOpenSeries = onOpenSeries, onOpenMovie = onOpenMovie, startPadding = 15.dp - TvDims.FocusBorder,
                state = gridState, lastCard = lastCard, columns = SearchColumns, cardWidth = TvDims.PosterCardWidth, captionHeight = TvDims.PosterCaption,
                upTarget = { memory.requester("search/field") }, focusedCard = focusedCard,
                note = { whyLine(shown.why[it.id]) }, readAs = shown.corrected, episodes = shown.episodes,
                onOpenEpisode = { e -> if (onOpenEpisode != null) onOpenEpisode(e) else scope.launch { playItem(context, e).onFailure { timber.log.Timber.w(it, "play failed") } } },
            )
        }
    }
}

/** What a line of the search's grid that is no card is called, for the remote's Down to pass over. */
private const val NO_CARD = "no-card"

/** The episodes a search finds stand two posters wide. */
private const val EPISODE_SPAN = 2

/** Five posters across; the grid remembers which card had focus. */
@Composable
private fun PosterGrid(
    items: List<Item>, memory: FocusMemory, key: String, onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit,
    startPadding: androidx.compose.ui.unit.Dp = 20.dp,
    state: LazyGridState = rememberLazyGridState(), lastCard: Array<String?>? = null,
    leftTarget: (() -> androidx.compose.ui.focus.FocusRequester)? = null,
    columns: Int = BrowseColumns, cardWidth: androidx.compose.ui.unit.Dp = TvDims.BrowseCardWidth, captionHeight: androidx.compose.ui.unit.Dp = TvDims.BrowseCaption,
    upTarget: (() -> androidx.compose.ui.focus.FocusRequester)? = null,
    onCardFocused: () -> Unit = {},
    /** The search's: the card the remote is on now, a line under a title, how the words were read, and the episodes under the titles. */
    focusedCard: Array<String?>? = null, note: (Item) -> String? = { null }, readAs: String = "",
    episodes: List<Item> = emptyList(), onOpenEpisode: (Item) -> Unit = {},
) {
    val app = RoxyApp.get(LocalContext.current)
    // Hold OK on a poster: its menu (TvTitleMenu).
    var titleMenuFor by remember { mutableStateOf<Item?>(null) }
    titleMenuFor?.let { t -> TvTitleMenu(t, onDismiss = { titleMenuFor = null }, onOpen = { if (t.isMovie) onOpenMovie(t) else onOpenSeries(t) }) }
    val keys = rememberGridKeys(state)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        contentPadding = PaddingValues(start = startPadding, end = 40.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxSize().then(keys.grid),
    ) {
        if (readAs.isNotEmpty()) item(key = "read-as", span = { GridItemSpan(maxLineSpan) }, contentType = NO_CARD) {
            tv.roxy.tv.ui.components.ReadAs(readAs, soft = TvSubtle, strong = RoxyColors.onBackground, modifier = Modifier.padding(start = TvDims.FocusBorder, bottom = 8.dp), fontSize = 16.sp)
        }
        fun Modifier.asCard(k: String) = then(if (lastCard != null) Modifier.onFocusChanged {
            if (it.isFocused) { lastCard[0] = k; focusedCard?.set(0, k); onCardFocused() } else if (focusedCard?.get(0) == k) focusedCard[0] = null
        } else Modifier)
        itemsIndexed(items, key = { _, it -> it.id }) { i, item ->
            PosterCard(
                item, app.api, width = cardWidth, captionHeight = captionHeight, note = note(item),
                onClick = { if (item.isMovie) onOpenMovie(item) else onOpenSeries(item) },
                onLongClick = { titleMenuFor = item },
                modifier = Modifier.focusKey(memory, "$key/${item.id}").then(keys.cell(item.id)).then(if (i == 0) Modifier.focusRequester(memory.requester("$key/first")) else Modifier)
                    .asCard("$key/${item.id}")
                    .then(if (leftTarget != null && i % columns == 0) Modifier.focusProperties { left = leftTarget() } else Modifier)
                    .then(if (upTarget != null && i < columns) Modifier.focusProperties { up = upTarget() } else Modifier),
            )
        }
        if (episodes.isNotEmpty()) {
            item(key = "episodes", span = { GridItemSpan(maxLineSpan) }, contentType = NO_CARD) {
                Text("Episodes", color = RoxyColors.onBackground, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = TvDims.FocusBorder, top = if (items.isEmpty()) 0.dp else 16.dp, bottom = 8.dp))
            }
            itemsIndexed(episodes, key = { _, it -> it.id }, span = { _, _ -> GridItemSpan(EPISODE_SPAN) }) { i, item ->
                ThumbCard(
                    item, app.api, width = cardWidth * EPISODE_SPAN, captionHeight = TvDims.GridCaption, titleLines = 1,
                    secondLine = listOf(item.episodeCode, item.title).filter { it.isNotEmpty() }.joinToString("  "),
                    onClick = { onOpenEpisode(item) },
                    modifier = Modifier.focusKey(memory, "$key/${item.id}").then(keys.cell(item.id)).asCard("$key/${item.id}")
                        .then(if (upTarget != null && items.isEmpty() && i < columns / EPISODE_SPAN) Modifier.focusProperties { up = upTarget() } else Modifier),
                )
            }
        }
    }
}
