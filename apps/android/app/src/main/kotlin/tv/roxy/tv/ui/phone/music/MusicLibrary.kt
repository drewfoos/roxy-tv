package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.ui.readsAlbum
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.Across
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.TabHeader

/**
 * What a list is sorted by and which way it runs. [dir] null is the sort's own way (names
 * from A, the newest and the most played first: [ownWay]); "asc" or "desc" says it.
 */
data class Order(val sort: String, val dir: String? = null) {
    /** The list runs downwards: Z first, the oldest, the least played. */
    val down: Boolean get() = (dir ?: ownWay(sort)) == "desc"

    /** The same sort the other way round. Back at its own way, the way is left unsaid again. */
    fun turned(): Order = copy(dir = (if (down) "asc" else "desc").takeIf { it != ownWay(sort) })
}

/** Each sort's own way, as the server has it (docs/api/music.md, "Which way round"). */
fun ownWay(sort: String): String = if (sort in DOWN_FIRST) "desc" else "asc"

private val DOWN_FIRST = setOf("added", "plays", "recent", "favorited", "year", "tracks", "albums")

/** A way to sort a list: the server's name for it and what the app calls it. */
class SortChoice(val id: String, val label: String)

val SONG_SORTS = listOf(SortChoice("title", "Title"), SortChoice("artist", "Artist"), SortChoice("album", "Album"), SortChoice("added", "Date added"), SortChoice("plays", "Plays"), SortChoice("year", "Year"), SortChoice("duration", "Length"))
val ALBUM_SORTS = listOf(SortChoice("artist", "Artist"), SortChoice("title", "Title"), SortChoice("added", "Date added"), SortChoice("year", "Year"), SortChoice("plays", "Plays"), SortChoice("recent", "Last played"))
val ARTIST_SORTS = listOf(SortChoice("name", "Name"), SortChoice("plays", "Plays"), SortChoice("recent", "Last played"), SortChoice("tracks", "Songs"))

/** A list of the library as a page holds it: its rows once read, or why it could not be. [onPhone]: they are what is kept on the phone, the server away. */
data class Listing<T>(val rows: List<T>? = null, val failed: String? = null, val refreshing: Boolean = false, val onPhone: Boolean = false)

/**
 * Reads one list of the library, and again when its order changes or the library has. A
 * list already read stays on the page while it is read again; in another order it is
 * another list, and the placeholders show until that one is in (the old rows under the
 * new order's name would be a lie). A read that is overtaken by another is given up.
 *
 * With the server away ([away]) the list is what is kept on the phone ([kept]), in the
 * order asked for, and not the rows the server gave before (offline audit 2026-12-20, OM-2:
 * a row that cannot play offers nothing on a plane). It is read from the server again when
 * the server is back (the page's OnServerBack).
 */
class ListReader<T>(
    private val scope: CoroutineScope, first: Order, private val what: String,
    private val away: () -> Boolean = { false }, private val kept: ((Order) -> List<T>)? = null,
    /** The list in its first order as it was read last while the app runs (null: it was not, or the library moved since), and what keeps it (MusicLastRead). */
    private val last: () -> List<T>? = { null }, private val keep: (List<T>) -> Unit = {},
    private val read: suspend (Order) -> List<T>,
) {
    private val opensIn = first
    private val _order = MutableStateFlow(first)
    val order: StateFlow<Order> = _order
    private val _list = MutableStateFlow(Listing<T>())
    val list: StateFlow<Listing<T>> = _list
    private var job: Job? = null
    private var readIn: Order? = null
    private var fresh = false

    /** The library moved: what was read is shown until the list is next asked for, and is then read again. */
    fun stale() { fresh = false }

    /** Shows the list in [order]. [again]: read it though it is there (a pull down, shown by its circle when [pulled]). */
    fun show(order: Order = _order.value, again: Boolean = false, pulled: Boolean = false) {
        // Away: what is on the phone, at once (the server is not waited for), whatever was read from it before. (A list
        // read while the server was there, and shown again away by a change of the page's chips, kept the server's rows.)
        if (kept != null && away()) {
            _order.value = order
            job?.cancel()
            return showKept(order)
        }
        if (!again && order == opensIn && _list.value.let { it.rows == null || order != readIn }) last()?.let { rows ->
            _order.value = order
            job?.cancel()
            readIn = order
            fresh = true
            _list.value = Listing(rows = rows)
            return
        }
        val have = _list.value.rows != null && order == readIn
        if (!again && have && fresh) return
        if (!again && order == _order.value && job?.isActive == true) return
        _order.value = order
        job?.cancel()
        val had = _list.value.rows.takeIf { have && !_list.value.onPhone }
        _list.value = Listing(rows = had, refreshing = pulled && had != null)
        job = scope.launch {
            try {
                val rows = read(order)
                readIn = order
                fresh = true
                if (order == opensIn) keep(rows)
                _list.value = Listing(rows = rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "music library: %s", what)
                // The server went away under the read: what is on the phone, not the rows it gave before.
                if (kept != null && away()) return@launch showKept(order)
                _list.value = if (had != null) Listing(rows = had) else Listing(failed = tv.roxy.tv.data.friendlyError(e, what))
            }
        }
    }

    private fun showKept(order: Order) {
        val rows = kept?.invoke(order) ?: return
        readIn = null
        fresh = false
        _list.value = Listing(rows = rows, onPhone = true)
    }
}

