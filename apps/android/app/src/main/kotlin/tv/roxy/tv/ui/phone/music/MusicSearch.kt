package tv.roxy.tv.ui.phone.music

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tv.roxy.tv.music.PlayedFrom
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.DiscoverFound
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.RecentSearch
import tv.roxy.tv.music.RecentItem
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.NorthWest
import androidx.compose.material.icons.outlined.History
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.TabHeader

/** What the search page shows under its field. */
sealed interface Found {
    /** Nothing asked for yet. */
    data object Nothing : Found
    data object Searching : Found
    data class Failed(val message: String) : Found
    /** [onPhone]: found among what is kept on the phone, the server away. */
    data class Results(val words: String, val found: MusicSearch, val onPhone: Boolean = false) : Found
}

/**
 * What the music source finds for the words that the library does not have ("Not in your
 * library", under the library's own results). A side load: a source that fails or cannot
 * search shows nothing here, and the library's own results stand.
 */
sealed interface Beyond {
    /** Not asked: the server has no music source, or there are no words to ask about. */
    data object Nothing : Beyond

    /** The words stand, and the source is being asked about them (or is about to be). */
    data class Asking(val words: String) : Beyond
    data class Results(val words: String, val found: DiscoverFound) : Beyond
}

/**
 * Searches the library as the words are typed. The server is asked once the typing has
 * rested for [restMs], not at every letter; an answer to words that have changed
 * meanwhile is not shown; words taken away again empty the page at once.
 *
 * On a server with a music source ([beyond]) that source is asked too, for what the
 * library lacks: once the words have stood for [beyondRestMs], not at every letter (a
 * search at the source is slow by nature, and goes out of the house).
 */
class MusicSearchViewModel(
    private val music: MusicApi, private val restMs: Long = 250,
    private val beyond: (suspend (words: String) -> DiscoverFound)? = null, private val beyondRestMs: Long = tv.roxy.tv.music.BEYOND_WAIT_MS,
    /**
     * Whether the server is away just now, and what is kept on the phone then: the words are
     * looked for there (offline audit 2026-12-20, OM-2: the search was the shows' offline page).
     */
    private val away: () -> Boolean = { false }, private val kept: (() -> tv.roxy.tv.music.KeptLibrary)? = null,
) : ViewModel() {
    private val _words = MutableStateFlow("")
    val words: StateFlow<String> = _words
    private val _found = MutableStateFlow<Found>(Found.Nothing)
    val found: StateFlow<Found> = _found
    private val _more = MutableStateFlow<Beyond>(Beyond.Nothing)

    /** What the source finds beyond the library, for the words there are. */
    val more: StateFlow<Beyond> = _more
    private var job: Job? = null
    private var moreJob: Job? = null

    fun type(text: String) {
        if (text == _words.value) return
        _words.value = text
        search(rest = true)
    }

    /** Asks again for the words there are (the keyboard's search key, a retry): at once. */
    fun again() = search(rest = false)

    /** Asks the source about the words there are, once they have stood ([rest]) or at once. Words too few to be any are not asked about. */
    private fun searchBeyond(asked: String, rest: Boolean) {
        val ask = beyond ?: return
        moreJob?.cancel()
        // (Away, the source is not there either.)
        if (asked.length < tv.roxy.tv.music.BEYOND_LEAST || (kept != null && away())) {
            _more.value = Beyond.Nothing
            return
        }
        // What was found for these very words stays while they are asked about again.
        if ((_more.value as? Beyond.Results)?.words != asked) _more.value = Beyond.Asking(asked)
        moreJob = viewModelScope.launch {
            if (rest) delay(beyondRestMs)
            _more.value = try {
                Beyond.Results(asked, ask(asked))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("music search: the source was not asked (%s)", e.message)
                Beyond.Results(asked, DiscoverFound())
            }
        }
    }

    private fun search(rest: Boolean) {
        job?.cancel()
        val asked = _words.value.trim()
        searchBeyond(asked, rest)
        if (asked.isEmpty()) {
            _found.value = Found.Nothing
            return
        }
        // Away: what is on the phone, at once, letter by letter (it asks nobody).
        val onPhone = kept?.takeIf { away() }
        if (onPhone != null) {
            _found.value = Found.Results(asked, onPhone().search(asked), onPhone = true)
            return
        }
        // The results of other words do not stand under these.
        if ((_found.value as? Found.Results)?.words != asked) _found.value = Found.Searching
        job = viewModelScope.launch {
            try {
                if (rest) delay(restMs)
                _found.value = Found.Results(asked, music.search(asked))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "music search")
                // The server went away under the search: what is on the phone.
                val here = kept?.takeIf { away() }
                _found.value = if (here != null) Found.Results(asked, here().search(asked), onPhone = true) else Found.Failed(tv.roxy.tv.data.friendlyError(e, "the search"))
            }
        }
    }
}

