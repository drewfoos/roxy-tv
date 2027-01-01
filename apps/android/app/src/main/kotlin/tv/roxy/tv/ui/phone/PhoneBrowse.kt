package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.showsItScrolls
import androidx.compose.material.icons.outlined.Movie
import tv.roxy.tv.ui.phone.music.tile
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.LibrarySearch
import tv.roxy.tv.ui.Searched
import tv.roxy.tv.ui.searched
import tv.roxy.tv.ui.whyLine
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.readsAhead
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

data class LibraryUiState(val items: List<Item>? = null, val error: String? = null, val refreshing: Boolean = false)

/** Browse's kinds, as chips: everything, the series, the movies. */
val BROWSE_KINDS = listOf("all" to "All", "series" to "Series", "movies" to "Movies")

/**
 * The chip for what is on the phone, after the kinds while anything is (offline audit
 * OV-10: before leaving, the shows on the phone could be seen only on the Downloads page).
 */
const val BROWSE_DOWNLOADED = "downloaded"

/** What Browse can be sorted by, each its natural way round: the newest, A first, the newest year, the highest rated. */
val BROWSE_SORTS = listOf("added" to "Newest", "title" to "A–Z", "year" to "Year", "rating" to "Rating")

/**
 * Browse as it stands: the kind chosen, the genres filtered by ([chosen]: a title has
 * every one), the sort, the library's genres (the most common first) and the grid's titles
 * (null until the library arrives).
 */
data class BrowseUiState(
    val kind: String = "all",
    val chosen: Set<String> = emptySet(),
    val sort: String = "added",
    val genres: List<String> = emptyList(),
    val items: List<Item>? = null,
)

/** The library's genres, the most common first. */
fun browseGenres(all: List<Item>): List<String> = all.flatMap { it.genres }.groupingBy { it }.eachCount().entries
    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }

/**
 * Browse's grid: the titles of the [kind] that have every genre [chosen] (a filter narrows:
 * Comedy and Romance are the titles that are both), by [sort]: the newest come first, A
 * first (as sorted: "The" set aside), the newest year, the highest rated; a tie kept by
 * title; titles with nothing to sort by go last.
 */
fun browsePick(all: List<Item>, kind: String, chosen: Set<String>, sort: String, /** The titles with something on the phone (the Downloaded chip). */ downloaded: Set<String> = emptySet()): List<Item> {
    val byTitle = compareBy<Item> { it.sortTitle ?: it.title.lowercase() }
    val kept = all.filter { x ->
        (kind == "all" || (kind == "series" && x.isSeries) || (kind == "movies" && x.isMovie) || (kind == BROWSE_DOWNLOADED && x.id in downloaded)) && x.genres.containsAll(chosen)
    }
    fun <T : Comparable<T>> highestFirst(key: (Item) -> T?): List<Item> {
        val (has, none) = kept.partition { key(it) != null }
        return has.sortedWith(compareByDescending<Item> { key(it)!! }.thenComparator { a, b -> byTitle.compare(a, b) }) + none.sortedWith(byTitle)
    }
    return when (sort) {
        "title" -> kept.sortedWith(byTitle)
        "year" -> highestFirst { it.year }
        "rating" -> highestFirst { it.communityRating }
        else -> highestFirst { it.dateCreated?.takeIf { d -> d.isNotEmpty() } }
    }
}

/**
 * The whole library's series and movies in one list (sorted by title), shared by Browse
 * and Search so they cost one request between them. Activity-scoped, so it outlives a trip
 * to a title page: reloaded on resume only when it is more than [FRESH_MS] old or the
 * library version changed, not on every return.
 */
class LibraryViewModel(private val api: RoxyApi, private val favoritesOnly: Boolean = false) : ViewModel() {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state
    private var loadedAt = 0L
    private var seenVersion = -1L

    private val choice = MutableStateFlow(BrowseUiState())