/** The Library's lists, each with the order it opens in. */
enum class LibrarySection(val label: String, internal val opensIn: String) { Songs("Songs", "title"), Albums("Albums", "artist"), Artists("Artists", "name"), Genres("Genres", "songs") }

/**
 * The library's four lists and which of them the page is on. Kept while the page is
 * (through a visit to an album and back), so a list is read once and comes back where it
 * was; [lookAgain] asks the server whether the library has moved since.
 */
class MusicLibraryViewModel(
    private val music: MusicApi,
    /** Whether the server is away just now, and what is kept on the phone then: the lists are made of that (OM-2). */
    private val away: () -> Boolean = { false }, private val kept: (() -> tv.roxy.tv.music.KeptLibrary)? = null,
    /** What was read of the lists before this page was opened. */
    private val last: () -> MusicLastRead = MusicLastRead().let { { it } },
) : ViewModel() {
    val songs = reader(LibrarySection.Songs, "the songs", kept?.let { k -> { o -> k().songs(o.sort, o.dir) } }) { readSongs(it, music) }
    val albums = reader(LibrarySection.Albums, "the albums", kept?.let { k -> { o -> k().albums(o.sort, o.dir) } }) { readAlbums(it, music) }
    val artists = reader(LibrarySection.Artists, "the artists", kept?.let { k -> { o -> k().artists(o.sort, o.dir) } }) { readArtists(it, music) }

    /** The genres with the most songs first: the list has no orders to choose from. */
    val genres = reader(LibrarySection.Genres, "the genres", kept?.let { k -> { _ -> k().genres } }) { readGenres(music) }

    private fun <T> reader(of: LibrarySection, what: String, kept: ((Order) -> List<T>)?, read: suspend (Order) -> List<T>) =
        ListReader(viewModelScope, Order(of.opensIn), what, away, kept, last = { last().list(of) }, keep = { last().keep(of, it) }, read = read)

    var section by mutableStateOf(LibrarySection.Songs)

    private fun reader(of: LibrarySection): ListReader<*> = when (of) {
        LibrarySection.Songs -> songs
        LibrarySection.Albums -> albums
        LibrarySection.Artists -> artists
        LibrarySection.Genres -> genres
    }

    /** The list of the section the page is on, read unless it is there. */
    fun show(again: Boolean = false, pulled: Boolean = false) = reader(section).show(again = again, pulled = pulled)

    private var seen: Pair<Long?, Long?>? = last().counters

    /**
     * Has the library moved? The server's two counters say (docs/api/music.md, "Keeping what
     * was read"): its rows or their order, and what this profile noted (a listen moves a
     * list sorted by plays). When either has, every list is read again when it is next shown.
     */
    fun lookAgain() {
        viewModelScope.launch {
            val now = runCatching { music.version() }.getOrNull()?.let { it.shape to it.marks } ?: return@launch
            if (seen != null && seen != now) LibrarySection.entries.forEach { reader(it).stale() }
            seen = now
            last().moved(now)
            show()
        }
    }
}

