package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.Discover
import tv.roxy.tv.music.DiscoverRows
import tv.roxy.tv.music.Gets
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.ALBUM_SORTS
import tv.roxy.tv.ui.phone.music.ARTIST_SORTS
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.CoversAhead
import tv.roxy.tv.ui.phone.music.DiscoverActs
import tv.roxy.tv.ui.phone.music.LaunchedWhileStarted
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicHomeData
import tv.roxy.tv.ui.phone.music.MusicIcons
import tv.roxy.tv.ui.phone.music.MusicMenus
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.Order
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SONG_SORTS
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SortChoice
import tv.roxy.tv.ui.phone.music.coversReady
import tv.roxy.tv.ui.phone.music.discoverSongMenu
import tv.roxy.tv.ui.phone.music.getShort
import tv.roxy.tv.ui.phone.music.markedRow
import tv.roxy.tv.ui.phone.music.onScreen
import tv.roxy.tv.ui.phone.music.played
import tv.roxy.tv.ui.phone.music.plural
import tv.roxy.tv.ui.phone.music.press
import tv.roxy.tv.ui.phone.music.readMusicHome
import tv.roxy.tv.ui.phone.music.songOf

/*
 * Music on the TV: the music's entry on the rail. The player, the queue, the listens, the
 * hearts and the menus' entries are the phone's own (music/, ui/phone/music/Menus.kt), and
 * so is the look (TvMusicLook.kt): only how it is laid out and how a remote moves through
 * it is the TV's. On the TV the music is ONE section of the rail, not a side of its own as
 * on the phone (the owner, 2026-12-15: "we can just have a section for music"): one page
 * holds all of it. At its left the ways of looking at the music, with the song in the
 * player at their foot; at its right what the chosen one holds: Home (TvMusicHome.kt), the
 * library's lists, the search. From it open a page for one thing made of songs
 * (TvMusicSongs.kt) and what plays (TvMusicPlaying.kt).
 */

/** What the TV's music pages need from the shell. */
class TvMusicHands(
    val player: PlayerHands,
    val menus: MusicMenus?,
    val sheet: SheetHost,
    val hearts: Hearts?,
    val open: (Route) -> Unit = {},
    /** Music Discover, on a server that has a music source (null: it has none, and the page shows nothing of it). */
    val discover: TvDiscover? = null,
    /** Reads the songs of a thing held down, when an entry of its menu is chosen (null: only songs have menus). */
    val reads: MusicBrowse? = null,
    /** The songs of a mix (a radio the server makes). */
    val radio: (suspend (RadioOf) -> List<MusicTrack>)? = null,
)

/**
 * Music Discover as the TV's music page has it (docs/api/music-discover.md): one more way
 * of looking, whose tiles are songs the library does not have. The gets, what was hidden
 * and the rows are the phone's own stores (music/Discover.kt) and the menu's entries the
 * phone's; the TV has no pages of its own for an artist or an album at the source.
 */
class TvDiscover(val store: Discover, private val sheet: SheetHost, private val scope: CoroutineScope) {
    private val acts = DiscoverActs(
        get = { card -> scope.launch { store.gets.ask(card) } }, giveUp = { get -> scope.launch { store.gets.giveUp(get) } }, hide = { card -> store.hidden.hide(card) },
    )

    /** Whether the source fetches, as the rows last said of it. */
    val canGet: Boolean get() = store.rows.state.value.page?.source?.canGet ?: true

    /**
     * OK on a suggestion: its song is asked for (again, where it failed). One that is being
     * got has nothing to ask for: OK brings its menu, where it can be stopped.
     */
    fun press(card: DiscoverCard) {
        val get = store.gets.now.value.of(card)
        if (canGet && (get == null || get.failed)) acts.get(card) else hold(card)
    }

    /** Hold OK on a suggestion: its menu. */
    fun hold(card: DiscoverCard) = sheet.show(discoverSongMenu(card, store.gets.now.value.of(card), canGet, acts, pages = false))
}

/**
 * Does this server have music? What it said last time holds until it answers (Prefs.hasMusic),
 * so the rail does not gain or lose its way to the music a moment after the app opened.
 */
suspend fun askForMusic(app: RoxyApp) {
    runCatching { app.api.music.home().counts.tracks > 0 }
        .onSuccess { app.prefs.setHasMusic(it) }
        .onFailure { timber.log.Timber.i("whether the server has music: %s", it.message) }
}

// ---------------------------------------------------------------------------------------
// Tiles and shelves

/**
 * One tile: a song ([track]: OK plays its list from there), or something that opens a page
 * ([open]: an album, an artist, a playlist, the liked songs, a genre), or a mix ([radio]).
 */
data class MusicTile(
    val key: String, val title: String, val line: String,
    val art: String? = null, val arts: List<String> = emptyList(), val round: Boolean = false,
    val track: MusicTrack? = null, val open: Route? = null,
    /** A suggestion of music Discover: a song the library does not have (OK gets it), until it arrived and [track] is the library's own song. */
    val card: DiscoverCard? = null,
    /** A word under a suggestion's tile: why it is suggested, how its get stands. */
    val note: String? = null,
    /** [note] says something is happening or was done (drawn in the accent), not why the song is suggested. */
    val noted: Boolean = false,
    /** A word in the cover's corner: a song's place among the most played, how long ago it was heard. */
    val mark: String? = null,
    /** A mix: the radio OK starts. */
    val radio: RadioOf? = null,
)

/** A suggested song as a tile. Its key is its song's, so it is the same tile when the song arrives and the focus stays on it. */
fun suggestionTile(c: DiscoverCard) = MusicTile("discover:" + c.key, c.title, c.credit, c.art, card = c, note = c.why.orEmpty())

/** How a get stands, in the word or two a tile has room for under its artist. */
fun tileNote(get: DiscoverGet, nowMs: Long = System.currentTimeMillis()): String = when (get.state) {
    GetState.QUEUED -> "Getting…"
    GetState.FETCHING -> get.progress?.takeIf { it > 0 }?.let { "Getting… " + Math.round(it * 100).toInt().coerceIn(1, 100) + "%" } ?: "Getting…"
    else -> getShort(get, nowMs)
}

/**
 * A suggestion's tile as it stands now: the library's own song once its get arrived (or
 * the library has it after all), else itself with a note of how its get stands. Any other
 * tile is as it is.
 */