    /** The titles with something on the phone, for the Downloaded chip (set by the page from the downloads' index). */
    private val onPhone = MutableStateFlow<Set<String>>(emptySet())
    fun downloadedAre(ids: Set<String>) { onPhone.value = ids }

    /**
     * Browse's chips, order and grid, sorted and filtered off the main thread. Kept in the
     * view model so coming back from a title page shows the same choice and list at once.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val browse: StateFlow<BrowseUiState> = combine(_state.map { it.items }.distinctUntilChanged(), choice, onPhone) { items, c, here -> Triple(items, c, here) }
        .mapLatest { (items, c, here) ->
            if (items == null) c.copy(items = null)
            else withContext(Dispatchers.Default) {
                val genres = browseGenres(items)
                val chosen = c.chosen.filter { it in genres }.toSet()
                c.copy(genres = genres, chosen = chosen, items = browsePick(items, c.kind, chosen, c.sort, here))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BrowseUiState())

    fun selectKind(kind: String) { choice.value = choice.value.copy(kind = kind) }
    fun filterGenres(chosen: Set<String>) { choice.value = choice.value.copy(chosen = chosen) }

    /** How many titles a filter of [chosen] genres would show (the sheet's button says it before it is pressed). */
    fun countWith(chosen: Set<String>): Int = _state.value.items?.let { browsePick(it, choice.value.kind, chosen, choice.value.sort, onPhone.value).size } ?: 0
    fun sortBy(sort: String) { choice.value = choice.value.copy(sort = sort) }

    /** [version] is the library version the caller sees (ItemCache.version); a change forces a refetch. */
    fun load(force: Boolean = false, version: Long = seenVersion) {
        val now = System.currentTimeMillis()
        val stale = version != seenVersion
        if (!force && !stale && _state.value.items != null && now - loadedAt < FRESH_MS) return
        seenVersion = version
        if (force && _state.value.items != null) _state.value = _state.value.copy(refreshing = true)
        viewModelScope.launch {
            runCatching {
                if (favoritesOnly) api.favorites().items
                else api.allItems(type = "series,movie", recursive = true, sort = "title").items
            }
                .onSuccess { loadedAt = System.currentTimeMillis(); _state.value = LibraryUiState(items = it) }
                .onFailure { t -> Timber.e(t, "library load failed"); _state.value = _state.value.copy(error = tv.roxy.tv.data.friendlyError(t, "the library"), refreshing = false) }
        }
    }

    private companion object { const val FRESH_MS = 5 * 60_000L }
}