/**
 * The music side's Library: every song, album, artist and genre the server has, one list
 * at a time (the chips at the top say which), each in an order of the listener's choosing.
 */
@Composable
fun MusicLibraryPage(bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {}, onOpenGenre: (MusicGenre) -> Unit = {}) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: MusicLibraryViewModel = viewModel { MusicLibraryViewModel(app.api.music, away = { !app.server.online.value }, kept = { keptLibraryNow(app) }, last = { lastRead(app) }) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.lookAgain() }
    OnServerBack { vm.show(again = true) }
    // The server gone away (or what is kept changed while it is): the lists are what is on the phone.
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    LaunchedEffect(away, if (away) kept else null) { if (away) vm.show(again = true) }
    // Asked for one of its lists from elsewhere (an arrow on Home's "Top artists"): it turns to it, once.
    val asks = LocalLibraryAsk.current
    LaunchedEffect(asks?.value) { asks?.value?.let { vm.section = it; asks.value = null } }
    LaunchedEffect(vm.section) { vm.show() }

    LibraryFrame(vm.section, onSection = { vm.section = it }) {
        when (vm.section) {
            LibrarySection.Songs -> SongsList(vm.songs, bottomInset)
            LibrarySection.Albums -> AlbumsGrid(vm.albums, bottomInset, onOpenAlbum)
            LibrarySection.Artists -> ArtistsGrid(vm.artists, bottomInset, onOpenArtist)
            LibrarySection.Genres -> GenresList(vm.genres, bottomInset, onOpenGenre)
        }
    }
}

/** Which of the Library's lists was asked for from another page; the Library takes it and empties it. Null where nothing asks (a drawing, a test). */
val LocalLibraryAsk = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.MutableState<LibrarySection?>?> { null }

/** The page around a list: its name, and the chips that say which list it is on. */
@Composable
private fun LibraryFrame(section: LibrarySection, onSection: (LibrarySection) -> Unit, list: @Composable () -> Unit) {
    MusicPage {
        Column(modifier = Modifier.fillMaxSize()) {
            // Which list the page is on is chosen in the bar at the top, where a name would stand: the bottom bar says
            // "Library" already, and the reference's lists begin right under its top bar.
            MusicTopBar("Library") {
                Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 2.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    LibrarySection.entries.forEach { s -> MusicChip(s.label, selected = s == section, modifier = Modifier.testTag("library-" + s.name)) { onSection(s) } }
                }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
            list()
        }
    }
}

/** The Library on [section] with lists that are already there: for a drawing or a test (the page above reads them). */
@Composable
internal fun MusicLibraryBody(section: LibrarySection, songs: List<MusicTrack>, albums: List<MusicAlbum>, artists: List<MusicArtist>, genres: List<MusicGenre>, /** The lists are what is kept on the phone, the server away. */ onPhone: Boolean = false) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun <T> ready(rows: List<T>, order: Order) = ListReader(scope, order, "a list", away = { onPhone }, kept = { rows }) { rows }.also { it.show() }
    val s = androidx.compose.runtime.remember(songs) { ready(songs, Order("title")) }
    val al = androidx.compose.runtime.remember(albums) { ready(albums, Order("artist")) }
    val ar = androidx.compose.runtime.remember(artists) { ready(artists, Order("name")) }
    val g = androidx.compose.runtime.remember(genres) { ready(genres, Order("songs")) }
    LibraryFrame(section, onSection = {}) {
        when (section) {
            LibrarySection.Songs -> SongsList(s, 0.dp)
            LibrarySection.Albums -> AlbumsGrid(al, 0.dp) {}
            LibrarySection.Artists -> ArtistsGrid(ar, 0.dp) {}
            LibrarySection.Genres -> GenresList(g, 0.dp) {}
        }
    }
}