fun tileNow(tile: MusicTile, gets: Gets.Now, nowMs: Long = System.currentTimeMillis()): MusicTile {
    val card = tile.card ?: return tile
    val get = gets.of(card)
    val track = songOf(card, get)
    return when {
        track != null -> tile.copy(track = track, note = "In your library", noted = true)
        get != null -> tile.copy(note = tileNote(get, nowMs), noted = true)
        else -> tile
    }
}

/** The songs Discover suggests, as tiles: every row's songs in the rows' order, each song once. (Albums and artists have no page on the TV.) */
fun discoverTiles(page: DiscoverPage): List<MusicTile> = page.rows.flatMap { it.items }.filter { it.kind == "song" }.distinctBy { it.key }.map(::suggestionTile)

fun songTile(t: MusicTrack) = MusicTile("song:" + t.id, t.title, t.artist, t.art, track = t)
fun albumTile(a: MusicAlbum) = MusicTile("album:" + a.id, a.title, a.artist, a.art, open = Route.MusicAlbum(a.id))
fun artistTile(a: MusicArtist) = MusicTile("artist:" + a.id, a.name, plural(a.trackCount, "song"), a.art, round = true, open = Route.MusicArtist(a.id))
fun playlistTile(p: MusicPlaylist) = MusicTile("playlist:" + p.id, p.name, plural(p.trackCount, "song"), arts = p.art, open = Route.MusicPlaylist(p.id))
fun genreTile(g: MusicGenre) = MusicTile("genre:" + g.name, g.name, plural(g.trackCount, "song"), open = Route.MusicGenre(g.name))
val LikedTile = MusicTile("liked", "Liked Songs", "Every song with a heart", open = Route.MusicLiked)

/** A way of looking at the music, in the page's list. */
class Shelf(val key: String, val label: String, val icon: ImageVector)

/** The shelf that is no list of its own: a field, and what was found. */
const val SEARCH_SHELF = "search"

/** The shelf the page begins on: rows of what was played, what came in, mixes (TvMusicHome.kt). */
const val HOME_SHELF = "home"

/** The shelf of songs the library does not have (music Discover): there on a server with a music source. */
const val DISCOVER_SHELF = "discover"

private val SHELVES by lazy {
    listOf(
        Shelf(SEARCH_SHELF, "Search", MusicIcons.Search), Shelf(HOME_SHELF, "Home", MusicIcons.Home), Shelf(DISCOVER_SHELF, "Discover", Icons.Outlined.Explore),
        Shelf("songs", "Songs", Icons.Outlined.MusicNote), Shelf("albums", "Albums", Icons.Outlined.Album), Shelf("artists", "Artists", Icons.Outlined.Person),
        Shelf("playlists", "Playlists", MusicIcons.Playlists), Shelf("genres", "Genres", Icons.Outlined.Category),
    )
}

/** The page's list. [discover]: the server has a music source, and Discover stands after Home. (What was played and what came in are rows of Home, and the genres one entry: a list of its own for each was 60 rows to walk past.) */
fun shelves(discover: Boolean = false): List<Shelf> = SHELVES.filter { discover || it.key != DISCOVER_SHELF }

/** What a shelf can be sorted by, as the phone's lists (none: it has one order). */
fun sortsOf(key: String): List<SortChoice> = when (key) {
    "songs" -> SONG_SORTS
    "albums" -> ALBUM_SORTS
    "artists" -> ARTIST_SORTS
    else -> emptyList()
}

/** The order a shelf has until another is chosen: the first of its sorts. */
fun firstOrder(key: String): Order = Order(sortsOf(key).firstOrNull()?.id.orEmpty())

/** What a shelf holds, in [order]. [genres] reads the library's genres, the fullest first here. */
suspend fun readShelf(key: String, music: MusicBrowse, order: Order = firstOrder(key), genres: suspend () -> List<MusicGenre> = { emptyList() }): List<MusicTile> = when (key) {
    "songs" -> music.allTracks(TracksQuery(sort = order.sort, dir = order.dir)).map(::songTile)
    "albums" -> music.allAlbums(AlbumsQuery(sort = order.sort, dir = order.dir)).map(::albumTile)
    "artists" -> music.allArtists(ArtistsQuery(sort = order.sort, dir = order.dir)).map(::artistTile)
    "playlists" -> listOf(LikedTile) + music.playlists().map(::playlistTile)
    "genres" -> genres().sortedWith(compareByDescending<MusicGenre> { it.trackCount }.thenBy { it.name }).map(::genreTile)
    else -> emptyList()
}.distinctBy { it.key }

/** What was found, as tiles: the songs first, then the albums, then the artists. */
fun foundTiles(found: tv.roxy.tv.api.MusicSearch): List<MusicTile> = (found.tracks.map(::songTile) + found.albums.map(::albumTile) + found.artists.map(::artistTile)).distinctBy { it.key }

/** Tiles of one kind under one head (null: none), in one form. */
internal class TilePart(val head: String?, val icon: ImageVector?, val form: TileForm, val tiles: List<MusicTile>)

/** What was found, each kind under its own head: the songs as rows, the albums as covers, the artists round. */
internal fun foundParts(tiles: List<MusicTile>): List<TilePart> = listOf(
    TilePart("Songs", Icons.Outlined.MusicNote, TileForm.Row, tiles.filter { it.track != null }),
    TilePart("Albums", Icons.Outlined.Album, TileForm.Cover, tiles.filter { it.open is Route.MusicAlbum }),
    TilePart("Artists", Icons.Outlined.Person, TileForm.Round, tiles.filter { it.open is Route.MusicArtist }),
).filter { it.tiles.isNotEmpty() }

/** How a shelf's tiles are drawn. */
internal fun shelfForm(key: String): TileForm = when (key) {
    "songs" -> TileForm.Row
    "artists" -> TileForm.Round
    "genres" -> TileForm.Name
    else -> TileForm.Cover
}

/**
 * OK on a tile: a song plays, with the other songs among [tiles] as its queue, in their
 * order; a mix plays; anything else opens its page.
 */
fun pressTile(tiles: List<MusicTile>, tile: MusicTile, now: NowPlaying, hands: TvMusicHands) {
    val track = tile.track
    // A suggestion that has not arrived: OK gets it.
    if (track == null && tile.card != null) { hands.discover?.press(tile.card); return }
    if (track == null && tile.radio != null) { hands.menus?.radio(tile.radio); return }
    if (track == null) { tile.open?.let(hands.open); return }
    val songs = tiles.mapNotNull { it.track }
    val i = songs.indexOfFirst { it.id == track.id }
    if (i >= 0) hands.player.press(songs, i, markedRow(songs, now, null), null)
}