/**
 * Browse tab: under the page's head, the kinds as chips (All, Series, Movies) and the
 * genres in one chip that opens their list, then the music Library's bar (how many, and
 * the sorts as words to press: newest, A–Z, year, rating), over a three-column poster grid
 * with each title and "year · Series/Movie" under its poster. Pull down to refresh.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneBrowse(onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, onSearch: () -> Unit, bottomInset: Dp) {
    val vm = libraryViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val browse by vm.browse.collectAsStateWithLifecycle()
    val items = RoxyApp.get(LocalContext.current).items
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load(version = items.version) }
    OnUserDataChanged { vm.load(version = items.version) }
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    // The titles with an episode or the film on the phone: the Downloaded chip shows while there are any.
    val downloads = RoxyApp.get(LocalContext.current).downloads
    val settled by downloads.settled.collectAsStateWithLifecycle()
    val onPhone = remember(settled) { settled.entries.values.filter { it.isDone }.map { it.titleId }.toSet() }
    LaunchedEffect(onPhone) { vm.downloadedAre(onPhone) }

    Column(modifier = Modifier.fillMaxSize()) {
        // A bar of its own across the top, in the bottom bar's grey, with the page's name and search: the categories are not in it
        // (Drew 2026-12-16: "I don't think the categories should be in the header"); they are a row of their own under it, over the grid.
        Box(modifier = Modifier.fillMaxWidth().background(NavBarGrey).statusBarsPadding().testTag("browse-top")) {
            TabHeader("Browse", onSearch = onSearch)
        }
        // Nothing read and the server away, or the read failed: that alone, in the middle, without chips and sorts of nothing over it.
        if (state.items == null && (state.error != null || rememberAway())) {
            tv.roxy.tv.ui.components.LoadError(state.error ?: "", onRetry = { vm.load(force = true) })
            return@Column
        }
        val toTop = { scope.launch { gridState.scrollToItem(0) } }
        // The kinds as chips, and at the row's end a Filter that opens the genres, all of them at once as chips in a sheet
        // (Drew 2026-12-16: "drop down should probably be a filter instead there's a lot of genres too long"); it says how many are on.
        var filtering by remember { mutableStateOf(false) }
        Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 10.dp).testTag("browse-chips"), verticalAlignment = Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (browse.items == null) listOf(44.dp, 62.dp, 66.dp).forEach { Bone(Modifier.width(it).height(30.dp), shape = RoundedCornerShape(8.dp)) }
                else (BROWSE_KINDS + listOfNotNull((BROWSE_DOWNLOADED to "Downloaded").takeIf { onPhone.isNotEmpty() || browse.kind == BROWSE_DOWNLOADED })).forEach { (k, label) ->
                    tv.roxy.tv.ui.phone.music.MusicChip(label, selected = k == browse.kind, modifier = Modifier.testTag("browse-$k")) {
                        if (k != browse.kind) { vm.selectKind(k); toTop() }
                    }
                }
            }
            if (browse.genres.isNotEmpty()) {
                val on = browse.chosen.size
                tv.roxy.tv.ui.phone.music.MusicChip(if (on == 0) "Filter" else "Filter · $on", selected = on > 0, modifier = Modifier.padding(start = 6.dp).testTag("browse-filter"), trailing = Icons.Filled.FilterList) { filtering = true }
            }
        }
        if (filtering) GenreFilterSheet(browse.genres, browse.chosen, countWith = vm::countWith, onDismiss = { filtering = false }) {
            filtering = false
            if (it != browse.chosen) { vm.filterGenres(it); toTop() }
        }
        // The music Library's bar over its list: how many there are (its count chip) and, at its end, the sorts as words
        // to press, the one in use lit (not a second dropdown beside the genres': Drew 2026-12-16, "two drop downs looks bad").
        val tight = tight()
        Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(start = PhonePad, end = PhonePad - 6.dp).testTag("browse-order"), verticalAlignment = Alignment.CenterVertically) {
            browse.items?.let { titles ->
                Row(
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(ShowsColors.accent.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 7.dp).testTag("list-count"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Movie, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(16.dp))
                    Text(if (tight) "%,d".format(titles.size) else tv.roxy.tv.ui.phone.music.plural(titles.size, "title"), fontSize = tv.roxy.tv.ui.phone.music.MusicType.medium, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground.copy(alpha = 0.78f), maxLines = 1, modifier = Modifier.padding(start = 5.dp))
                }
            }
            // (Scrolls where the four do not fit: with large text on a small screen "Rating" was out of reach.)
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End) {
                BROWSE_SORTS.forEach { (k, label) ->
                    val on = k == browse.sort
                    Text(
                        label, fontSize = tv.roxy.tv.ui.phone.music.MusicType.medium, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = if (on) ShowsColors.accent else RoxyColors.muted, maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = androidx.compose.ui.semantics.Role.Tab) { if (!on) { vm.sortBy(k); toTop() } }
                            .semantics { selected = on }.padding(horizontal = if (tight) 5.dp else 7.dp, vertical = 8.dp).testTag("browse-sort-$k"),
                    )
                }
            }
        }
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { vm.load(force = true, version = items.version) },
            modifier = Modifier.fillMaxSize(),
        ) {
            PosterGrid(
                items = browse.items, error = null, emptyText = "Nothing here yet.", bottomInset = bottomInset, state = gridState,
                onOpen = { if (it.isMovie) onOpenMovie(it) else onOpenSeries(it) },
            )
        }
    }
}

/**
 * My Lists tab (Crunchyroll's): Watchlist (the profile's saved titles), History (what it
 * played, newest first, as a two-column grid of episodes that play on tap) and Downloads.
 */