/**
 * A list's frame: the order's controls with how many rows there are, then the rows, or
 * what stands for them while they are read, when they could not be, and when there are none.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ListFrame(
    reader: ListReader<T>, sorts: List<SortChoice>, one: String, emptyTitle: String, emptyBody: String,
    skeleton: @Composable () -> Unit,
    /** A list of songs can be played as it stands and shuffled, from the bar over it. */
    play: ((List<T>) -> Unit)? = null, shuffle: ((List<T>) -> Unit)? = null,
    rows: @Composable (List<T>) -> Unit,
) {
    val order by reader.order.collectAsStateWithLifecycle()
    val list by reader.list.collectAsStateWithLifecycle()
    val shown = list.rows
    // Nothing to sort or play where the page only says that something is in the way.
    val blank = if (shown == null) list.failed != null || rememberMusicAway() else list.onPhone && shown.isEmpty()
    if (!blank && (sorts.isNotEmpty() || shown != null)) OrderRow(
        sorts, order, count = shown?.let { plural(it.size, one) },
        onPlay = if (play != null && !shown.isNullOrEmpty()) ({ play(shown) }) else null, onShuffle = if (shuffle != null && !shown.isNullOrEmpty()) ({ shuffle(shown) }) else null,
        onSort = { reader.show(Order(it)) }, onTurn = { reader.show(order.turned()) },
    )
    when {
        shown == null && blank -> MusicLoadError(list.failed ?: "", onRetry = { reader.show(again = true) })
        shown == null -> skeleton()
        // Nothing of this kind on the phone, the server away: the music's own page for that.
        blank -> MusicAwayPage(onRetry = { reader.show(again = true) })
        else -> Column(modifier = Modifier.fillMaxSize()) {
            if (list.onPhone) AwayNote(Modifier.padding(bottom = 8.dp))
            PullToRefreshBox(isRefreshing = list.refreshing, onRefresh = { reader.show(again = true, pulled = true) }, modifier = Modifier.fillMaxSize()) {
                if (shown.isEmpty()) MusicEmpty(emptyTitle, emptyBody) else rows(shown)
            }
        }
    }
}

@Composable
private fun SongsList(reader: ListReader<MusicTrack>, bottomInset: Dp) {
    val hands = LocalPlayer.current
    ListFrame(
        reader, SONG_SORTS, "song", "No songs yet", "Songs show up here once the server has some in its music folder.", skeleton = { CardListSkeleton() },
        play = { hands.play(it, 0, null) }, shuffle = { hands.shuffle(it, null) },
    ) { songs ->
        // The whole library in the order shown is the queue a press starts; it is not one thing that plays.
        val marked = rememberMarked(songs, null)
        val state = androidx.compose.foundation.lazy.rememberLazyListState()
        CoversAhead(songs, songs.size, reach = SONGS_ON_SCREEN, shows = { state.onScreen }) { i -> songCovers(songs, i) }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("library-songs"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            itemsIndexed(songs, key = { _, t -> t.id }, contentType = { _, _ -> "song" }) { i, _ ->
                SongRow(songs, i, marked, null, modifier = Modifier.songRow())
            }
        }
    }
}

/** An album's tile in the Library on a screen [width] wide, two across on a phone; an artist's, three across. */
internal fun albumTileWidth(width: Dp): Dp = tileWidth(width, albumsAcross(width))
internal fun artistTileWidth(width: Dp): Dp = tileWidth(width, artistsAcross(width))
private fun albumsAcross(width: Dp): Int = Across.columns(2, width.value.toInt())
private fun artistsAcross(width: Dp): Int = Across.columns(3, width.value.toInt())
private fun tileWidth(width: Dp, across: Int): Dp = (width - PhonePad * 2 - 14.dp * (across - 1)) / across