/** Whether holding OK on [tile] brings a menu. */
internal fun holds(tile: MusicTile, hands: TvMusicHands): Boolean =
    tile.track != null || tile.card != null || (hands.menus != null && (if (tile.radio != null) hands.radio != null else hands.reads != null && tile.open != null))

/**
 * Hold OK on a tile: its menu. A song's own; an album's, an artist's, a playlist's, a
 * genre's or a mix's, whose songs are read only when an entry is chosen (as on the phone's
 * Home).
 */
fun holdTile(tile: MusicTile, hands: TvMusicHands) {
    // A suggestion that has not arrived has a menu of its own (get it, stop getting it, not interested).
    if (tile.track == null && tile.card != null) { hands.discover?.hold(tile.card); return }
    val menus = hands.menus ?: return
    if (tile.track != null) { hands.sheet.show(menus.song(tile.track)); return }
    if (tile.radio != null) {
        val songs = hands.radio ?: return
        val artist = tile.radio.takeIf { it.kind == "artist" }?.id
        hands.sheet.show(menus.songsOf(tile.title, tile.line, null, play = true, extra = listOfNotNull(artist?.let { id -> SheetEntry("Go to artist") { hands.open(Route.MusicArtist(id)) } })) { songs(tile.radio) }.about(tile.art))
        return
    }
    val reads = hands.reads ?: return
    val from = when (val r = tile.open) {
        is Route.MusicAlbum -> PlayedFrom.album(r.id)
        is Route.MusicArtist -> PlayedFrom.artist(r.id)
        is Route.MusicPlaylist -> PlayedFrom.playlist(r.id)
        null -> return
        else -> null
    }
    hands.sheet.show(menus.songsOf(tile.title, tile.line, from, play = true) { readSongs(tile.open, reads)?.tracks.orEmpty() }.about(tile.art ?: tile.arts.firstOrNull()))
}

// ---------------------------------------------------------------------------------------
// What is read, and kept a while

internal sealed interface Shown<out T> {
    data object Reading : Shown<Nothing>
    data class Failed(val message: String) : Shown<Nothing>
    data class Ready<T>(val data: T) : Shown<T>
}

/** What the page read, kept a few minutes for one profile of one server: going into an album and back does not read 800 songs again. */
internal object ShelfCache {
    const val FRESH_MS = 3 * 60_000L
    var owner: String? = null
    /** The lists, by shelf and order ([keyOf]). */
    val tiles = HashMap<String, Pair<Long, List<MusicTile>>>()
    /** The order each shelf was last put in. */
    val orders = HashMap<String, Order>()
    var home: Pair<Long, MusicHomeData>? = null
    /** Draws the albums to explore: the same ones for as long as the app runs. */
    var seed = kotlin.random.Random.nextLong(1, 1L shl 52)
    /** The pages of songs read last (an album's, a playlist's), the newest last. */
    val pages = LinkedHashMap<Route, TvSongs>()
    const val PAGES_KEPT = 12

    fun of(owner: String) {
        if (this.owner != owner) { tiles.clear(); pages.clear(); orders.clear(); home = null; this.owner = owner }
    }
    fun keep(route: Route, page: TvSongs) {
        pages.remove(route)
        pages[route] = page
        while (pages.size > PAGES_KEPT) pages.remove(pages.keys.first())
    }
    fun orderOf(shelf: String): Order = orders[shelf] ?: firstOrder(shelf)
    fun keyOf(shelf: String, order: Order = orderOf(shelf)): String = if (order.sort.isEmpty()) shelf else shelf + "|" + order.sort + "|" + order.dir.orEmpty()
    /** What was read of a list last, however long ago (null: nothing). */
    fun last(key: String): Shown.Ready<List<MusicTile>>? = tiles[key]?.let { Shown.Ready(it.second) }
    fun fresh(key: String, now: Long): List<MusicTile>? = tiles[key]?.takeIf { now - it.first < FRESH_MS }?.second
}

/** How many tiles of a new grid are composed a frame (each costs the TV 4-8 ms: two keep a frame near its 16 ms). */
const val TILES_A_FRAME = 2

/** Whether [now] is another grid than [was] (another shelf, other results), not the same one changed: none of its first rows were there. */
fun anotherGrid(was: List<MusicTile>, now: List<MusicTile>, columns: Int): Boolean {
    val before = was.mapTo(HashSet()) { it.key }
    return now.take(columns * 2).none { it.key in before }
}

// ---------------------------------------------------------------------------------------
// The music's page: the whole of the TV's music in one place

/** How long the remote must rest on a shelf before it is read from the server. */
const val SHELF_READ_AFTER_MS = 180L

/** A shelf kept from a read a moment ago shows at once; any other waits for the remote to rest on it. */
fun shelfReadWaits(kept: Boolean): Boolean = !kept

/** A grid goes back to its top when what it shows is another thing than before. */
fun startsAtTop(before: String?, now: String?): Boolean = now != null && now != before

/** What a page shows after a read: what was read, but a page that is on screen does not give way to a read that failed. */
internal fun <T> afterRead(shown: Shown<T>, read: Shown<T>): Shown<T> = if (read is Shown.Failed && shown is Shown.Ready) shown else read

/** [ask], as a page's state: what it gave, or why it did not. */
private suspend fun <T> readingOf(ask: suspend () -> T): Shown<T> = try {
    Shown.Ready(ask())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Shown.Failed(tv.roxy.tv.data.friendlyError(e, "the music"))
}