@Composable
fun PhoneWatchlist(
    onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, bottomInset: Dp, onSearch: (() -> Unit)? = null,
    onOpenDownloadedTitle: (String) -> Unit = {}, onBrowse: () -> Unit = {},
) {
    // Opened with the server away, it starts on the one list that works: Downloads.
    val server = RoxyApp.get(LocalContext.current).server
    var tab by rememberSaveable { mutableStateOf(if (server.online.value) 0 else 2) }
    // History is read behind the tab first shown, so the first move to it is at once too.
    val app = RoxyApp.get(LocalContext.current)
    LaunchedEffect(Unit) { tv.roxy.tv.ui.MyLists.readAhead(tv.roxy.tv.ui.MyLists.key(app, "history:200")) { app.api.history(200).items } }
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        TabHeader("My Lists", onSearch = onSearch)
        SectionTabs(listOf("Watchlist", "History", "Downloads"), tab) { tab = it }
        when (tab) {
            0 -> WatchlistGrid(onOpenSeries, onOpenMovie, bottomInset)
            1 -> HistoryGrid(bottomInset)
            else -> PhoneDownloads(onBack = null, onOpenTitle = onOpenDownloadedTitle, onBrowse = onBrowse, bottomInset = bottomInset)
        }
    }
}

@Composable
private fun WatchlistGrid(onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, bottomInset: Dp) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: LibraryViewModel = viewModel(key = "watchlist") { LibraryViewModel(app.api, favoritesOnly = true) }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load(force = true) } // a + on a title page changes it
    OnUserDataChanged { vm.load(force = true) }
    Spacer(Modifier.height(6.dp))
    PosterGrid(
        items = state.items, error = state.error,
        emptyText = "Titles you add with \"My List\" on their page show up here.",
        bottomInset = bottomInset, onOpen = { if (it.isMovie) onOpenMovie(it) else onOpenSeries(it) },
        onRetry = { vm.load(force = true) },
    )
}

/** Everything this profile played, newest first, two episodes across; a tap plays (or resumes) it. */
@Composable
private fun HistoryGrid(bottomInset: Dp) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val scope = rememberCoroutineScope()
    // The list as last read, at once (tv.roxy.tv.ui.MyLists), and read again behind it.
    val kept = remember { tv.roxy.tv.ui.MyLists.key(app, "history:200") }
    var items by remember { mutableStateOf(tv.roxy.tv.ui.MyLists.get(kept)) }
    var error by remember { mutableStateOf<String?>(null) }
    fun reload() = scope.launch {
        runCatching { app.api.history(200).items }
            .onSuccess { items = it; error = null; tv.roxy.tv.ui.MyLists.put(kept, it) }
            .onFailure { Timber.w(it, "history"); error = tv.roxy.tv.data.friendlyError(it, "your history") }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload() }
    OnUserDataChanged { reload() }
    val list = items
    val columns = columnsFor(2)
    val tileWidth = (LocalConfiguration.current.screenWidthDp.dp - PhonePad * 2 - 10.dp * (columns - 1)) / columns
    when {
        list == null && (error != null || rememberAway()) -> tv.roxy.tv.ui.components.LoadError(error ?: "", onRetry = { reload() })
        list == null -> Column(modifier = Modifier.padding(start = PhonePad, end = PhonePad, top = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { repeat(columns) { Bone(Modifier.weight(1f).aspectRatio(16f / 9f)) } } }
        }
        list.isEmpty() -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Episodes and movies you watch show up here, newest first.", color = RoxyColors.muted, textAlign = TextAlign.Center, lineHeight = 20.sp)
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PhonePad, end = PhonePad, top = 14.dp, bottom = bottomInset + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(list, key = { it.id }) { item ->
                ThumbTile(item, app.api, width = tileWidth, onClick = { scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } } })
            }
        }
    }
}