/** The music side's Search: a field, and under it a few artists, albums and songs for the words in it; with no words, what was searched last (RecentSearch). */
@Composable
fun MusicSearchPage(bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    // On a server with a music source, that is asked too for what the library lacks (one page model for each: with and without).
    val discover = LocalDiscover.current
    val vm: MusicSearchViewModel = viewModel(key = if (discover != null) "music-search-beyond" else "music-search") {
        MusicSearchViewModel(app.api.music, beyond = if (discover != null) ({ w -> app.api.music.discoverSearch(w) }) else null, away = { !app.server.online.value }, kept = { keptLibraryNow(app) })
    }
    // The server gone away, or back: the words stand, and are looked for again where the music now is.
    val away = rememberMusicAway()
    var wasAway by rememberSaveable { mutableStateOf(away) }
    LaunchedEffect(away) { if (away != wasAway) { wasAway = away; if (vm.words.value.isNotBlank()) vm.again() } }
    val words by vm.words.collectAsStateWithLifecycle()
    val found by vm.found.collectAsStateWithLifecycle()
    val more by vm.more.collectAsStateWithLifecycle()
    // What was found beyond the library goes by the one store of gets (read once for it), and by what was hidden here.
    val gets = discover?.store?.gets?.now?.collectAsStateWithLifecycle()?.value ?: tv.roxy.tv.music.Gets.Now()
    val gone = discover?.store?.hidden?.version?.collectAsStateWithLifecycle()?.value ?: 0
    LaunchedEffect(more is Beyond.Results) { if (more is Beyond.Results) discover?.store?.gets?.want() }
    val beyond = remember(more, gone) { (more as? Beyond.Results)?.let { r -> discover?.let { d -> r.copy(found = r.found.copy(songs = d.store.hidden.shown(r.found.songs), albums = d.store.hidden.shown(r.found.albums), artists = d.store.hidden.shown(r.found.artists))) } } ?: more }
    val profile = app.prefs.session.collectAsStateWithLifecycle().value.profileId
    val scope = rememberCoroutineScope()
    val hands = LocalPlayer.current
    val toast = LocalToast.current
    val menus = LocalMenus.current
    var recent by remember(profile) { mutableStateOf(RecentSearch()) }
    LaunchedEffect(profile) { recent = withContext(Dispatchers.IO) { app.recentSearches.read(profile) } }
    fun keep(next: RecentSearch) {
        if (next == recent) return
        recent = next
        scope.launch(Dispatchers.IO) { app.recentSearches.write(profile, next) }
    }
    // A search counts once it was meant: its words, and what was opened from what it found.
    fun meant(item: RecentItem? = null) {
        var next = recent.searched(vm.words.value)
        if (item != null) next = next.opened(item)
        keep(next)
    }
    MusicSearchBody(
        words, found, bottomInset, onType = vm::type,
        onAgain = { meant(); vm.again() },
        onOpenAlbum = { a -> meant(RecentItem("album", a.id, a.title, a.artist, a.art)); onOpenAlbum(a) },
        onOpenArtist = { a -> meant(RecentItem("artist", a.id, a.name, "", a.art)); onOpenArtist(a) },
        onPlayed = { t -> meant(RecentItem("track", t.id, t.title, t.artist, t.art)) },
        recent = recent,
        onSearchWords = { w -> vm.type(w); keep(recent.searched(w)); vm.again() },
        onOpenRecent = { item ->
            keep(recent.opened(item))
            when (item.kind) {
                "album" -> onOpenAlbum(MusicAlbum(id = item.id, title = item.title, artist = item.subtitle, art = item.art))
                "artist" -> onOpenArtist(MusicArtist(id = item.id, name = item.title, art = item.art))
                else -> scope.launch {
                    // The song alone, as it is now (its file may have changed since); the server away, its copy on the phone.
                    val songs = runCatching { app.api.music.tracksByIds(listOf(item.id)) }.getOrElse { if (it is CancellationException) throw it else null }
                        ?: keptLibraryNow(app).tracks.filter { it.id == item.id }.takeIf { it.isNotEmpty() }
                    when {
                        songs == null -> toast.show("That song is not on this phone")
                        songs.isEmpty() -> toast.show("That song is not in the library any more")
                        else -> hands.press(songs, 0, -1, null)
                    }
                }
            }
        },
        onHoldRecent = { item ->
            // Held: its menu, as a tile held anywhere else on the side gives, and "Remove from recent searches" at its
            // foot (Drew 2026-12-17: a hold that took it away at once was not wanted; a song held is for Play next).
            menus?.let { m ->
                val remove = listOf(SheetEntry("Remove from recent searches") { keep(recent.withoutItem(item)); toast.show("Removed from recent searches") })
                when (item.kind) {
                    "album" -> m.sheet.show(m.songsOf(item.title, item.subtitle.ifEmpty { null }, PlayedFrom.album(item.id), play = true, extra = remove) { app.api.music.album(item.id).tracks })
                    "artist" -> m.sheet.show(m.songsOf(item.title, null, PlayedFrom.artist(item.id), play = true, extra = remove) { app.api.music.artist(item.id).tracks })
                    // The song as it is now (its menu goes by its album and artist), or, gone from the library, only the way off the list.
                    else -> scope.launch {
                        val song = runCatching { app.api.music.tracksByIds(listOf(item.id)) }.getOrDefault(emptyList()).firstOrNull()
                        m.sheet.show(if (song != null) m.song(song, extra = remove) else SheetAsk(item.title, item.subtitle.ifEmpty { null }, remove, art = item.art))
                    }
                }
            }
        },
        onHoldWords = { w ->
            menus?.sheet?.show(recentWordsMenu(
                w,
                onSearch = { vm.type(w); keep(recent.searched(w)); vm.again() },
                onFill = { vm.type(w) },
                onForget = { keep(recent.withoutWords(w)); toast.show("Removed from recent searches") },
            ))
        },
        onClearRecent = { keep(RecentSearch()) },
        beyond = beyond, gets = gets,
        // The server away and no song on the phone: there is nothing to search.
        nothingHere = away && rememberKeptLibrary().tracks.isEmpty(),
    )
}