@Composable
fun TvMusicLibrary(now: NowPlaying, hands: TvMusicHands) {
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val session by app.prefs.session.collectAsStateWithLifecycle()
    val owner = shelfOwner(session.serverUrl, session.profileId)
    remember(owner) { ShelfCache.of(owner) }
    var chosen by rememberSaveable { mutableStateOf(HOME_SHELF) }
    val selected = shelfShown(chosen, hands.discover != null)
    var order by remember(owner, selected) { mutableStateOf(ShelfCache.orderOf(selected)) }
    val listKey = ShelfCache.keyOf(selected, order)
    var shown by remember(owner) { mutableStateOf<Map<String, Shown<List<MusicTile>>>>(ShelfCache.tiles.mapValues { Shown.Ready(it.value.second) }) }
    var home by remember(owner) { mutableStateOf<Shown<MusicHomeData>>(ShelfCache.home?.let { Shown.Ready(it.second) } ?: Shown.Reading) }
    fun read(shelf: String, sorted: Order, again: Boolean = false) {
        val key = ShelfCache.keyOf(shelf, sorted)
        val kept = ShelfCache.fresh(key, System.currentTimeMillis())
        if (kept != null && !again) { shown = shown + (key to Shown.Ready(kept)); return }
        // What was read before (or ahead of the page: TvMusicAhead.kt) stays on screen while it is read again; a first read shows that it is one.
        if (shown[key] !is Shown.Ready) shown = shown + (key to (ShelfCache.last(key) ?: Shown.Reading))
        scope.launch {
            val next = readingOf { readShelf(shelf, app.api.music, sorted, genres = { app.api.music.genres() }) }
            if (next is Shown.Ready && ShelfCache.owner == owner) ShelfCache.tiles[key] = System.currentTimeMillis() to next.data
            shown = shown + (key to afterRead(shown[key] ?: Shown.Reading, next))
        }
    }
    // Home is read again at every visit, behind what is shown: a song that was just played stands in its first rows.
    fun readHome() {
        if (home !is Shown.Ready) home = Shown.Reading
        scope.launch {
            val next = readingOf { readMusicHome(app.api.music, ShelfCache.seed) }
            if (next is Shown.Ready && ShelfCache.owner == owner) ShelfCache.home = System.currentTimeMillis() to next.data
            home = afterRead(home, next)
        }
    }
    // The list is walked with the remote: a shelf only passed over on the way is not read.
    LaunchedEffect(listKey, owner) {
        when (selected) {
            SEARCH_SHELF, DISCOVER_SHELF -> Unit
            HOME_SHELF -> { if (home is Shown.Ready) delay(SHELF_READ_AFTER_MS); readHome() }
            else -> {
                if (shelfReadWaits(ShelfCache.fresh(listKey, System.currentTimeMillis()) != null)) delay(SHELF_READ_AFTER_MS)
                read(selected, order)
            }
        }
    }
    // The other lists, while Home is looked at. (Not while one of them is: that one's own reading and covers go first.)
    val density = androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(owner, selected == HOME_SHELF && home is Shown.Ready) {
        val there = (home as? Shown.Ready)?.data?.takeIf { selected == HOME_SHELF } ?: return@LaunchedEffect
        delay(SHELVES_AHEAD_AFTER_MS)
        readShelvesAhead(owner, there.home.counts.tracks, app.api.music, genres = { app.api.music.genres() }, covers = { coversReady(app, it, density) })
    }
    fun again() = when (selected) {
        SEARCH_SHELF -> Unit
        HOME_SHELF -> readHome()
        DISCOVER_SHELF -> hands.discover?.store?.rows?.read() ?: Unit
        else -> read(selected, order, again = true)
    }
    tv.roxy.tv.ui.components.OnServerBack { again() }
    // Discover: its rows are the app's own store's (read while Home or the shelf itself is shown, and again every little while as long as
    // the server is still making them); the tiles go by the one store of gets, and by what was hidden here.
    val discover = hands.discover
    var suggested: Shown<List<MusicTile>>? = null
    var suggestions: List<MusicRow> = emptyList()
    if (discover != null && (selected == DISCOVER_SHELF || selected == HOME_SHELF)) {
        val rows by discover.store.rows.state.collectAsStateWithLifecycle()
        val gets by discover.store.gets.now.collectAsStateWithLifecycle()
        val gone by discover.store.hidden.version.collectAsStateWithLifecycle()
        // (As any shelf: one only passed over on the way down the list is not read.)
        LaunchedEffect(discover, selected) {
            if (shelfReadWaits(kept = rows.page != null)) delay(SHELF_READ_AFTER_MS)
            discover.store.rows.want()
        }
        // A song that arrived is in the library: Home is read again ("Recently added" has it).
        val arrivals by discover.store.gets.arrivals.collectAsStateWithLifecycle()
        val before = remember { arrivals }
        LaunchedEffect(arrivals) { if (arrivals != before && selected == HOME_SHELF) readHome() }
        if (selected == DISCOVER_SHELF) suggested = remember(rows, gets, gone) { discoverShelf(rows, gets, discover.store.hidden::has) }
        else suggestions = remember(rows, gets, gone) { rows.page?.let { discoverRows(it, gets, discover.store.hidden::has) }.orEmpty() }
    }
    // The search, as the shows' search asks: a moment after the last letter.
    var words by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<Shown<List<MusicTile>>?>(null) }
    // The words as the server read them, when one was spelled wrong.
    var readAs by remember { mutableStateOf("") }
    LaunchedEffect(words) {
        val asked = words.trim()
        if (asked.isEmpty()) { found = null; readAs = ""; return@LaunchedEffect }
        delay(350)
        if (found !is Shown.Ready) found = Shown.Reading
        found = readingOf { app.api.music.search(asked).also { readAs = it.corrected }.let(::foundTiles) }
    }
    val hearts = hands.hearts?.version?.collectAsStateWithLifecycle()
    val homeRows: Shown<List<MusicRow>> = when (val h = home) {
        Shown.Reading -> Shown.Reading
        is Shown.Failed -> h
        is Shown.Ready -> remember(h.data, suggestions, hearts?.value) { Shown.Ready(homeRows(h.data, suggestions, mixes = hands.menus != null)) }
    }
    TvMusicPage {
        TvMusicLibraryBody(
            shelves(discover != null), selected, suggested ?: shown[listKey] ?: remember(listKey) { ShelfCache.last(listKey) } ?: Shown.Reading, now, hands, onShelf = { chosen = it }, onRetry = ::again,
            words = words, onWords = { words = it }, found = found, readAs = readAs, home = homeRows,
            order = order, onOrder = { ShelfCache.orders[selected] = it; order = it },
        )
    }
}

/** The shelf the page is on: the chosen one, but not Discover's on a server that has no music source (any more): then Home. */
fun shelfShown(selected: String, discover: Boolean): String = if (selected == DISCOVER_SHELF && !discover) HOME_SHELF else selected

/**
 * What the Discover shelf shows: the rows' songs as tiles, each as its get stands now, what
 * was hidden here left out. While the server is still making the rows and has none yet,
 * the shelf is being read; a failure only while there is nothing to show.
 */
internal fun discoverShelf(rows: DiscoverRows.State, gets: Gets.Now, hidden: (DiscoverCard) -> Boolean, nowMs: Long = System.currentTimeMillis()): Shown<List<MusicTile>> {
    val page = rows.page ?: return if (rows.failed != null) Shown.Failed(rows.failed) else Shown.Reading
    val tiles = discoverTiles(page).filter { t -> t.card == null || !hidden(t.card) }.map { tileNow(it, gets, nowMs) }
    return if (tiles.isEmpty() && page.making) Shown.Reading else Shown.Ready(tiles)
}