/**
 * Search: what the library has for the words as they are typed. The server looks (a title's
 * other names, who is in it, its episodes, a word spelled wrong: LibrarySearch); until it
 * answers, and with the server away, the titles the app has read are looked through.
 * [onDiscover]: nothing of it is in the library, and the words are looked for on Discover.
 */
@Composable
fun PhoneSearch(onBack: () -> Unit, onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, onOpenEpisode: (Item) -> Unit = {}, onDiscover: ((String) -> Unit)? = null) {
    val vm = libraryViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val app = RoxyApp.get(LocalContext.current)
    val items = app.items
    LaunchedEffect(Unit) { vm.load(version = items.version) }
    val search = viewModel(key = "library-search") { LibrarySearch { words -> if (app.server.online.value) app.api.search(words) else null } }
    val answer by search.answer.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    LaunchedEffect(q) { search.look(q) }
    // An episode watched from here has its bar moved; a server that is back has more to say than the titles here.
    OnUserDataChanged { search.again() }
    tv.roxy.tv.ui.components.OnServerBack { vm.load(version = items.version); search.again() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    val found = remember(q, state.items, answer) { searched(q, state.items, answer) }
    val away = rememberAway()
    // The keyboard comes with the page, but not over one that says there is nothing to search just now.
    val nothing = state.items == null && away
    LaunchedEffect(nothing) { if (!nothing) focus.requestFocus() }
    // Another answer is read from its top (the grid would follow the poster it had first to wherever that now stands); the
    // same one, come back to from a title's page, is where it was left.
    val grid = rememberLazyGridState()
    val shows = q + "\n" + answer?.words.orEmpty()
    var showed by rememberSaveable { mutableStateOf(shows) }
    LaunchedEffect(shows) { if (shows != showed) { showed = shows; grid.scrollToItem(0) } }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BackCircle(onBack)
            Box(
                modifier = Modifier.weight(1f).padding(start = 12.dp).clip(RoundedCornerShape(8.dp)).background(ChipGrey).padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) Text("Titles, people, episodes, genres", color = RoxyColors.muted, fontSize = 15.sp, maxLines = 1)
                BasicTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // The search key puts the keyboard away: what was found is under it.
                    keyboardActions = KeyboardActions(onSearch = { keyboard.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("library-search-field"),
                )
            }
        }
        when {
            found?.titles != null && !found.isEmpty -> FoundGrid(
                found, app.api, grid, onOpen = { if (it.isMovie) onOpenMovie(it) else onOpenSeries(it) },
                onOpenEpisode = onOpenEpisode,
            )
            found?.titles != null && !found.over -> CaptionedGridSkeleton(modifier = Modifier.padding(top = 8.dp), rows = 2)
            found?.titles != null -> Column(modifier = Modifier.fillMaxWidth().padding(32.dp).testTag("library-search-none"), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nothing in your library for \u201c$q\u201d.", color = RoxyColors.muted, fontSize = 15.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
                // (Discover asks TMDB through the server.)
                if (onDiscover != null && !away) Text(
                    "Look for it on Discover", color = ShowsColors.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).clickable { onDiscover(q) }.padding(horizontal = 14.dp, vertical = 12.dp).testTag("library-search-discover"),
                )
            }
            // Nothing read and the server away, or the read failed: what went wrong and a Retry (the offline page while it is away).
            state.items == null && (state.error != null || away) -> tv.roxy.tv.ui.components.LoadError(state.error ?: "", onRetry = { vm.load(force = true, version = items.version); search.again() })
            state.items == null -> CaptionedGridSkeleton(modifier = Modifier.padding(top = 8.dp), rows = 2)
            else -> Text("Start typing to search your library.", color = RoxyColors.muted, modifier = Modifier.padding(PhonePad))
        }
    }
}