/** The menu of words searched before: search them again, put them in the field to be changed, or take them off the list. */
internal fun recentWordsMenu(words: String, onSearch: () -> Unit, onFill: () -> Unit, onForget: () -> Unit) = SheetAsk(
    words, "Searched before",
    listOf(SheetEntry("Search") { onSearch() }, SheetEntry("Put in the search box") { onFill() }, SheetEntry("Remove from recent searches") { onForget() }),
)

@Composable
internal fun MusicSearchBody(
    words: String, found: Found, bottomInset: Dp, onType: (String) -> Unit = {}, onAgain: () -> Unit = {},
    onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {},
    onPlayed: (MusicTrack) -> Unit = {},
    recent: RecentSearch = RecentSearch(),
    onSearchWords: (String) -> Unit = {},
    onHoldWords: (String) -> Unit = {},
    onOpenRecent: (RecentItem) -> Unit = {},
    onHoldRecent: (RecentItem) -> Unit = {},
    onClearRecent: () -> Unit = {},
    /** What the music source finds beyond the library, on a server that has one, and how the profile's gets stand. */
    beyond: Beyond = Beyond.Nothing, gets: tv.roxy.tv.music.Gets.Now = tv.roxy.tv.music.Gets.Now(),
    /** The server is away and nothing is kept on the phone: the page says that, not "Search your music". */
    nothingHere: Boolean = false,
) {
    val look = LocalMusicLook.current
    val focus = LocalFocusManager.current
    MusicPage {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            // The field stands in the bar itself, a pill lighter than the bar, as the reference's search box does (its bar
            // has no name beside it: the box is the head). On the page, under the bar, its fill was the page's own
            // near-black while nothing played, and it read as no box at all.
            MusicTopBar("Search", search = false) {
            Row(
                modifier = Modifier.weight(1f).padding(start = 2.dp).height(42.dp).clip(CircleShape).background(look.field).padding(start = 14.dp, end = 4.dp).testTag("music-search-box"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = look.soft, modifier = Modifier.size(22.dp))
                Box(modifier = Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (words.isEmpty()) Text("Songs, artists, albums", fontSize = 16.sp, color = look.soft, maxLines = 1)
                    BasicTextField(
                        value = words, onValueChange = onType, singleLine = true,
                        textStyle = TextStyle(color = look.text, fontSize = 16.sp), cursorBrush = SolidColor(look.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onAgain(); focus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("music-search-field"),
                    )
                }
                if (words.isNotEmpty()) Icon(
                    Icons.Filled.Close, contentDescription = null, tint = look.soft,
                    modifier = Modifier.size(36.dp).clip(CircleShape).clickable { onType("") }.semantics { contentDescription = "Clear the search" }.padding(8.dp).testTag("music-search-clear"),
                )
            }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            if (nothingHere) MusicAwayPage(onRetry = onAgain)
            else when (found) {
                Found.Nothing -> if (recent.isEmpty) Hint("Search your music", "A name half typed or spelled wrong is found too.")
                else RecentPanel(recent, bottomInset, onType, onSearchWords, onHoldWords, onOpenRecent, onHoldRecent, onClearRecent)
                Found.Searching -> Column(modifier = Modifier.fillMaxSize().testTag("music-search-loading"), verticalArrangement = Arrangement.spacedBy(SongRowGap)) {
                    repeat(6) { Bone(Modifier.fillMaxWidth().height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
                }
                is Found.Failed -> MusicLoadError(found.message, onRetry = onAgain)
                is Found.Results -> {
                    val r = found.found
                    // What the source found for these very words, and whether it is still being asked about them.
                    val more = (beyond as? Beyond.Results)?.takeIf { it.words == found.words }?.found?.takeIf { !it.isEmpty }
                    val asking = beyond is Beyond.Asking && beyond.words == found.words
                    // The library's own songs that the source found for these words ("the opening of ...") are the library's:
                    // under its songs, after the ones it found by their names.
                    val here = (beyond as? Beyond.Results)?.takeIf { it.words == found.words }?.found?.here
                    val tracks = remember(r.tracks, here) { r.tracks + here.orEmpty().filter { t -> r.tracks.none { it.id == t.id } } }
                    val none = r.artists.isEmpty() && r.albums.isEmpty() && tracks.isEmpty()
                    if (found.onPhone) AwayNote(Modifier.padding(bottom = 8.dp))
                    if (none && more == null) {
                        // While the source is still asked, the page does not say "nothing found" and then find something after all.
                        if (asking) Hint("Nothing in your library", "Looking beyond it for “${found.words}”…", waiting = true)
                        else if (found.onPhone) Hint("Nothing on this phone", "No song, artist or album kept on this phone has all of “${found.words}” in its name.")
                        else Hint("Nothing found", "No song, artist or album fits “${found.words}”. Try fewer words, or another spelling.")
                    } else {
                        // A found song plays the found songs from there.
                        val marked = rememberMarked(tracks, null)
                        // The reference's search: chips that say how many of each kind were found, and a press on one shows that kind alone.
                        var only by rememberSaveable(found.words) { mutableStateOf<String?>(null) }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp).testTag("found-kinds"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((kind, name, n) in listOf(Triple("songs", "Songs", tracks.size), Triple("albums", "Albums", r.albums.size), Triple("artists", "Artists", r.artists.size), Triple(BEYOND_KIND, "Not in your library", more?.size ?: 0))) {
                                if (n > 0) MusicChip("$name  $n", selected = only == kind, modifier = Modifier.testTag("found-$kind")) { only = if (only == kind) null else kind }
                            }
                        }
                        tv.roxy.tv.ui.components.ReadAs(r.corrected, soft = look.soft, strong = look.text, modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 8.dp), fontSize = MusicType.medium)
                        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-search-results"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
                            if (r.albums.isNotEmpty() && showsKind(only, "albums")) item(key = "albums") {
                                RowHead("Albums", Icons.Outlined.Album, count = r.albums.size)
                                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                                    items(r.albums, key = { it.id }) { a -> SquareTile(a.title, a.artist, 106.dp, onClick = { onOpenAlbum(a) }) { Cover(a.art, a.title, it) } }
                                }
                            }
                            if (r.artists.isNotEmpty() && showsKind(only, "artists")) item(key = "artists") {
                                RowHead("Artists", Icons.Outlined.Person, count = r.artists.size)
                                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                                    items(r.artists, key = { it.id }) { a -> SquareTile(a.name, plural(a.trackCount, "song"), 90.dp, round = true, onClick = { onOpenArtist(a) }) { Cover(a.art, a.name, it, shape = CircleShape) } }
                                }
                            }
                            if (tracks.isNotEmpty() && showsKind(only, "songs")) {
                                item(key = "songs-head") { RowHead("Songs", Icons.Outlined.MusicNote, count = tracks.size) }
                                songs(tracks, null, marked, pressed = onPlayed)
                            }
                            // Under the library's own: what the music source has for the words that the library lacks. Songs
                            // each with their own Get; albums and artists lead to their pages at the source.
                            if (more != null && showsKind(only, BEYOND_KIND)) {
                                item(key = "beyond-head") { RowHead("Not in your library", Icons.Outlined.Explore, modifier = Modifier.padding(top = if (none) 0.dp else 14.dp).testTag("found-beyond-head"), count = more.size) }
                                // (Whether the source fetches comes with what it found: a source that only suggests shows no Get.)
                                discoverSongs(more.songs, gets, more.canGet, key = "beyond")
                                if (more.albums.isNotEmpty()) item(key = "beyond-albums") { DiscoverCards(more.albums, gets, more.canGet, modifier = Modifier.padding(top = 12.dp), tag = "found-beyond-albums") }
                                if (more.artists.isNotEmpty()) item(key = "beyond-artists") { DiscoverCards(more.artists, gets, more.canGet, modifier = Modifier.padding(top = 12.dp), tag = "found-beyond-artists") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * What was searched last, as YouTube Music shows it with nothing typed: what was opened from
 * a search as a row of tiles, then the words searched, each with an arrow that puts it in
 * the field to be changed. A press on words searches them again; one held, words or a tile,
 * opens its menu (the page's: a song's has Play next, and every one ends with "Remove from
 * recent searches").
 */
@Composable
private fun RecentPanel(
    recent: RecentSearch, bottomInset: Dp, onFill: (String) -> Unit, onSearch: (String) -> Unit, onHoldWords: (String) -> Unit,
    onOpen: (RecentItem) -> Unit, onHoldItem: (RecentItem) -> Unit, onClear: () -> Unit,
) {
    val look = LocalMusicLook.current
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-search-recent"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
        item(key = "head") {
            Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent searches", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.weight(1f))
                Text(
                    "Clear", fontSize = MusicType.small, color = look.soft,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onClear).padding(horizontal = 12.dp, vertical = 10.dp).testTag("recent-clear"),
                )
            }
        }
        if (recent.opened.isNotEmpty()) item(key = "opened") {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)) {
                items(recent.opened, key = { it.kind + ":" + it.id }) { item ->
                    val round = item.kind == "artist"
                    SquareTile(
                        item.title, item.subtitle, if (round) 90.dp else 106.dp, round = round,
                        modifier = Modifier.testTag("recent-item"), onClick = { onOpen(item) }, onHold = { onHoldItem(item) },
                    ) { Cover(item.art, item.title, it, shape = if (round) CircleShape else MusicShape.cover) }
                }
            }
        }
        items(recent.words, key = { "w:$it" }) { w ->
            Row(
                modifier = Modifier.fillMaxWidth().tile(onClick = { onSearch(w) }, onHold = { onHoldWords(w) }).padding(start = PhonePad, end = 4.dp).height(52.dp).testTag("recent-words"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.History, contentDescription = null, tint = look.soft, modifier = Modifier.size(24.dp))
                Text(w, fontSize = MusicType.medium, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 18.dp))
                Icon(
                    Icons.Outlined.NorthWest, contentDescription = "Put “$w” in the search", tint = look.soft,
                    modifier = Modifier.size(44.dp).clip(CircleShape).clickable { onFill(w) }.padding(10.dp).testTag("recent-fill"),
                )
            }
        }
    }
}

/** Words in the middle of the page where there is nothing to list. [waiting]: something is still being asked, and a circle turns under them. */
@Composable
private fun Hint(title: String, body: String, waiting: Boolean = false) {
    val look = LocalMusicLook.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = look.text, textAlign = TextAlign.Center)
        Text(body, fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        if (waiting) tv.roxy.tv.ui.components.LoadingCircle(size = 26.dp, modifier = Modifier.padding(top = 18.dp), color = look.accent, tag = "found-beyond-asking")
    }
}

/** Whether a kind of thing found is shown: all of them while no chip is chosen, else the chosen one alone. */
fun showsKind(only: String?, kind: String): Boolean = only == null || only == kind

/** The kind, among a search's chips, of what the music source found that the library lacks. */
const val BEYOND_KIND = "beyond"