/**
 * The page: at the left the ways of looking at the music, with the song in the player at
 * their foot; at the right what the chosen one holds, under a line of its own that says
 * what it is and, where it has any, holds its buttons (play all, the order).
 */
@Composable
internal fun TvMusicLibraryBody(
    all: List<Shelf>, selected: String, state: Shown<List<MusicTile>>, now: NowPlaying, hands: TvMusicHands, onShelf: (String) -> Unit, onRetry: () -> Unit,
    words: String = "", onWords: (String) -> Unit = {}, found: Shown<List<MusicTile>>? = null, /** The searched words as the server read them, "" when as typed. */ readAs: String = "",
    home: Shown<List<MusicRow>> = Shown.Reading, order: Order = firstOrder(selected), onOrder: (Order) -> Unit = {},
) {
    val memory = rememberFocusMemory()
    RegisterPageEntry { memory.restore("shelf/$selected") }
    val grid = rememberLazyGridState()
    val foundGrid = rememberLazyGridState()
    val lastTile = remember { arrayOfNulls<String>(1) }
    val lastFound = remember { arrayOf(memory.key?.takeIf { it.startsWith("found/") && it != "found/field" }) }
    val homePlace = rememberHomePlace(memory)
    // Which list the grid shows: kept with the page, so the shelf come back to (from an album, from what plays) is where it was left.
    val listed = selected + "|" + order.sort + "|" + order.dir.orEmpty()
    val gridShows = rememberSaveable { mutableStateOf<String?>(listed) }
    val toShelf = { memory.requester("shelf/$selected") }
    // Right from the list: into what the chosen shelf shows (the search's field, Home's card, a tile).
    val toPane = {
        when (selected) {
            SEARCH_SHELF -> memory.requester("found/field")
            HOME_SHELF -> homePlace.target()?.let(memory::requester) ?: FocusRequester.Cancel
            else -> gridTarget(grid, lastTile[0], memory, "tiles")
        }
    }
    val look = LocalMusicLook.current
    Row(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(start = TvMusicDims.SideStart, top = TvMusicDims.FirstLine - 22.dp, bottom = 20.dp).width(TvMusicDims.SideWidth).fillMaxHeight()) {
            Box(modifier = Modifier.height(44.dp).padding(start = 16.dp), contentAlignment = Alignment.CenterStart) { Text("Music", color = look.text, fontSize = TvMusicType.brand, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.testTag("music-name-of-all")) }
            Spacer(Modifier.height(4.dp))
            all.forEachIndexed { i, s ->
                SideRow(
                    s, chosen = s.key == selected, onClick = { onShelf(s.key) }, onFocused = { onShelf(s.key) },
                    // (The list's ends are ends: beside its first row are the pane's buttons, higher up, and Up went to them.)
                    modifier = Modifier.focusKey(memory, "shelf/${s.key}").focusProperties {
                        right = toPane()
                        if (i == 0) up = FocusRequester.Cancel
                        if (i == all.lastIndex) down = if (now.active) memory.requester("shelf/playing") else FocusRequester.Cancel
                    }.testTag("shelf-${s.key}"),
                )
            }
            Spacer(Modifier.weight(1f))
            // The song in the player, at the foot of the list as the phone has it at the foot of the screen: the way to its page.
            if (now.active) SidePlayer(now, hands, modifier = Modifier.requiredWidth(TvMusicDims.SideWidth + TvMusicDims.Frame * 2).focusKey(memory, "shelf/playing").focusProperties { right = toPane(); up = memory.requester("shelf/" + all.last().key); down = FocusRequester.Cancel })
        }
        Column(modifier = Modifier.padding(start = TvMusicDims.PaneStart - TvMusicDims.SideStart - TvMusicDims.SideWidth).fillMaxSize().endsBelow()) {
            when (selected) {
                SEARCH_SHELF -> SearchPane(words, onWords, found, readAs, now, hands, memory, foundGrid, lastFound, toShelf)
                HOME_SHELF -> when (home) {
                    Shown.Reading -> HomeWaits()
                    is Shown.Failed -> tv.roxy.tv.ui.components.TvPageError(home.message, onRetry = onRetry, start = 0.dp)
                    is Shown.Ready -> if (home.data.isEmpty()) TvMusicSays("No music here yet.", modifier = Modifier.padding(top = TvMusicDims.Top)) else TvMusicHomeRows(home.data, now, hands, memory, homePlace, toShelf)
                }
                else -> {
                    val tiles = (state as? Shown.Ready)?.data
                    PaneHead(all.first { it.key == selected }, tiles, sortsOf(selected), order, onOrder, hands, memory, toShelf, down = { gridTarget(grid, lastTile[0], memory, "tiles") })
                    when (state) {
                        // (Discover, still being made by the server, says what it is doing.)
                        Shown.Reading -> if (selected == DISCOVER_SHELF) TvMusicSays("Looking for songs you do not have yet…", modifier = Modifier.testTag("music-reading")) else TilesWait(shelfForm(selected))
                        is Shown.Failed -> tv.roxy.tv.ui.components.TvPageError(state.message, onRetry = onRetry, start = 0.dp)
                        // (With no tiles the grid says so itself: the last tile may go with the focus on it, which it hands on first.)
                        is Shown.Ready -> TvTileGrid(
                            state.data, listOf(TilePart(null, null, shelfForm(selected), state.data)), now, hands, memory, key = "tiles", state = grid, lastTile = lastTile, shows = gridShows, showing = listed,
                            leftTarget = toShelf, upTarget = if (headHasButtons(selected)) ({ headTarget(selected, memory) }) else null, empty = emptyShelfSays(selected),
                        )
                    }
                }
            }
        }
    }
}