/** What a search found: how its words were read when that is not as typed, the titles three across as Browse has them, best first, then the episodes two across. */
@Composable
private fun FoundGrid(found: Searched, api: RoxyApi, grid: LazyGridState, onOpen: (Item) -> Unit, onOpenEpisode: (Item) -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val gap = 10.dp
        val across = maxWidth - PhonePad * 2
        val posters = columnsFor(3)
        val episodes = columnsFor(2)
        val cellPx = with(androidx.compose.ui.platform.LocalDensity.current) { ((across - gap * (posters - 1)) / posters).roundToPx() }
        val stillWidth = (across - gap * (episodes - 1)) / episodes
        LazyVerticalGrid(
            columns = GridCells.Fixed(posters * episodes), state = grid, modifier = Modifier.fillMaxSize().testTag("library-search-results"),
            contentPadding = PaddingValues(start = PhonePad, end = PhonePad, top = 8.dp, bottom = LocalBarsInset.current + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (found.corrected.isNotEmpty()) item(key = "read-as", span = { GridItemSpan(maxLineSpan) }) {
                tv.roxy.tv.ui.components.ReadAs(found.corrected, soft = RoxyColors.muted, strong = RoxyColors.onBackground)
            }
            items(found.titles.orEmpty(), key = { it.id }, span = { GridItemSpan(episodes) }) {
                CaptionedPoster(it, api, posterPx = cellPx, note = whyLine(found.why[it.id]), onClick = { onOpen(it) })
            }
            if (found.episodes.isNotEmpty()) {
                item(key = "episodes", span = { GridItemSpan(maxLineSpan) }) {
                    Text("Episodes", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground)
                }
                items(found.episodes, key = { it.id }, span = { GridItemSpan(posters) }) { ThumbTile(it, api, width = stillWidth, onClick = { onOpenEpisode(it) }) }
            }
        }
    }
}

/** A grid of posters, three across on a phone (title and "year · Series/Movie" under each) with skeleton, error and empty states. */
@Composable
private fun PosterGrid(
    items: List<Item>?, error: String?, emptyText: String, bottomInset: Dp,
    state: LazyGridState = rememberLazyGridState(), onRetry: (() -> Unit)? = null, onOpen: (Item) -> Unit,
) {
    val app = RoxyApp.get(LocalContext.current)
    when {
        // What went wrong and a Retry (the offline page while the server is away), not a dead-end line.
        items == null && onRetry != null && (error != null || rememberAway()) -> tv.roxy.tv.ui.components.LoadError(error ?: "", onRetry = onRetry)
        items == null && error != null -> Text(error, color = RoxyColors.error, modifier = Modifier.padding(PhonePad))
        items == null -> CaptionedGridSkeleton(modifier = Modifier.padding(top = 8.dp))
        // Scrollable even when empty, so pull-to-refresh still works on an empty category.
        items.isEmpty() -> Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), contentAlignment = Alignment.TopCenter) {
            Text(emptyText, color = RoxyColors.muted, textAlign = TextAlign.Center, lineHeight = 20.sp)
        }
        else -> androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Each poster is asked for at the width of its cell (the server keeps a copy that
            // size): asked for at twice a fixed 108 dp, the phone was sent the whole original
            // for most of them, 178 KB a poster on average, where a 46 KB copy fills the cell.
            val gap = 10.dp
            val columns = columnsFor(3)
            val cellPx = with(androidx.compose.ui.platform.LocalDensity.current) { ((maxWidth - PhonePad * 2 - gap * (columns - 1)) / columns).roundToPx() }
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = state,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PhonePad, end = PhonePad, top = 8.dp, bottom = bottomInset + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(items, key = { it.id }) { CaptionedPoster(it, app.api, posterPx = cellPx, onClick = { onOpen(it) }) }
            }
        }
    }
}

