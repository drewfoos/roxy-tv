package tv.roxy.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.filled.TrendingUp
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.GetState
import tv.roxy.tv.music.Discover
import tv.roxy.tv.music.DiscoverRows
import tv.roxy.tv.music.Gets
import tv.roxy.tv.ui.phone.music.DiscoverActs
import tv.roxy.tv.ui.phone.music.discoverSongMenu
import tv.roxy.tv.ui.phone.music.getShort
import tv.roxy.tv.ui.phone.music.songOf
import androidx.compose.material.icons.filled.Explore
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.music.Repeat
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.Collage
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.MusicMenus
import tv.roxy.tv.ui.phone.music.NameAsk
import tv.roxy.tv.ui.phone.music.NameHost
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.TOAST_SHOWN_MS
import tv.roxy.tv.ui.phone.music.ToastHost
import tv.roxy.tv.ui.phone.music.clock
import tv.roxy.tv.ui.phone.music.litLine
import tv.roxy.tv.ui.phone.music.markedRow
import tv.roxy.tv.ui.phone.music.nameToSend
import tv.roxy.tv.ui.phone.music.plural
import tv.roxy.tv.ui.phone.music.press
import tv.roxy.tv.ui.phone.music.pressCounts
import tv.roxy.tv.ui.phone.music.queueEntries
import tv.roxy.tv.ui.phone.music.queueSays
import tv.roxy.tv.ui.phone.music.repeatSays
import tv.roxy.tv.ui.theme.RoxyColors

/*
 * Music on the TV: the music's side of the rail. The player, the queue, the listens, the
 * hearts and the menus' entries are the phone's own (music/, ui/phone/music/Menus.kt):
 * only what is drawn and how a remote moves through it is the TV's. On the TV the music is
 * ONE section of the rail, not a side of its own as on the phone (Drew, 2026-12-15: "we can
 * just have a section for music"): one page holds all of it (ways of looking at the music
 * at the left, the search among them, tiles at the right, as Browse is for the shows);
 * from it open a page for one thing made of songs (an album, an artist, a playlist, the
 * liked songs) and what plays, with the queue or the lyrics beside it.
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
 * ([open]: an album, an artist, a playlist, the liked songs).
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
)

/** A suggested song as a tile. Its key is its song's, so it is the same tile when the song arrives and the focus stays on it. */
fun suggestionTile(c: DiscoverCard) = MusicTile("discover:" + c.key, c.title, c.credit, c.art, card = c, note = c.why.orEmpty())