/** A way of looking at the music: a pill, filled with the pale tone while the remote is on it, a shade of the colour while it is only the chosen one. */
@Composable
private fun SideRow(shelf: Shelf, chosen: Boolean, onClick: () -> Unit, onFocused: () -> Unit, modifier: Modifier) {
    val look = LocalMusicLook.current
    TvFocusable(onClick = onClick, onFocused = onFocused, modifier = modifier.padding(bottom = 2.dp).fillMaxWidth(), focusedBackground = look.accent, background = if (chosen) look.pill else Color.Transparent, shape = RoundedCornerShape(50)) { focused ->
        val ink = when { focused -> look.onAccent; chosen -> look.text; else -> look.soft }
        Row(modifier = Modifier.height(42.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(shelf.icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            Text(shelf.label, color = ink, fontSize = TvMusicType.row, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 13.dp))
        }
    }
}

/** The closed player at the foot of the list: the cover, two lines, how far the song is. OK opens its page; held, the song's menu. */
@Composable
private fun SidePlayer(now: NowPlaying, hands: TvMusicHands, modifier: Modifier) {
    val track = now.track ?: return
    val look = LocalMusicLook.current
    // Read where it is drawn, so a look at the clock composes nothing.
    val position = remember(track.id) { mutableLongStateOf(hands.player.position()) }
    LaunchedWhileStarted(track.id, now.playing) {
        while (true) {
            position.longValue = hands.player.position()
            if (!now.playing && !now.loading) break
            delay(1_000)
        }
    }
    TvMusicCard(
        onClick = { hands.open(Route.MusicPlaying) }, onLongClick = hands.menus?.let { m -> { hands.sheet.show(m.song(track)) } },
        ground = look.fill, fade = look.fillEnd, corner = 14.dp, modifier = modifier.testTag("music-playing-row"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(58.dp).drawBehind {
                val done = played(position.longValue, hands.player.duration().takeIf { it > 0 } ?: track.durationMs)
                val h = 2.5.dp.toPx()
                val side = 16.dp.toPx() // (past the card's round corners, or its end stood out of them)
                val wide = size.width - 2 * side
                drawRoundRect(look.onFill.copy(alpha = 0.18f), topLeft = androidx.compose.ui.geometry.Offset(side, size.height - h), size = Size(wide, h), cornerRadius = CornerRadius(h / 2))
                drawRoundRect(look.accent, topLeft = androidx.compose.ui.geometry.Offset(side, size.height - h), size = Size(wide * done, h), cornerRadius = CornerRadius(h / 2))
            }.padding(start = 6.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(track.art, track.title, 44.dp, shape = MusicShape.smallCover)
            Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                Text(track.title, color = look.onFill, fontSize = TvMusicType.card, lineHeight = 18.sp(), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = look.text, fontSize = TvMusicType.small, lineHeight = 16.sp(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun Int.sp() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

/** Whether a shelf's line has buttons: the songs to play them all, and the lists that can be sorted. */
internal fun headHasButtons(key: String): Boolean = sortsOf(key).isNotEmpty()

/** The button of a shelf's line that Up from its tiles goes to: the one it was left on, else the first. */
private fun headTarget(key: String, memory: FocusMemory): FocusRequester {
    val there = if (key == "songs") listOf("head/play", "head/shuffle", "head/sort") else listOf("head/sort")
    return memory.requester(memory.key?.takeIf { it in there } ?: there.first())
}

/** A list's own line: what it is and how many, and its buttons at the end: play all of it, in a random order, and the order it stands in. */
@Composable
private fun PaneHead(shelf: Shelf, tiles: List<MusicTile>?, sorts: List<SortChoice>, order: Order, onOrder: (Order) -> Unit, hands: TvMusicHands, memory: FocusMemory, toShelf: () -> FocusRequester, down: () -> FocusRequester) {
    val look = LocalMusicLook.current
    val songs = if (shelf.key == "songs") tiles else null
    fun place(first: Boolean) = Modifier.focusProperties { this.down = down(); up = FocusRequester.Cancel; if (first) left = toShelf() }
    Row(modifier = Modifier.padding(top = TvMusicDims.FirstLine - 22.dp, start = TvMusicDims.Frame, end = TvMusicDims.PaneEnd + TvMusicDims.Frame, bottom = 10.dp).fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(shelf.label, color = look.text, fontSize = TvMusicType.page, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.testTag("head-name"))
        if (!tiles.isNullOrEmpty() && shelf.key != DISCOVER_SHELF) Text("%,d".format(tiles.size), color = look.soft, fontSize = TvMusicType.head, maxLines = 1, modifier = Modifier.padding(start = 2.dp, top = 5.dp))
        Spacer(Modifier.weight(1f))
        if (songs != null) {
            val all = { songs.mapNotNull { it.track } }
            TvMusicPill("Play", { all().let { if (it.isNotEmpty()) hands.player.play(it, 0, null) } }, icon = MusicIcons.Play, strong = true, height = 40.dp, modifier = Modifier.focusKey(memory, "head/play").then(place(first = true)).testTag("head-play"))
            TvMusicButton(MusicIcons.Shuffle, "Shuffle", { all().let { if (it.isNotEmpty()) hands.player.shuffle(it, null) } }, size = 40.dp, ground = true, modifier = Modifier.focusKey(memory, "head/shuffle").then(place(first = false)).testTag("head-shuffle"))
        }
        if (sorts.isNotEmpty()) {
            val current = sorts.firstOrNull { it.id == order.sort } ?: sorts.first()
            TvMusicPill(
                current.label, { hands.sheet.show(sortSheet(sorts, order, onOrder)) }, height = 40.dp, says = "Sorted by ${current.label}. Choose another order",
                modifier = Modifier.focusKey(memory, "head/sort").then(place(first = songs == null)).testTag("head-sort"),
            ) { ink -> Icon(if (order.down) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, contentDescription = if (order.down) "Descending" else "Ascending", tint = ink, modifier = Modifier.padding(start = 6.dp).size(20.dp)) }
        }
    }
}

/** The orders a list can have: the one it has is marked, and chosen again it turns the list around. */
internal fun sortSheet(sorts: List<SortChoice>, order: Order, set: (Order) -> Unit): SheetAsk = SheetAsk(
    "Sort by", null,
    sorts.map { s ->
        val on = s.id == order.sort
        SheetEntry(s.label, icon = if (on) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, detail = if (on) "Turn it around" else null) { set(if (on) order.turned() else Order(s.id)) }
    },
)

/** The search: a field, and under it what was found, each kind under its own head. */
@Composable
private fun SearchPane(
    words: String, onWords: (String) -> Unit, found: Shown<List<MusicTile>>?, readAs: String, now: NowPlaying, hands: TvMusicHands,
    memory: FocusMemory, grid: LazyGridState, lastFound: Array<String?>, toShelf: () -> FocusRequester,
) {
    val look = LocalMusicLook.current
    TvTextField(
        words, onWords, placeholder = "Search songs, albums, artists", imeAction = ImeAction.Search, icon = MusicIcons.Search, shape = RoundedCornerShape(50), accent = look.accent,
        background = look.cardHigh, textColor = look.text, placeholderColor = look.soft, inset = 18.dp,
        // (Its edges are the cards' under it, and its ring is as wide as theirs.)
        modifier = Modifier.padding(start = TvMusicDims.Frame, end = TvMusicDims.PaneEnd + TvMusicDims.Frame, top = TvMusicDims.FirstLine - 25.dp, bottom = 12.dp).testTag("music-search").focusKey(memory, "found/field")
            .focusProperties { left = toShelf(); down = gridTarget(grid, lastFound[0], memory, "found") },
    )
    if (found is Shown.Ready && found.data.isNotEmpty()) tv.roxy.tv.ui.components.ReadAs(readAs, soft = look.soft, strong = look.text, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp), fontSize = TvMusicType.row)
    when (found) {
        null -> TvMusicSays("Type a song's, an album's or an artist's name.")
        Shown.Reading -> TvMusicSays("Searching…")
        is Shown.Failed -> TvMusicSays(found.message)
        is Shown.Ready ->
            if (found.data.isEmpty()) TvMusicSays("Nothing in your library for “${words.trim()}”.")
            else TvTileGrid(found.data, foundParts(found.data), now, hands, memory, key = "found", state = grid, lastTile = lastFound, leftTarget = toShelf, upTarget = { memory.requester("found/field") })
    }
}

/** What an empty shelf says. */
fun emptyShelfSays(key: String): String = when (key) {
    DISCOVER_SHELF -> "Nothing to suggest yet. Suggestions are made from what you listen to."
    "playlists" -> "No playlists yet."
    else -> "Nothing here yet."
}

// ---------------------------------------------------------------------------------------
// Tiles in a grid

/** How many tiles of a form stand beside each other. */
internal fun across(form: TileForm): Int = when (form) {
    TileForm.Row -> 2
    TileForm.Name -> 3
    TileForm.Round -> 5
    else -> 4
}

/** The grid's columns where tiles of several forms share it: a number all of [across] divide. */
internal const val SLOTS = 60

/** The room the pane has across the TV's screen (960 dp). */
private val PaneWidth = 960.dp - TvMusicDims.PaneStart - TvMusicDims.PaneEnd

/** How wide a tile of a grid is: the pane, shared by as many as stand beside each other and the gaps between them. */
internal fun tileWidth(form: TileForm): Dp = across(form).let { n -> (PaneWidth - TvMusicDims.Gap * (n - 1)) / n }

/**
 * [count] columns as wide as each other to a pixel, wherever in the line they are. (The
 * list's own `Fixed` gives the pixels left over to the first columns: of 60 slots the first
 * 44 were a pixel wider, and the last tile of a line stood ten pixels nearer its neighbour.)
 */
internal class EvenCells(private val count: Int) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val room = (availableSize - spacing * (count - 1)).coerceAtLeast(count).toLong()
        return List(count) { i -> ((i + 1) * room / count - i * room / count).toInt() }
    }

    override fun hashCode(): Int = count
    override fun equals(other: Any?): Boolean = other is EvenCells && other.count == count
}

/** One cell of a grid: a tile, or a part's head. [first]: at its line's start; [top]: in the first line of tiles. */
internal class Cell(val key: String, val tile: MusicTile?, val part: TilePart, val span: Int, val first: Boolean, val top: Boolean)

/** [parts] as cells, one after another: each part's head on a line of its own, and its tiles from a new line on. */
internal fun cellsOf(parts: List<TilePart>): List<Cell> {
    val cells = ArrayList<Cell>()
    parts.forEachIndexed { p, part ->
        if (part.head != null) cells += Cell("#" + part.head, null, part, SLOTS, first = true, top = false)
        val n = across(part.form)
        part.tiles.forEachIndexed { i, t ->
            // The last tile before another part fills its line: the next part begins on a new one.
            val last = i == part.tiles.lastIndex && p < parts.lastIndex && parts[p + 1].head == null
            cells += Cell(t.key, t, part, if (last) SLOTS / n * (n - i % n) else SLOTS / n, first = i % n == 0, top = p == 0 && i < n)
        }
    }
    return cells
}

/** Where focus goes when it enters a grid of tiles from outside: the tile it was last on while that is on screen, else the first one showing. */
private fun gridTarget(grid: LazyGridState, last: String?, memory: FocusMemory, key: String): FocusRequester {
    val onScreen = grid.layoutInfo.visibleItemsInfo.map { it.key.toString() }.filter { !it.startsWith("#") }.map { "$key/$it" }
    return memory.requester(last?.takeIf { it in onScreen } ?: onScreen.firstOrNull() ?: "$key/first")
}

/**
 * The tile the focus goes to when the tile it is on ([focused], a tile's key) goes from a
 * grid that shows [was] and is about to show [now]: the one that takes its place, or the
 * last one when it was the last. Null when the focused tile stays, or no tile is left.
 */
internal fun tileAfter(was: List<MusicTile>, now: List<MusicTile>, focused: String?): MusicTile? {
    val at = was.indexOfFirst { it.key == focused }
    if (at < 0 || now.any { it.key == focused }) return null
    // (Its place among the tiles that stay: the ones before it are still before it.)
    val place = was.take(at).count { t -> now.any { it.key == t.key } }
    return now.getOrNull(place.coerceAtMost(now.lastIndex))
}

/**
 * [tiles], drawn as [parts] says. [shows] and [showing]: what the grid showed last and what
 * it shows now, for a grid that shows one of several things (the shelves).
 */
@Composable
private fun TvTileGrid(
    tiles: List<MusicTile>, parts: List<TilePart>, now: NowPlaying, hands: TvMusicHands, memory: FocusMemory, key: String,
    state: LazyGridState, lastTile: Array<String?>, shows: MutableState<String?>? = null, showing: String? = null,
    leftTarget: (() -> FocusRequester)? = null, upTarget: (() -> FocusRequester)? = null,
    /** What stands in the tiles' place when there are none (null: the grid is not drawn with none). */
    empty: String? = null,
) {
    // Another shelf starts at its top (a lazy grid would keep its place in the list); the
    // same shelf, come back to from a page it led to, is where it was left.
    LaunchedEffect(showing) {
        if (shows == null) return@LaunchedEffect
        if (startsAtTop(shows.value, showing)) state.scrollToItem(0)
        shows.value = showing
    }
    // What is drawn follows what there is to draw one frame behind, so that a tile that goes while the remote's focus is on
    // it (a suggestion the listener is not interested in; one the server no longer suggests) hands the focus to the tile in
    // its place FIRST. A focused tile that simply went left the focus to the system, which put it on the page's first row,
    // the Search: the page then showed the search in the shelf's place.
    var shown by remember { mutableStateOf(tiles to cellsOf(parts)) }
    val focused = remember { arrayOfNulls<String>(1) }
    val columns = across(parts.firstOrNull()?.form ?: TileForm.Cover)
    // Another grid of tiles (another shelf, another search) comes in a few tiles a frame: composed in the one frame
    // the shelf changed in, it took that frame 50-111 ms on the TV (4-8 ms a tile), and the page was 14% janky while
    // the remote walked the shelves (six-area audit, tv-jank.md). A grid that only changes (a suggestion that goes, a
    // get's state) is drawn whole at once.
    // (One come back to is there whole down to the tile it was left on, or the remote found no tile there and went to the
    // list at the side; and scrolled down, all of it: a grid of two tiles has nowhere to be scrolled to, and began anew.)
    var filled by remember { mutableIntStateOf(if (state.firstVisibleItemIndex > 0) shown.second.size else maxOf(TILES_A_FRAME, shown.second.indexOfFirst { "$key/${it.key}" == memory.key } + 1)) }
    LaunchedEffect(tiles) {
        if (shown.first === tiles) return@LaunchedEffect
        val going = focused[0]
        if (going != null && tiles.none { it.key == going }) {
            val next = tileAfter(shown.first, tiles, going)
            // The tile in its place; with none left (or that one not on screen), the list the grid was entered from.
            if (next == null || !memory.tryFocus("$key/${next.key}")) runCatching { leftTarget?.invoke()?.requestFocus() }
        }
        if (anotherGrid(shown.first, tiles, columns)) filled = TILES_A_FRAME
        shown = tiles to cellsOf(parts)
    }
    val (drawn, cells) = shown
    LaunchedEffect(cells, filled < cells.size) {
        while (filled < cells.size) {
            withFrameNanos { }
            // Once the screen is full, the rest are only places in the list: all of them at once.
            filled = if (state.layoutInfo.visibleItemsInfo.size < filled) cells.size else filled + TILES_A_FRAME
        }
    }
    if (cells.isEmpty() && empty != null) {
        TvMusicSays(empty)
        return
    }
    val pages = tv.roxy.tv.ui.pages()
    val plays = now.track?.id
    // (What plays as it is when OK is pressed: read here, a pause composed every tile again.)
    val nowThen by rememberUpdatedState(now)
    val hearts = hands.hearts?.version?.collectAsStateWithLifecycle()
    CoversAhead(drawn, cells.size, reach = columns * linesOnScreen(parts.firstOrNull()?.form ?: TileForm.Cover), shows = { state.onScreen }) { i ->
        cells.getOrNull(i)?.let { c -> c.tile?.let { tileCovers(it, c.part.form, tileWidth(c.part.form)) } }.orEmpty()
    }
    val keys = rememberGridKeys(state)
    // Tiles of one form with no heads: a plain grid, which finds any place in a long list at once (spans have to be counted to it).
    val even = cells.none { it.tile == null || it.part !== cells[0].part }
    LazyVerticalGrid(
        columns = if (even) EvenCells(columns) else EvenCells(SLOTS), state = state,
        contentPadding = PaddingValues(end = TvMusicDims.PaneEnd, bottom = 36.dp), horizontalArrangement = Arrangement.spacedBy(TvMusicDims.Gap),
        modifier = Modifier.fillMaxSize().then(keys.grid).testTag("music-tiles"),
    ) {
        itemsIndexed(if (filled >= cells.size) cells else cells.subList(0, filled), key = { _, c -> c.key }, span = if (even) null else { _, c -> GridItemSpan(c.span) }, contentType = { _, c -> if (c.tile == null) null else c.part.form }) { _, cell ->
            val tile = cell.tile
            if (tile == null) {
                TvMusicHead(cell.part.head.orEmpty(), cell.part.icon, count = cell.part.tiles.size.toString(), modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = TvMusicDims.UnderHead).height(34.dp))
                return@itemsIndexed
            }
            val liked = tile.track != null && hands.hearts != null && remember(hearts?.value, tile.track) { hands.hearts.isOn("track", tile.track.id, tile.track.favorite) }
            Box(modifier = Modifier.padding(bottom = TvMusicDims.Gap)) {
                TvMusicTile(
                    tile, playing = tile.track != null && tile.track.id == plays, form = cell.part.form, width = tileWidth(cell.part.form), liked = liked,
                    onClick = { pressTile(drawn, tile, nowThen, hands) }, onLongClick = if (holds(tile, hands)) ({ holdTile(tile, hands) }) else null,
                    modifier = Modifier.focusKey(memory, "$key/${tile.key}").then(keys.cell(cell.key))
                        .onFocusChanged {
                            if (it.isFocused) { lastTile[0] = "$key/${tile.key}"; focused[0] = tile.key; pages?.ahead?.rest(pages.at(tile.open)) } else if (focused[0] == tile.key) focused[0] = null
                        }
                        .then(if (leftTarget != null && cell.first) Modifier.focusProperties { left = leftTarget() } else Modifier)
                        .then(if (cell.top) Modifier.focusProperties { up = upTarget?.invoke() ?: FocusRequester.Cancel } else Modifier),
                )
            }
        }
    }
}

/** A list being read: its tiles' places, standing still where the tiles will. */
@Composable
private fun TilesWait(form: TileForm) {
    val look = LocalMusicLook.current
    val n = across(form)
    val high = when (form) { TileForm.Row -> TvSongRowHeight; TileForm.Name -> 68.dp; TileForm.Round -> tileWidth(form) + 44.dp; else -> tileWidth(form) + 43.dp }
    Box(
        modifier = Modifier.fillMaxSize().testTag("music-reading").drawBehind {
            val wide = tileWidth(form).toPx()
            val gap = TvMusicDims.Frame.toPx()
            val across = wide + TvMusicDims.Gap.toPx()
            val step = high.toPx() + TvMusicDims.Gap.toPx()
            var y = 0f
            while (y < size.height) {
                for (i in 0 until n) {
                    val at = androidx.compose.ui.geometry.Offset(i * across + gap, y + gap)
                    if (form == TileForm.Round) drawCircle(look.card, radius = wide / 2 - gap - 1, center = androidx.compose.ui.geometry.Offset(i * across + wide / 2, y + wide / 2))
                    else drawRoundRect(look.card, topLeft = at, size = Size(wide - 2 * gap, high.toPx() - 2 * gap), cornerRadius = CornerRadius(12.dp.toPx()))
                }
                y += step
            }
        },
    )
}