/**
 * Browse's filter (Discover's sheet's look): every genre of the library as a chip, the most
 * common first, any number on (a title must have all of them); Clear; and a button that
 * says how many titles it will show, pinned under them.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun GenreFilterSheet(genres: List<String>, chosen: Set<String>, countWith: (Set<String>) -> Int, onDismiss: () -> Unit, onApply: (Set<String>) -> Unit) {
    var picked by remember(chosen) { mutableStateOf(chosen) }
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = RoxyColors.surface, dragHandle = { androidx.compose.material3.BottomSheetDefaults.DragHandle(color = RoxyColors.muted) },
    ) {
        TellsWhenUnfocused()
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.8f).testTag("browse-filter-sheet")) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = PhonePad)) {
                Text("Filter", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.weight(1f))
                if (picked.isNotEmpty()) Text("Clear", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, modifier = Modifier.clickable { picked = emptySet() }.padding(8.dp).testTag("browse-filter-clear"))
            }
            val scroll = rememberScrollState()
            Column(modifier = Modifier.weight(1f).showsItScrolls(scroll, RoxyColors.surface).verticalScroll(scroll).padding(horizontal = PhonePad).padding(top = 12.dp, bottom = 16.dp)) {
                Text("Genres", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(bottom = 8.dp))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    genres.forEach { g ->
                        val on = g in picked
                        Box(modifier = Modifier.testTag("browse-genre:$g")) { Chip(g, selected = on, onClick = { picked = if (on) picked - g else picked + g }) }
                    }
                }
            }
            val shows = countWith(picked)
            Box(modifier = Modifier.fillMaxWidth().background(RoxyColors.surface).navigationBarsPadding().padding(horizontal = PhonePad, vertical = 12.dp)) {
                PlayButton(
                    if (shows == 1) "Show 1 title" else "Show $shows titles", pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent,
                    modifier = Modifier.fillMaxWidth().testTag("browse-filter-show"), icon = Icons.Filled.Check, onClick = { onApply(picked) },
                )
            }
        }
    }
}

/**
 * A grid poster as the music's cards are: the poster (rounder corners, the download's mark
 * in its corner), the title on one line and "2019 · Series" softer under it; the whole tile
 * is pressed with the music's flat light.
 */
@Composable
private fun CaptionedPoster(item: Item, api: RoxyApi, posterPx: Int, /** Said in the place of the year: why a search found it ("Also called ..."). */ note: String? = null, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().readsAhead(item).tile(onClick).testTag("browse-tile")) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(RoxyColors.surfaceHigh)) {
            RoxyImage(api.imageUrl(item, "poster", posterPx), item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 12)
            DownloadCorner(item, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        Text(
            item.title, fontSize = tv.roxy.tv.ui.phone.music.MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp),
        )
        Text(
            note ?: listOfNotNull(item.year?.toString(), if (item.isMovie) "Movie" else "Series").joinToString(" · "),
            fontSize = tv.roxy.tv.ui.phone.music.MusicType.small, lineHeight = 15.sp, color = RoxyColors.muted, maxLines = if (note != null) 2 else 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 1.dp),
        )
    }
}

/** Skeleton for [PosterGrid]: as many posters across, each with a title line and a shorter detail line. */
@Composable
private fun CaptionedGridSkeleton(modifier: Modifier = Modifier, rows: Int = 3) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = PhonePad), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(columnsFor(3)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Bone(Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                        Spacer(Modifier.height(8.dp))
                        Bone(Modifier.fillMaxWidth(0.85f).height(12.dp), shape = RoundedCornerShape(4.dp))
                        Spacer(Modifier.height(6.dp))
                        Bone(Modifier.fillMaxWidth(0.5f).height(10.dp), shape = RoundedCornerShape(4.dp))
                    }
                }
            }
        }
    }
}

/** The library list is one per app (activity-scoped), so Browse and Search share a single request. */
@Composable
private fun libraryViewModel(): LibraryViewModel {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val owner = context as ViewModelStoreOwner
    val profile = app.prefs.session.value.profileId ?: "-"
    return viewModel(viewModelStoreOwner = owner, key = "library:$profile") { LibraryViewModel(app.api) }
}