/** How a get stands, in the word or two a tile has room for under its artist. */
fun tileNote(get: DiscoverGet, nowMs: Long = System.currentTimeMillis()): String = when (get.state) {
    GetState.QUEUED -> "Getting\u2026"
    GetState.FETCHING -> get.progress?.takeIf { it > 0 }?.let { "Getting\u2026 " + Math.round(it * 100).toInt().coerceIn(1, 100) + "%" } ?: "Getting\u2026"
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
val LikedTile = MusicTile("liked", "Liked Songs", "Every song with a heart", open = Route.MusicLiked)

/** A way of looking at the music, in the Library's list. */
class Shelf(val key: String, val label: String, val icon: ImageVector? = null)

/** The shelf that is no list of its own: a field, and what was found. */
const val SEARCH_SHELF = "search"

/** The shelf of songs the library does not have (music Discover): there on a server with a music source. */
const val DISCOVER_SHELF = "discover"
private val DiscoverShelf = Shelf(DISCOVER_SHELF, "Discover", Icons.Filled.Explore)

private val SHELVES = listOf(
    Shelf(SEARCH_SHELF, "Search", Icons.Filled.Search),
    Shelf("played", "Recently Played", Icons.Filled.History),
    Shelf("added", "Newly Added", Icons.Filled.Bolt),
    Shelf("most", "Most Played", Icons.AutoMirrored.Filled.TrendingUp),
    Shelf("songs", "Songs", Icons.Filled.MusicNote),
    Shelf("albums", "Albums", Icons.Filled.Album),
    Shelf("artists", "Artists", Icons.Filled.Person),
    Shelf("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
)

/**
 * The page's list: the fixed ways first, then every genre the library has, the fullest
 * first. [discover]: the server has a music source, and Discover stands after what was
 * played, before the library's own lists.
 */
fun shelves(genres: List<MusicGenre>, discover: Boolean = false): List<Shelf> =
    SHELVES.flatMap { if (it.key == "most" && discover) listOf(it, DiscoverShelf) else listOf(it) } +
        genres.sortedWith(compareByDescending<MusicGenre> { it.trackCount }.thenBy { it.name }).map { Shelf("genre:" + it.name, it.name) }

/**
 * What a shelf holds. Songs come first in this library (most of its albums hold one song),
 * so the shelves of what was played and a genre's are songs; the liked songs are a playlist
 * among the playlists, as on the phone.
 */
suspend fun readShelf(key: String, music: MusicBrowse): List<MusicTile> = when {
    key == "played" -> music.home().recentlyPlayed.map(::songTile)
    key == "most" -> music.home().mostPlayed.map(::songTile)
    key == "added" -> music.home().recentlyAdded.mapNotNull { e -> e.album?.let(::albumTile) ?: e.track?.let(::songTile) }
    key == "songs" -> music.allTracks(TracksQuery(sort = "title")).map(::songTile)
    key == "albums" -> music.allAlbums(AlbumsQuery(sort = "artist")).map(::albumTile)
    key == "artists" -> music.allArtists(ArtistsQuery(sort = "name")).map(::artistTile)
    key == "playlists" -> listOf(LikedTile) + music.playlists().map(::playlistTile)
    key.startsWith("genre:") -> music.allTracks(TracksQuery(genre = key.removePrefix("genre:"), sort = "artist")).map(::songTile)
    else -> emptyList()
}.distinctBy { it.key }

/** What was found, as tiles: the songs first, then the albums, then the artists. */
fun foundTiles(found: tv.roxy.tv.api.MusicSearch): List<MusicTile> =
    (found.tracks.map(::songTile) + found.albums.map { albumTile(it).let { t -> t.copy(line = if (t.line.isEmpty()) "Album" else "Album  ·  " + t.line) } } + found.artists.map { artistTile(it).copy(line = "Artist") }).distinctBy { it.key }

/**
 * OK on a tile: a song plays, with the other songs among [tiles] as its queue, in their
 * order; anything else opens its page.
 */
fun pressTile(tiles: List<MusicTile>, tile: MusicTile, now: NowPlaying, hands: TvMusicHands) {
    val track = tile.track
    // A suggestion that has not arrived: OK gets it.
    if (track == null && tile.card != null) { hands.discover?.press(tile.card); return }
    if (track == null) { tile.open?.let(hands.open); return }
    val songs = tiles.mapNotNull { it.track }
    val i = songs.indexOfFirst { it.id == track.id }
    if (i >= 0) hands.player.press(songs, i, markedRow(songs, now, null), null)
}

/** Hold OK on a tile: a song's menu. (A tile that opens a page has its menu on that page.) */
fun holdTile(tile: MusicTile, hands: TvMusicHands) {
    // A suggestion that has not arrived has a menu of its own (get it, stop getting it, not interested).
    if (tile.track == null && tile.card != null) { hands.discover?.hold(tile.card); return }
    val track = tile.track ?: return
    hands.menus?.let { hands.sheet.show(it.song(track)) }
}

// ---------------------------------------------------------------------------------------
// What is read, and kept a while

internal sealed interface Shown<out T> {
    data object Reading : Shown<Nothing>
    data class Failed(val message: String) : Shown<Nothing>
    data class Ready<T>(val data: T) : Shown<T>
}

/** What the Library read, kept a few minutes for one profile of one server: going into an album and back does not read 800 songs again. */
internal object ShelfCache {
    const val FRESH_MS = 3 * 60_000L
    var owner: String? = null
    val tiles = HashMap<String, Pair<Long, List<MusicTile>>>()
    var genres: List<MusicGenre>? = null
    /** The pages of songs read last (an album's, a playlist's), the newest last. */
    val pages = LinkedHashMap<Route, TvSongs>()
    const val PAGES_KEPT = 12

    fun of(owner: String) {
        if (this.owner != owner) { tiles.clear(); pages.clear(); genres = null; this.owner = owner }
    }
    fun keep(route: Route, page: TvSongs) {
        pages.remove(route)
        pages[route] = page
        while (pages.size > PAGES_KEPT) pages.remove(pages.keys.first())
    }
    fun fresh(key: String, now: Long): List<MusicTile>? = tiles[key]?.takeIf { now - it.first < FRESH_MS }?.second
}

private const val TILE_COLUMNS = 4

/** How many tiles of a new grid are composed a frame (each costs the TV 4-8 ms: two keep a frame near its 16 ms). */
const val TILES_A_FRAME = 2

/** Whether [now] is another grid than [was] (another shelf, other results), not the same one changed: none of its first rows were there. */
fun anotherGrid(was: List<MusicTile>, now: List<MusicTile>, columns: Int): Boolean {
    val before = was.mapTo(HashSet()) { it.key }
    return now.take(columns * 2).none { it.key in before }
}
private val TileSize = 132.dp
private val ShelfStart = TvDims.RailWidth + 15.dp
private val ShelfWidth = 230.dp

// ---------------------------------------------------------------------------------------
// Parts

/** A tile: its cover (a playlist's is made of its songs' covers, an artist's is round), its name and a line under it. */
@Composable
fun TvMusicTile(tile: MusicTile, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = TileSize, onLongClick: (() -> Unit)? = null, onFocused: (() -> Unit)? = null) {
    TvFocusable(onClick = onClick, modifier = modifier.testTag("music-tile"), onFocused = onFocused, onLongClick = onLongClick) { focused ->
        Column(modifier = Modifier.border(TvDims.FocusBorder, if (focused) RoxyColors.accent else Color.Transparent).padding(TvDims.FocusBorder).width(size)) {
            val shape = if (tile.round) CircleShape else RoundedCornerShape(6.dp)
            Box(contentAlignment = Alignment.Center) {
                when {
                    tile.arts.isNotEmpty() -> Collage(tile.arts, tile.title, size, shape = shape)
                    tile.key == LikedTile.key -> Box(modifier = Modifier.size(size).clip(shape).background(RoxyColors.surfaceHigh), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Favorite, contentDescription = null, tint = RoxyColors.accent, modifier = Modifier.size(size * 0.4f))
                    }
                    // (A suggestion keeps its own picture when its song arrives: the tile does not blink as it becomes the library's.)
                    else -> Cover(tile.art, tile.title, size, shape = shape, suggested = tile.card != null)
                }
                // The song that plays: said on its cover, where the eye already is.
                if (playing) Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).testTag("tile-plays"), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.GraphicEq, contentDescription = "Playing", tint = RoxyColors.accent, modifier = Modifier.size(26.dp))
                }
            }
            Text(tile.title, color = if (playing) RoxyColors.accent else RoxyColors.onBackground, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            Text(tile.line, color = RoxyColors.muted, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = if (tile.note == null) 6.dp else 0.dp))
            // A suggestion's note, as the shows' Discover has one under a card: why it is suggested, or how its get stands.
            if (tile.note != null) Text(tile.note, color = if (tile.noted) RoxyColors.accent else RoxyColors.muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 6.dp).testTag("tile-note"))
        }
    }
}