@Composable
private fun AlbumsGrid(reader: ListReader<MusicAlbum>, bottomInset: Dp, onOpen: (MusicAlbum) -> Unit) {
    val screen = LocalConfiguration.current.screenWidthDp.dp
    val width = albumTileWidth(screen)
    ListFrame(reader, ALBUM_SORTS, "album", "No albums yet", "An album is listed once the server has more than one of its songs. Single songs are under Songs.", skeleton = { GridSkeleton(albumsAcross(screen), width) }) { albums ->
        val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        CoversAhead(albums, albums.size, reach = ALBUMS_ON_SCREEN, shows = { state.onScreen }) { i -> listOfNotNull(albums.getOrNull(i)?.art?.let { CoverAsk(it, width) }) }
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed(albumsAcross(screen)), modifier = Modifier.fillMaxSize().testTag("library-albums"),
            contentPadding = PaddingValues(start = PhonePad, end = PhonePad, bottom = bottomInset + 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(albums, key = { it.id }, contentType = { "album" }) { a ->
                SquareTile(a.title, listOfNotNull(a.artist.takeIf { it.isNotEmpty() }, a.year?.toString()).joinToString("  ·  "), width, modifier = Modifier.readsAlbum(a.id), onClick = { onOpen(a) }) { Cover(a.art, a.title, it) }
            }
        }
    }
}

@Composable
private fun ArtistsGrid(reader: ListReader<MusicArtist>, bottomInset: Dp, onOpen: (MusicArtist) -> Unit) {
    val screen = LocalConfiguration.current.screenWidthDp.dp
    val width = artistTileWidth(screen)
    ListFrame(reader, ARTIST_SORTS, "artist", "No artists yet", "Artists show up here with their songs.", skeleton = { GridSkeleton(artistsAcross(screen), width, round = true) }) { artists ->
        val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        CoversAhead(artists, artists.size, reach = ARTISTS_ON_SCREEN, shows = { state.onScreen }) { i -> listOfNotNull(artists.getOrNull(i)?.art?.let { CoverAsk(it, width - ROUND_RING) }) }
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed(artistsAcross(screen)), modifier = Modifier.fillMaxSize().testTag("library-artists"),
            contentPadding = PaddingValues(start = PhonePad, end = PhonePad, bottom = bottomInset + 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(artists, key = { it.id }, contentType = { "artist" }) { a ->
                SquareTile(a.name, plural(a.trackCount, "song"), width, round = true, onClick = { onOpen(a) }) { Cover(a.art, a.name, it, shape = CircleShape) }
            }
        }
    }
}

@Composable
private fun GenresList(reader: ListReader<MusicGenre>, bottomInset: Dp, onOpen: (MusicGenre) -> Unit) {
    ListFrame(reader, emptyList(), "genre", "No genres yet", "Genres come from the songs' own tags. None of the songs here names one.", skeleton = { CardListSkeleton() }) { genres ->
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("library-genres"), contentPadding = PaddingValues(start = PhonePad, end = PhonePad, bottom = bottomInset + 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(genres, key = { it.name }, contentType = { "genre" }) { g -> GenreCard(g, onClick = { onOpen(g) }) }
        }
    }
}

@Composable
private fun GenreCard(g: MusicGenre, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = Modifier.fillMaxWidth().tile(onClick).cardShape(look).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(g.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(plural(g.trackCount, "song") + (if (g.albumCount > 0) "  ·  " + plural(g.albumCount, "album") else ""), fontSize = 12.sp, color = look.soft, modifier = Modifier.padding(start = 12.dp))
    }
}

/** A list of cards before it is read. */
@Composable
private fun CardListSkeleton() {
    Column(modifier = Modifier.fillMaxSize().testTag("library-loading"), verticalArrangement = Arrangement.spacedBy(SongRowGap)) {
        repeat(9) { Bone(Modifier.fillMaxWidth().height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
    }
}

/** A grid of covers before it is read. */
@Composable
private fun GridSkeleton(columns: Int, width: Dp, round: Boolean = false) {
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = PhonePad).testTag("library-loading"), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        repeat(4) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(columns) {
                    Column(horizontalAlignment = if (round) androidx.compose.ui.Alignment.CenterHorizontally else androidx.compose.ui.Alignment.Start) {
                        Bone(Modifier.size(width), shape = if (round) CircleShape else MusicShape.cover)
                        Bone(Modifier.padding(top = 10.dp).width(width * 0.7f).height(13.dp), shape = RoundedCornerShape(4.dp))
                        Bone(Modifier.padding(top = 6.dp).width(width * 0.45f).height(11.dp), shape = RoundedCornerShape(4.dp))
                    }
                }
            }
        }
    }
}