/** A song as a row of a list: its place or the mark of what plays, its name over its artist, its length. */
@Composable
fun TvSongRow(track: MusicTrack, place: Int, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    TvFocusable(onClick = onClick, modifier = modifier.fillMaxWidth().testTag("music-row"), focusedBackground = RoxyColors.accent, onLongClick = onLongClick) { focused ->
        val strong = when { focused -> OnAccent; playing -> RoxyColors.accent; else -> RoxyColors.onBackground }
        val soft = if (focused) OnAccent else RoxyColors.muted
        Row(modifier = Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.width(34.dp), contentAlignment = Alignment.CenterStart) {
                if (playing) Icon(Icons.Filled.GraphicEq, contentDescription = "Playing", tint = strong, modifier = Modifier.size(20.dp).testTag("row-plays"))
                else Text(place.toString(), color = soft, fontSize = 15.sp, maxLines = 1)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(track.title, color = strong, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = soft, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(clock(track.measuredMs ?: track.durationMs), color = soft, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** A round button with a picture on it. [on]: what it switches is on (shuffle, a heart). */
@Composable
fun TvRoundButton(icon: ImageVector, says: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false, size: Dp = 48.dp) {
    TvFocusable(onClick = onClick, modifier = modifier.semantics { contentDescription = says }, focusedBackground = RoxyColors.accent, background = RoxyColors.surfaceHigh, shape = CircleShape) { focused ->
        Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = when { focused -> OnAccent; on -> RoxyColors.accent; else -> Color.White }, modifier = Modifier.size(size * 0.5f))
        }
    }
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

@Composable
fun TvMusicLibrary(now: NowPlaying, hands: TvMusicHands) {
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val session by app.prefs.session.collectAsStateWithLifecycle()
    val owner = session.serverUrl + "\n" + session.profileId
    remember(owner) { ShelfCache.of(owner) }
    var selected by rememberSaveable { mutableStateOf("played") }
    var genres by remember(owner) { mutableStateOf(ShelfCache.genres.orEmpty()) }
    var shown by remember(owner) { mutableStateOf<Map<String, Shown<List<MusicTile>>>>(ShelfCache.tiles.mapValues { Shown.Ready(it.value.second) }) }
    fun read(key: String, again: Boolean = false) {
        val kept = ShelfCache.fresh(key, System.currentTimeMillis())
        if (kept != null && !again) { shown = shown + (key to Shown.Ready(kept)); return }
        // What was read before stays on screen while it is read again; a first read shows that it is one.
        if (shown[key] !is Shown.Ready) shown = shown + (key to Shown.Reading)
        scope.launch {
            val next = try {
                Shown.Ready(readShelf(key, app.api.music)).also { if (ShelfCache.owner == owner) ShelfCache.tiles[key] = System.currentTimeMillis() to it.data }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Shown.Failed(tv.roxy.tv.data.friendlyError(e, "the music"))
            }
            shown = shown + (key to afterRead(shown[key] ?: Shown.Reading, next))
        }
    }
    LaunchedEffect(owner) {
        if (ShelfCache.genres == null) runCatching { app.api.music.genres() }.onSuccess { if (ShelfCache.owner == owner) ShelfCache.genres = it; genres = it }
    }
    // The list is walked with the remote: a shelf only passed over on the way is not read.
    LaunchedEffect(selected, owner) {
        if (selected == SEARCH_SHELF || selected == DISCOVER_SHELF) return@LaunchedEffect
        if (shelfReadWaits(ShelfCache.fresh(selected, System.currentTimeMillis()) != null)) delay(SHELF_READ_AFTER_MS)
        read(selected)
    }
    tv.roxy.tv.ui.components.OnServerBack { if (selected == DISCOVER_SHELF) hands.discover?.store?.rows?.read() else if (selected != SEARCH_SHELF) read(selected, again = true) }
    // Discover: its rows are the app's own store's (read while the shelf is the one shown, and again every little while as long as
    // the server is still making them); the tiles go by the one store of gets, and by what was hidden here.
    val discover = hands.discover
    val suggested: Shown<List<MusicTile>>? = if (selected == DISCOVER_SHELF && discover != null) {
        val rows by discover.store.rows.state.collectAsStateWithLifecycle()
        val gets by discover.store.gets.now.collectAsStateWithLifecycle()
        val gone by discover.store.hidden.version.collectAsStateWithLifecycle()
        // (As any shelf: one only passed over on the way down the list is not read.)
        LaunchedEffect(discover) {
            if (shelfReadWaits(kept = rows.page != null)) delay(SHELF_READ_AFTER_MS)
            discover.store.rows.want()
        }
        remember(rows, gets, gone) { discoverShelf(rows, gets, discover.store.hidden::has) }
    } else null
    // The server has no music source any more: its shelf is gone from the list, and the page is not left on it.
    LaunchedEffect(discover == null) { selected = shelfShown(selected, discover != null) }
    // The search: asked a moment after the typing stops, and an answer to older words never replaces a newer one's.
    var words by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<Shown<List<MusicTile>>?>(null) }
    // The words as the server read them, when one was spelled wrong.
    var readAs by remember { mutableStateOf("") }
    LaunchedEffect(words) {
        val asked = words.trim()
        if (asked.isEmpty()) { found = null; readAs = ""; return@LaunchedEffect }
        delay(350)
        if (found !is Shown.Ready) found = Shown.Reading
        found = try {
            val answer = app.api.music.search(asked)
            readAs = answer.corrected
            Shown.Ready(foundTiles(answer))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Shown.Failed(tv.roxy.tv.data.friendlyError(e, "the music"))
        }
    }
    TvMusicLibraryBody(
        shelves(genres, discover != null), selected, suggested ?: shown[selected] ?: Shown.Reading, now, hands, onShelf = { selected = it },
        onRetry = { if (selected == DISCOVER_SHELF) discover?.store?.rows?.read() else read(selected, again = true) }, words = words, onWords = { words = it }, found = found, readAs = readAs,
    )
}

/** The shelf the page is on: the chosen one, but not Discover's on a server that has no music source (any more): then the first of the library's. */
fun shelfShown(selected: String, discover: Boolean): String = if (selected == DISCOVER_SHELF && !discover) "played" else selected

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
 * The page: at the left the ways of looking at the music (the search first, then what was
 * played and added, the songs, albums, artists and playlists, the genres), with the way to
 * what plays above them while a song is in the player; at the right what the chosen one holds.
 */
@Composable
internal fun TvMusicLibraryBody(
    all: List<Shelf>, selected: String, state: Shown<List<MusicTile>>, now: NowPlaying, hands: TvMusicHands, onShelf: (String) -> Unit, onRetry: () -> Unit,
    words: String = "", onWords: (String) -> Unit = {}, found: Shown<List<MusicTile>>? = null, /** The searched words as the server read them, "" when as typed. */ readAs: String = "",
) {
    val memory = rememberFocusMemory()
    RegisterPageEntry { memory.restore("shelf/$selected") }
    val shelfList = rememberLazyListState()
    val grid = rememberLazyGridState()
    val foundGrid = rememberLazyGridState()
    val lastTile = remember { arrayOf(memory.key?.takeIf { it.startsWith("tiles/") }) }
    val lastFound = remember { arrayOf(memory.key?.takeIf { it.startsWith("found/") && it != "found/field" }) }
    // Which shelf the grid shows: kept with the page, so the shelf come back to (from an album, from what plays) is where it was left.
    val gridShows = rememberSaveable { mutableStateOf<String?>(selected) }
    val toShelf = { memory.requester("shelf/$selected") }
    // Right from the list: into what the chosen shelf shows (the search's field, or a tile).
    val toPane = { if (selected == SEARCH_SHELF) memory.requester("found/field") else gridTarget(grid, lastTile[0], memory, "tiles") }
    Column(modifier = Modifier.fillMaxSize()) {
        PageTitle("Music")
        Row(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.width(ShelfStart + ShelfWidth).fillMaxHeight()) {
                // A song in the player: the way to it, over the list and not a row of it (a row
                // put in at the head of a list that is on screen comes in above what shows).
                // Choosing a song opens that page by itself; this is the way back to it.
                if (now.active) TvListRow(
                    label = "Now Playing", icon = Icons.Filled.GraphicEq, height = 56.dp, startPadding = 22.dp,
                    onClick = { hands.open(Route.MusicPlaying) },
                    modifier = Modifier.padding(start = ShelfStart).focusKey(memory, "shelf/playing").testTag("music-playing-row")
                        .focusProperties { right = toPane(); down = memory.requester("shelf/" + (shelfList.layoutInfo.visibleItemsInfo.firstOrNull()?.key ?: selected)) },
                )
                LazyColumn(state = shelfList, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = ShelfStart, bottom = 24.dp)) {
                    items(all.size, key = { all[it].key }) { n ->
                        val s = all[n]
                        TvListRow(
                            label = s.label, icon = s.icon, selected = s.key == selected, height = if (s.icon != null) 56.dp else 48.dp, startPadding = 22.dp,
                            onClick = { onShelf(s.key) }, onFocused = { onShelf(s.key) },
                            modifier = Modifier.focusKey(memory, "shelf/${s.key}").focusProperties { right = toPane(); if (n == 0 && now.active) up = memory.requester("shelf/playing") },
                        )
                    }
                }
            }
            if (selected == SEARCH_SHELF) Column(modifier = Modifier.fillMaxSize()) {
                TvTextField(
                    words, onWords, placeholder = "Search songs, albums, artists", imeAction = ImeAction.Search,
                    modifier = Modifier.padding(start = 20.dp + TvDims.FocusBorder, end = 60.dp, bottom = 14.dp).focusKey(memory, "found/field")
                        .focusProperties { left = toShelf(); down = gridTarget(foundGrid, lastFound[0], memory, "found") },
                )
                if (found is Shown.Ready && found.data.isNotEmpty()) tv.roxy.tv.ui.components.ReadAs(readAs, soft = TvSubtle, strong = RoxyColors.onBackground, modifier = Modifier.padding(start = 20.dp + TvDims.FocusBorder, bottom = 10.dp), fontSize = 16.sp)
                when (found) {
                    null -> PageMessage("Type a song's, an album's or an artist's name.")
                    Shown.Reading -> PageMessage("Searching\u2026")
                    is Shown.Failed -> PageMessage(found.message)
                    is Shown.Ready ->
                        if (found.data.isEmpty()) PageMessage("Nothing in your library for \u201c${words.trim()}\u201d.")
                        else TvTileGrid(found.data, now, hands, memory, key = "found", columns = TILE_COLUMNS, state = foundGrid, lastTile = lastFound, leftTarget = toShelf, upTarget = { memory.requester("found/field") })
                }
            } else when (state) {
                // (Discover, still being made by the server, says what it is doing.)
                Shown.Reading -> PageMessage(if (selected == DISCOVER_SHELF) "Looking for songs you do not have yet\u2026" else "Reading\u2026", modifier = Modifier.testTag("music-reading"))
                is Shown.Failed -> tv.roxy.tv.ui.components.TvPageError(state.message, onRetry = onRetry)
                // (With no tiles the grid says so itself: the last tile may go with the focus on it, which it hands on first.)
                is Shown.Ready -> TvTileGrid(state.data, now, hands, memory, key = "tiles", columns = TILE_COLUMNS, state = grid, lastTile = lastTile, shows = gridShows, showing = selected, leftTarget = toShelf, empty = emptyShelfSays(selected))
            }
        }
    }
}

/** What an empty shelf says. */
fun emptyShelfSays(key: String): String = when {
    key == DISCOVER_SHELF -> "Nothing to suggest yet. Suggestions are made from what you listen to."
    key == "played" -> "Nothing was played yet."
    key == "most" -> "Nothing was played yet."
    key == "playlists" -> "No playlists yet."
    else -> "Nothing here yet."
}

/** Where focus goes when it enters a grid of tiles from outside: the tile it was last on while that is on screen, else the first one showing. */
private fun gridTarget(grid: LazyGridState, last: String?, memory: FocusMemory, key: String): FocusRequester {
    val onScreen = grid.layoutInfo.visibleItemsInfo.map { "$key/${it.key}" }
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

/** [shows] and [showing]: what the grid showed last and what it shows now, for a grid that shows one of several things (the shelves). */
@Composable
private fun TvTileGrid(
    tiles: List<MusicTile>, now: NowPlaying, hands: TvMusicHands, memory: FocusMemory, key: String, columns: Int,
    state: LazyGridState, lastTile: Array<String?>, shows: MutableState<String?>? = null, showing: String? = null, start: Dp = 20.dp,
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
    var shown by remember { mutableStateOf(tiles) }
    val focused = remember { arrayOfNulls<String>(1) }
    // Another grid of tiles (another shelf, another search) comes in a few tiles a frame: composed in the one frame
    // the shelf changed in, it took that frame 50-111 ms on the TV (4-8 ms a tile), and the page was 14% janky while
    // the remote walked the shelves (six-area audit, tv-jank.md). A grid that only changes (a suggestion that goes, a
    // get's state) is drawn whole at once.
    // (One come back to is there whole down to the tile it was left on, or the remote found no tile there and went to the
    // list at the side; and scrolled down, all of it: a grid of two tiles has nowhere to be scrolled to, and began anew.)
    var filled by remember { mutableIntStateOf(if (state.firstVisibleItemIndex > 0) tiles.size else maxOf(TILES_A_FRAME, tiles.indexOfFirst { "$key/${it.key}" == memory.key } + 1)) }
    LaunchedEffect(tiles) {
        if (shown === tiles) return@LaunchedEffect
        val going = focused[0]
        if (going != null && tiles.none { it.key == going }) {
            val next = tileAfter(shown, tiles, going)
            // The tile in its place; with none left (or that one not on screen), the list the grid was entered from.
            if (next == null || !memory.tryFocus("$key/${next.key}")) runCatching { leftTarget?.invoke()?.requestFocus() }
        }
        if (anotherGrid(shown, tiles, columns)) filled = TILES_A_FRAME
        shown = tiles
    }
    LaunchedEffect(shown, filled < shown.size) {
        while (filled < shown.size) {
            withFrameNanos { }
            // Once the screen is full, the rest are only places in the list: all of them at once.
            filled = if (state.layoutInfo.visibleItemsInfo.size < filled) shown.size else filled + TILES_A_FRAME
        }
    }
    if (shown.isEmpty() && empty != null) {
        PageMessage(empty)
        return
    }
    val pages = tv.roxy.tv.ui.pages()
    val plays = now.track?.id
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns), state = state,
        contentPadding = PaddingValues(start = start, end = 40.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxSize().testTag("music-tiles"),
    ) {
        itemsIndexed(if (filled >= shown.size) shown else shown.subList(0, filled), key = { _, t -> t.key }) { i, tile ->
            TvMusicTile(
                tile, playing = tile.track != null && tile.track.id == plays,
                onClick = { pressTile(shown, tile, now, hands) }, onLongClick = if (tile.track != null || tile.card != null) ({ holdTile(tile, hands) }) else null,
                modifier = Modifier.focusKey(memory, "$key/${tile.key}")
                    .onFocusChanged {
                        if (it.isFocused) { lastTile[0] = "$key/${tile.key}"; focused[0] = tile.key; pages?.ahead?.rest(pages.at(tile.open)) } else if (focused[0] == tile.key) focused[0] = null
                    }
                    .then(if (leftTarget != null && i % columns == 0) Modifier.focusProperties { left = leftTarget() } else Modifier)
                    .then(if (upTarget != null && i < columns) Modifier.focusProperties { up = upTarget() } else Modifier),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------
// One thing made of songs

/** A heart that can be pressed: what it is on, and what the server said of it when it was read. */
class HeartOf(val kind: String, val id: String, val loaded: Boolean)

/** An album, an artist, a playlist, the liked songs, a genre: what its page shows. */
class TvSongs(
    val title: String, val line: String, val tracks: List<MusicTrack>,
    val art: String? = null, val arts: List<String> = emptyList(), val round: Boolean = false,
    /** What it is, when it is one thing a queue can be said to come from. */
    val from: PlayedFrom? = null,
    val heart: HeartOf? = null,
)

private fun says(vararg parts: String?): String = parts.filter { !it.isNullOrEmpty() }.joinToString("  ·  ")
private fun lengthOf(tracks: List<MusicTrack>): String = clock(tracks.sumOf { it.measuredMs ?: it.durationMs })

private fun songsOf(d: AlbumDetail) = TvSongs(
    d.album.title, says(d.album.artist, d.album.year?.toString(), plural(d.tracks.size, "song"), lengthOf(d.tracks)), d.tracks,
    art = d.album.art, from = PlayedFrom.album(d.album.id), heart = HeartOf("album", d.album.id, d.album.favorite),
)

/** Reads what [route] names. Null: a route that is no thing made of songs. */
suspend fun readSongs(route: Route, music: MusicBrowse): TvSongs? = when (route) {
    is Route.MusicAlbum -> songsOf(music.album(route.id))
    is Route.MusicArtist -> music.artist(route.id).let { d ->
        TvSongs(d.artist.name, says(plural(d.tracks.size, "song"), lengthOf(d.tracks)), d.tracks, art = d.artist.art, round = true, from = PlayedFrom.artist(d.artist.id), heart = HeartOf("artist", d.artist.id, d.artist.favorite))
    }
    is Route.MusicPlaylist -> music.playlist(route.id).let { d ->
        TvSongs(d.playlist.name, says(plural(d.tracks.size, "song"), lengthOf(d.tracks)), d.tracks, arts = d.playlist.art, from = PlayedFrom.playlist(d.playlist.id))
    }
    Route.MusicLiked -> music.allTracks(TracksQuery(favorite = true, sort = "favorited")).let { TvSongs("Liked Songs", says(plural(it.size, "song"), lengthOf(it)), it) }
    is Route.MusicGenre -> music.allTracks(TracksQuery(genre = route.name, sort = "artist")).let { TvSongs(route.name, says(plural(it.size, "song"), lengthOf(it)), it) }
    else -> null
}

@Composable
fun TvMusicSongs(route: Route, now: NowPlaying, hands: TvMusicHands) {
    val app = RoxyApp.get(LocalContext.current)
    val session by app.prefs.session.collectAsStateWithLifecycle()
    val owner = session.serverUrl + "\n" + session.profileId
    remember(owner) { ShelfCache.of(owner) }
    // Come back to (from what plays, which a song chosen here opened): the page as it was
    // read, at once, with the row it was left on; it is read again behind that.
    // (An album the remote rested on before it was opened has been read by then: Pages.)
    var state by remember(route, owner) { mutableStateOf<Shown<TvSongs>>((ShelfCache.pages[route] ?: (route as? Route.MusicAlbum)?.let { app.pages.rememberedAlbum(it.id) }?.let(::songsOf))?.let { Shown.Ready(it) } ?: Shown.Reading) }
    var asked by remember(route) { mutableStateOf(0) }
    LaunchedEffect(route, asked, owner) {
        val next = try {
            val read = if (route is Route.MusicAlbum) app.pages.ahead.read(app.pages.album(route.id), first = asked == 0)?.let(::songsOf) else readSongs(route, app.api.music)
            read?.let { Shown.Ready(it) } ?: Shown.Failed("This page is not there.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Shown.Failed(tv.roxy.tv.data.friendlyError(e, "the music"))
        }
        if (next is Shown.Ready && ShelfCache.owner == owner) ShelfCache.keep(route, next.data)
        state = afterRead(state, next)
    }
    tv.roxy.tv.ui.components.OnServerBack { if (state is Shown.Failed) asked++ }
    when (val s = state) {
        Shown.Reading -> PageMessage("Reading…", modifier = Modifier.padding(top = 60.dp))
        is Shown.Failed -> tv.roxy.tv.ui.components.TvPageError(s.message, onRetry = { state = Shown.Reading; asked++ })
        is Shown.Ready -> {
            if (route is Route.MusicAlbum) {
                val cover = tv.roxy.tv.ui.phone.music.artAddress(s.data.art, tv.roxy.tv.ui.components.widthPx(AlbumCoverSize))
                remember(cover) { tv.roxy.tv.ui.PageClock.cover(cover) }
                tv.roxy.tv.ui.PageMarks(route.id, "songs" to true)
            }
            TvMusicSongsBody(s.data, now, hands)
        }
    }
}

/** Where focus goes when it enters a list of songs from its side: the row it was last on while that shows, else the song that plays, else the first row showing. */
private fun rowTarget(list: LazyListState, last: Int, marked: Int): Int {
    val onScreen = list.layoutInfo.visibleItemsInfo.map { it.index }
    return when {
        last in onScreen -> last
        marked in onScreen -> marked
        else -> onScreen.firstOrNull() ?: 0
    }
}

@Composable
fun TvMusicSongsBody(songs: TvSongs, now: NowPlaying, hands: TvMusicHands) {
    val memory = rememberFocusMemory()
    val list = rememberLazyListState()
    val lastRow = remember { IntArray(1) { -1 } }
    val marked = markedRow(songs.tracks, now, songs.from)
    val pauses = songs.from != null && now.from == songs.from && (now.playing || now.loading)
    // The page's first focus is its Play; coming back to it (from what plays), the row or button it was left on.
    LaunchedEffect(Unit) { retryEachFrame("music: a page of songs") { memory.restore("play") } }
    val toList = { memory.requester("row/" + rowTarget(list, lastRow[0], marked)) }
    Row(modifier = Modifier.fillMaxSize().padding(top = 44.dp)) {
        Column(modifier = Modifier.width(360.dp).fillMaxHeight().padding(start = 64.dp, end = 28.dp)) {
            val shape = if (songs.round) CircleShape else RoundedCornerShape(8.dp)
            if (songs.arts.isNotEmpty()) Collage(songs.arts, songs.title, AlbumCoverSize, shape = shape) else Cover(songs.art, songs.title, AlbumCoverSize, shape = shape)
            Text(songs.title, color = RoxyColors.onBackground, fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp))
            Text(songs.line, color = RoxyColors.muted, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
            if (songs.tracks.isNotEmpty()) {
                TvButton(
                    if (pauses) "Pause" else "Play", play = !pauses,
                    onClick = { if (pauses) hands.player.toggle() else hands.player.play(songs.tracks, 0, songs.from) },
                    modifier = Modifier.focusKey(memory, "play").focusProperties { right = toList(); up = FocusRequester.Cancel }.testTag("songs-play"),
                )
                Spacer(Modifier.height(10.dp))
                TvButton("Shuffle", onClick = { hands.player.shuffle(songs.tracks, songs.from) }, modifier = Modifier.focusKey(memory, "shuffle").focusProperties { right = toList() }.testTag("songs-shuffle"))
            }
            val heart = songs.heart
            if (heart != null && hands.hearts != null) {
                val version by hands.hearts.version.collectAsStateWithLifecycle()
                val on = remember(version, heart) { hands.hearts.isOn(heart.kind, heart.id, heart.loaded) }
                Spacer(Modifier.height(10.dp))
                TvButton(if (on) "Liked" else "Like", onClick = { hands.hearts.toggle(heart.kind, heart.id, heart.loaded) }, modifier = Modifier.focusKey(memory, "heart").focusProperties { right = toList() }.testTag("songs-heart"))
            }
        }
        if (songs.tracks.isEmpty()) PageMessage("No songs here yet.")
        else LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("songs-list"), contentPadding = PaddingValues(end = 48.dp, bottom = 32.dp)) {
            itemsIndexed(songs.tracks, key = { i, t -> t.entryId?.let { "e$it" } ?: "$i:${t.id}" }) { i, track ->
                TvSongRow(
                    track, place = i + 1, playing = i == marked,
                    onClick = { hands.player.press(songs.tracks, i, marked, songs.from) },
                    onLongClick = { hands.menus?.let { hands.sheet.show(it.song(track)) } },
                    modifier = Modifier.focusKey(memory, "row/$i").onFocusChanged { if (it.isFocused) lastRow[0] = i }.focusProperties { left = memory.requester("play") },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// What plays

/** How far a press of the two "ten seconds" buttons moves. */
const val TV_SEEK_STEP_MS = 10_000L

/** Where a ten-second step from [position] lands in a song of [duration] ms (0: not known). */
fun steppedTo(position: Long, duration: Long, forward: Boolean): Long {
    val to = position + if (forward) TV_SEEK_STEP_MS else -TV_SEEK_STEP_MS
    return if (duration > 0) to.coerceIn(0, duration) else to.coerceAtLeast(0)
}

@Composable
fun TvNowPlaying(now: NowPlaying, queue: PlayQueue, note: String?, hands: TvMusicHands, lyrics: suspend (id: String) -> Lyrics) {
    val latestQueue by androidx.compose.runtime.rememberUpdatedState(queue)
    val track = now.track
    if (track == null) { PageMessage("Nothing is playing.", modifier = Modifier.padding(top = 60.dp)); return }
    val memory = rememberFocusMemory()
    val list = rememberLazyListState()
    val lastRow = remember { IntArray(1) { -1 } }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    // Where the song is, read only by what shows it (Following: the time, the line, the lyrics): a look
    // twice a second composed this whole page again, 146 scopes a look with its queue (MusicTickTest).
    val position = remember(track.id) { mutableLongStateOf(hands.player.position()) }
    var duration by remember(track.id) { mutableLongStateOf(track.measuredMs ?: track.durationMs) }
    // Looked at while the page is on screen (a delay goes on with the app in the background; six-area audit L8).
    tv.roxy.tv.ui.phone.music.LaunchedWhileStarted(track.id) {
        while (true) {
            position.longValue = hands.player.position()
            hands.player.duration().takeIf { it > 0 }?.let { duration = it }
            delay(500)
        }
    }
    LaunchedEffect(Unit) { retryEachFrame("music: what plays") { memory.restore("toggle") } }
    // The queue follows the song while the hand is not in it.
    LaunchedEffect(now.index, showLyrics) { if (!showLyrics && !listHasFocus && now.index >= 0) list.animateScrollToItem((now.index - 1).coerceAtLeast(0)) }
    val toList = { memory.requester("queue/" + rowTarget(list, lastRow[0], now.index)) }
    Row(modifier = Modifier.fillMaxSize().padding(top = 40.dp).testTag("music-now")) {
        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 56.dp, end = 24.dp)) {
            Cover(track.art, track.title, 230.dp, shape = RoundedCornerShape(10.dp))
            Text(track.title, color = RoxyColors.onBackground, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp))
            Text(says(track.artist, track.album), color = TvSubtle, fontSize = 17.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            // What the player has to say of itself (the server is away, a song was passed over).
            Text(note.orEmpty(), color = RoxyColors.accent, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).height(18.dp))
            Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                tv.roxy.tv.ui.Following({ clock(position.longValue) }) { time -> Text(time, color = RoxyColors.muted, fontSize = 13.sp, modifier = Modifier.width(44.dp).testTag("now-position")) }
                Box(modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.14f))) {
                    tv.roxy.tv.ui.Following({ if (duration > 0) (position.longValue.toFloat() / duration).coerceIn(0f, 1f) else 0f }) { done ->
                        Box(modifier = Modifier.fillMaxWidth(done).fillMaxHeight().background(RoxyColors.accent))
                    }
                }
                Text(clock(duration), color = RoxyColors.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
            }
            Row(modifier = Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val p = hands.player
                TvRoundButton(Icons.Filled.Shuffle, if (now.shuffled) "Shuffle is on" else "Shuffle", { p.setShuffle(!now.shuffled) }, on = now.shuffled, modifier = Modifier.focusKey(memory, "shuffle").focusProperties { left = FocusRequester.Cancel })
                TvRoundButton(Icons.Filled.SkipPrevious, "Previous", p.previous, modifier = Modifier.focusKey(memory, "previous"))
                TvRoundButton(Icons.Filled.Replay10, "Back ten seconds", { p.seekTo(steppedTo(p.position(), p.duration(), forward = false)) }, modifier = Modifier.focusKey(memory, "back10"))
                TvRoundButton(if (now.playing || now.loading) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing || now.loading) "Pause" else "Play", p.toggle, size = 58.dp, modifier = Modifier.focusKey(memory, "toggle"))
                TvRoundButton(Icons.Filled.Forward10, "Forward ten seconds", { p.seekTo(steppedTo(p.position(), p.duration(), forward = true)) }, modifier = Modifier.focusKey(memory, "forward10"))
                TvRoundButton(Icons.Filled.SkipNext, "Next", p.next, modifier = Modifier.focusKey(memory, "next"))
                TvRoundButton(if (now.repeat == Repeat.One) Icons.Filled.RepeatOne else Icons.Filled.Repeat, repeatSays(now.repeat), p.cycleRepeat, on = now.repeat != Repeat.Off, modifier = Modifier.focusKey(memory, "repeat"))
                if (hands.hearts != null) {
                    val version by hands.hearts.version.collectAsStateWithLifecycle()
                    val on = remember(version, track.id, track.favorite) { hands.hearts.isOn("track", track.id, track.favorite) }
                    TvRoundButton(if (on) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (on) "Liked" else "Like", { hands.hearts.toggle("track", track.id, track.favorite) }, on = on, modifier = Modifier.focusKey(memory, "heart"))
                }
                TvRoundButton(Icons.Filled.Lyrics, if (showLyrics) "Show the queue" else "Show the lyrics", { showLyrics = !showLyrics }, on = showLyrics, modifier = Modifier.focusKey(memory, "lyrics").focusProperties { if (!showLyrics) right = toList() })
            }
        }
        Column(modifier = Modifier.width(390.dp).fillMaxHeight().padding(end = 40.dp)) {
            Text(if (showLyrics) "LYRICS" else "QUEUE  ·  " + queueSays(queue).uppercase(), color = RoxyColors.muted, fontSize = 14.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 14.dp, bottom = 10.dp))
            if (showLyrics) tv.roxy.tv.ui.Following({ position.longValue }) { at -> TvLyrics(track, at, lyrics) }
            else LazyColumn(state = list, modifier = Modifier.fillMaxSize().onFocusChanged { listHasFocus = it.hasFocus }.testTag("now-queue"), contentPadding = PaddingValues(bottom = 32.dp)) {
                itemsIndexed(queue.entries, key = { _, e -> e.key }) { i, e ->
                    TvSongRow(
                        e.track, place = i + 1, playing = i == now.index,
                        // By the entry, in the queue as it is when it is pressed or chosen (as the phone's queue does): a
                        // menu left open while the queue changed went by the queue it was drawn with and acted on another song.
                        // The song that plays: back to the player's buttons, on Play/Pause (as the phone's queue goes back to its player); another: it plays.
                        onClick = { latestQueue.let { q -> q.entries.indexOfFirst { it.key == e.key }.takeIf { it >= 0 }?.let { at -> if (at == q.index) runCatching { memory.requester("toggle").requestFocus() } else hands.player.jump(at) } } },
                        onLongClick = { hands.menus?.let { m -> hands.sheet.show(m.song(e.track, extra = queueEntries(e.key, { latestQueue }, hands.player))) } },
                        modifier = Modifier.focusKey(memory, "queue/$i").onFocusChanged { if (it.isFocused) lastRow[0] = i }.focusProperties { left = memory.requester("lyrics") },
                    )
                }
            }
        }
    }
}

/** The song's words beside what plays: the line being sung lit and kept in the middle. Nothing here takes the remote. */
@Composable
private fun TvLyrics(track: MusicTrack, position: Long, read: suspend (id: String) -> Lyrics) {
    var state by remember(track.id) { mutableStateOf<Shown<Lyrics>>(if (track.lyrics == null) Shown.Failed("") else Shown.Reading) }
    LaunchedEffect(track.id) {
        if (track.lyrics == null) return@LaunchedEffect
        state = try {
            Shown.Ready(read(track.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Shown.Failed("The lyrics could not be read.")
        }
    }
    when (val s = state) {
        Shown.Reading -> PageMessage("Reading…")
        is Shown.Failed -> Text(s.message.ifEmpty { "No lyrics for this song." }, color = RoxyColors.muted, fontSize = 16.sp, modifier = Modifier.padding(start = 14.dp))
        is Shown.Ready -> {
            val lines = s.data.lines
            if (lines.isEmpty()) { Text("No lyrics for this song.", color = RoxyColors.muted, fontSize = 16.sp, modifier = Modifier.padding(start = 14.dp)); return }
            val lit = litLine(s.data, position)
            val list = rememberLazyListState()
            LaunchedEffect(lit) { if (lit >= 0) list.animateScrollToItem((lit - 3).coerceAtLeast(0)) }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("now-lyrics"), contentPadding = PaddingValues(start = 14.dp, bottom = 200.dp), userScrollEnabled = false) {
                itemsIndexed(lines) { i, line ->
                    Text(
                        line.text.ifEmpty { "♪" }, color = if (i == lit || !s.data.synced) RoxyColors.onBackground else RoxyColors.muted,
                        fontSize = if (i == lit) 21.sp else 17.sp, lineHeight = if (i == lit) 27.sp else 23.sp, fontWeight = if (i == lit) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.padding(vertical = 5.dp),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// The menus, as a remote takes them

/** A menu of the music's (a song's, a playlist to add to): the phone's entries, in the TV's window. */
@Composable
fun TvMusicMenu(host: SheetHost) {
    val ask = host.ask ?: return
    Dialog(onDismissRequest = host::close) { TvMusicMenuBody(ask, onPick = { e -> host.close(); e.onSelect() }) }
}

@Composable
fun TvMusicMenuBody(ask: SheetAsk, onPick: (SheetEntry) -> Unit, now: () -> Long = System::currentTimeMillis) {
    val first = remember(ask) { FocusRequester() }
    val shownAt = remember(ask) { now() }
    LaunchedEffect(ask) { retryEachFrame("music: a menu") { runCatching { first.requestFocus() }.getOrDefault(false) } }
    Column(modifier = Modifier.width(520.dp).background(RoxyColors.surfaceHigh).padding(vertical = 18.dp).testTag("music-menu")) {
        Text(ask.title, color = RoxyColors.onBackground, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp))
        if (!ask.subtitle.isNullOrEmpty()) Text(ask.subtitle, color = TvSubtle, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp))
        LazyColumn(modifier = Modifier.padding(top = 12.dp).height((ask.entries.size.coerceAtMost(7) * 50).dp)) {
            itemsIndexed(ask.entries) { i, e ->
                TvListRow(
                    label = e.label, icon = e.icon, selected = true, trailing = e.detail,
                    // The second press of something asked twice is not taken in the moment the question came up.
                    onClick = { if (pressCounts(e.second, now() - shownAt)) onPick(e) },
                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                )
            }
        }
    }
}

/** A name asked for (a new playlist's, another for one): a field and two buttons. */
@Composable
fun TvMusicName(host: NameHost, scope: CoroutineScope) {
    val ask = host.ask ?: return
    Dialog(onDismissRequest = host::close) { TvMusicNameBody(ask, scope, onDone = { if (host.ask === ask) host.close() }, onCancel = host::close) }
}

@Composable
fun TvMusicNameBody(ask: NameAsk, scope: CoroutineScope, onDone: () -> Unit, onCancel: () -> Unit) {
    var typed by remember(ask) { mutableStateOf(ask.initial) }
    var refused by remember(ask) { mutableStateOf<String?>(null) }
    var busy by remember(ask) { mutableStateOf(false) }
    val name = nameToSend(typed)
    val send = {
        if (name != null && !busy) {
            busy = true
            refused = null
            scope.launch {
                try {
                    ask.submit(name)
                    onDone()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    refused = e.message?.takeIf { it.isNotBlank() } ?: "That did not work."
                } finally {
                    busy = false
                }
            }
        }
    }
    Column(modifier = Modifier.width(520.dp).background(RoxyColors.surfaceHigh).padding(24.dp).testTag("music-name")) {
        Text(ask.title, color = RoxyColors.onBackground, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TvTextField(typed, { typed = it }, placeholder = "Name", imeAction = ImeAction.Done, onDone = { send() }, editRequest = 1, modifier = Modifier.padding(top = 14.dp))
        Text(refused.orEmpty(), color = RoxyColors.accent, fontSize = 14.sp, maxLines = 2, modifier = Modifier.padding(top = 6.dp).height(20.dp))
        Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton(ask.action, onClick = { send() }, modifier = Modifier.testTag("name-send"))
            TvButton("Cancel", onClick = onCancel)
        }
    }
}

/** What the music says in passing ("Playing next"), at the foot of the screen for a moment. */
@Composable
fun TvMusicToast(host: ToastHost, modifier: Modifier = Modifier) {
    val said = host.said ?: return
    LaunchedEffect(said.first) { delay(TOAST_SHOWN_MS); host.gone(said.first) }
    Box(modifier = modifier.padding(bottom = 36.dp).clip(RoundedCornerShape(12.dp)).background(RoxyColors.surfaceHigh).border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp)).padding(horizontal = 22.dp, vertical = 12.dp).testTag("music-toast")) {
        // Two lines: a save that did not take says what and why, and the why may carry the server's reference.
        Text(said.second, color = RoxyColors.onBackground, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
    }
}
