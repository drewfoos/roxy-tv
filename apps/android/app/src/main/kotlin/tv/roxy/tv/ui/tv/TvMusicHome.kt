package tv.roxy.tv.ui.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.music.Gets
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.music.DISCOVER_HOME_ROW
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicHomeData
import tv.roxy.tv.ui.phone.music.MusicIcons
import tv.roxy.tv.ui.phone.music.CoversAhead
import tv.roxy.tv.ui.phone.music.ago
import tv.roxy.tv.ui.phone.music.discoverRowIcon
import tv.roxy.tv.ui.phone.music.mixOf
import tv.roxy.tv.ui.phone.music.onScreen
import tv.roxy.tv.ui.phone.music.shownRows
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * The music's Home on the TV: the phone's (ui/phone/music/MusicHome.kt), its sections in
 * the same order, each a sideways row of cards under its head. What the row the remote is
 * on shows is always whole: the page moves by rows.
 */

/** A row of Home: its head, and its cards, all drawn in one form. */
class MusicRow(val key: String, val title: String, val icon: ImageVector?, val form: TileForm, val tiles: List<MusicTile>)

/** How many mixes Home offers, how many songs last heard and played most (the phone's figures, with more of what was heard: a TV's row holds more). */
private const val MIXES = 6
private const val HEARD = 12
private const val MOST = 10

/**
 * Home's rows, in the phone's order; one with nothing in it is not there. [suggestions]:
 * Discover's rows. [mixes]: whether a mix can be played (there are menus to make it with).
 */
internal fun homeRows(
    d: MusicHomeData, suggestions: List<MusicRow> = emptyList(), mixes: Boolean = true,
    nowMs: Long = System.currentTimeMillis(), today: LocalDate = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate(),
): List<MusicRow> = buildList {
    if (mixes) add(MusicRow("mixes", "Mixes", Icons.Outlined.AutoAwesome, TileForm.Mix, d.topArtists.take(MIXES).map { a -> MusicTile("mix:" + a.id, a.name + " mix", "Songs like theirs", a.art, radio = mixOf(a.id, today)) }))
    // A song played three times in a row is one card.
    add(MusicRow("quick", "Jump back in", Icons.Outlined.History, TileForm.Song, d.home.recentlyPlayed.distinctBy { it.id }.take(HEARD).map { songTile(it).copy(mark = ago(it.lastPlayedAt, nowMs)) }))
    add(MusicRow("most", "Most played", Icons.AutoMirrored.Outlined.TrendingUp, TileForm.Song, d.home.mostPlayed.take(MOST).mapIndexed { i, t -> songTile(t).copy(mark = (i + 1).toString()) }))
    add(MusicRow("added", "Recently added", Icons.Outlined.LibraryAdd, TileForm.Cover, d.home.recentlyAdded.mapNotNull { e -> e.album?.let(::albumTile) ?: e.track?.let(::songTile) }))
    addAll(suggestions)
    add(MusicRow("explore", "Explore your albums", Icons.Outlined.Album, TileForm.Cover, d.explore.map(::albumTile)))
    add(MusicRow("artists", "Top artists", Icons.Outlined.Person, TileForm.Round, d.topArtists.map(::artistTile)))
    add(MusicRow("playlists", "Your playlists", MusicIcons.Playlists, TileForm.Cover, d.playlists.map(::playlistTile)))
}.map { r -> MusicRow(r.key, r.title, r.icon, r.form, r.tiles.distinctBy { it.key }) }.filter { it.tiles.isNotEmpty() }

/** Discover's rows as Home shows them: a few songs of each, as their gets stand now, without what was hidden. (Albums and artists have no page on the TV.) */
internal fun discoverRows(page: DiscoverPage, gets: Gets.Now, hidden: (DiscoverCard) -> Boolean, nowMs: Long = System.currentTimeMillis()): List<MusicRow> =
    shownRows(page.rows) { cards -> cards.filter { it.kind == "song" && !hidden(it) } }
        .map { r -> MusicRow("discover:" + r.key, r.title, discoverRowIcon(r.key), TileForm.Cover, r.items.take(DISCOVER_HOME_ROW).map { tileNow(suggestionTile(it), gets, nowMs) }) }

/** How wide a row's cards are. */
internal fun cardWidth(form: TileForm): Dp = when (form) {
    TileForm.Mix -> 168.dp
    TileForm.Round -> 124.dp
    TileForm.Song -> 136.dp
    else -> 148.dp
}

/** How high a row of cards is before its cards are there: its place is held, so nothing under it moves as they come. */
private fun rowHeight(row: MusicRow): Dp = cardWidth(row.form) + (if (row.form == TileForm.Mix) 47.dp else 43.dp) + (if (row.tiles.any { it.note != null }) 19.dp else 0.dp)

/** About how many cards of a row the screen has room for. */
internal const val CARDS_ACROSS = 6

/** Where the remote is, and was, on Home: kept beside the page, so another shelf looked at in between changes nothing. */
internal class HomePlace(val list: LazyListState, private val memory: FocusMemory) {
    /** The card each row was last left on. */
    val lastInRow = HashMap<String, String>()
    /** The cards there are right now (a lazy list drops what scrolled away): only at one of these can the focus be sent. */
    val composed = HashSet<String>()
    /** The row the remote is on, or was last. */
    val row = mutableStateOf<String?>(null)
    /** The card that has the focus. */
    var focused: Pair<String, String>? = null
    var rows: List<MusicRow> = emptyList()

    fun into(i: Int): String? = rows.getOrNull(i)?.let { r -> lastInRow[r.key]?.takeIf { it in composed } ?: r.tiles.asSequence().map { cardKey(r, it) }.firstOrNull { it in composed } }

    /** Where the remote goes when it comes in from the side: to the card it left, else to the row it left, else to the first row showing. */
    fun target(): String? {
        val at = rows.indexOfFirst { it.key == row.value }
        return into(at) ?: into(list.firstVisibleItemIndex) ?: into(list.firstVisibleItemIndex + 1)
    }

    fun requester(key: String?): FocusRequester = key?.let(memory::requester) ?: FocusRequester.Cancel
}

internal fun cardKey(row: MusicRow, tile: MusicTile): String = "home/" + row.key + "/" + tile.key

@Composable
internal fun rememberHomePlace(memory: FocusMemory): HomePlace {
    val list = rememberLazyListState()
    return remember(list, memory) { HomePlace(list, memory) }
}

/** Home's rows. [toShelf]: where Left goes from a row's first card. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvMusicHomeRows(rows: List<MusicRow>, now: NowPlaying, hands: TvMusicHands, memory: FocusMemory, place: HomePlace, toShelf: () -> FocusRequester) {
    // As the grid (TvTileGrid): what is drawn follows what there is to draw a frame behind, so a card that goes while the
    // remote is on it (Home is read again behind itself; a suggestion is put away) hands the focus on first.
    var shown by remember { mutableStateOf(rows) }
    LaunchedEffect(rows) {
        if (shown === rows) return@LaunchedEffect
        place.focused?.let { (row, card) ->
            val now = rows.firstOrNull { it.key == row }
            if (now == null || now.tiles.none { it.key == card }) {
                val next = now?.let { n -> tileAfter(shown.firstOrNull { it.key == row }?.tiles.orEmpty(), n.tiles, card)?.let { cardKey(n, it) } }
                if (next == null || !memory.tryFocus(next)) runCatching { toShelf().requestFocus() }
            }
        }
        shown = rows
    }
    place.rows = shown
    // The cards come in a few a frame, as the grid's tiles do; come back to, all of them at once, for the focus to find its card.
    var filled by remember { mutableIntStateOf(if (memory.key?.startsWith("home/") == true) Int.MAX_VALUE else TILES_A_FRAME) }
    LaunchedEffect(Unit) {
        while (filled < shown.take(3).sumOf { it.tiles.size.coerceAtMost(CARDS_ACROSS) }) {
            withFrameNanos { }
            filled += TILES_A_FRAME
        }
        filled = Int.MAX_VALUE
    }
    // The row the remote is on goes to the top; the one above looks in under the page's edge, so that Up has a card to go to.
    LaunchedEffect(place) {
        snapshotFlow { place.row.value }.collectLatest { key ->
            val i = place.rows.indexOfFirst { it.key == key }
            if (i >= 0) place.list.animateScrollToItem(i)
        }
    }
    val nowThen by rememberUpdatedState(now)
    val plays = now.track?.id
    // The covers of the rows below: Down shows a whole row at once.
    CoversAhead(shown, shown.size, reach = 2, shows = { place.list.onScreen }) { r -> shown.getOrNull(r)?.let { row -> row.tiles.take(CARDS_ACROSS).flatMap { tileCovers(it, row.form, cardWidth(row.form)) } }.orEmpty() }
    val pages = tv.roxy.tv.ui.pages()
    val look = LocalMusicLook.current
    val top = topOf(look)
    val rowSpec = LocalBringIntoViewSpec.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides NoBringIntoView) {
        LazyColumn(
            state = place.list, contentPadding = PaddingValues(top = TvMusicDims.FirstLine - 17.dp, bottom = 24.dp),
            modifier = Modifier.fillMaxSize().testTag("music-home").drawWithContent {
                drawContent()
                // What looks in at the top fades under the page's edge.
                if (place.list.canScrollBackward) drawRect(Brush.verticalGradient(0f to top, 0.4f to top.copy(alpha = 0.85f), 1f to top.copy(alpha = 0f), endY = 34.dp.toPx()), size = Size(size.width, 34.dp.toPx()))
            },
        ) {
            itemsIndexed(shown, key = { _, r -> r.key }, contentType = { _, r -> r.form }) { ri, row ->
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp).testTag("home-" + row.key)) {
                    TvMusicHead(row.title, row.icon, modifier = Modifier.padding(start = 4.dp, bottom = TvMusicDims.UnderHead))
                    val may = filled - shown.take(ri).sumOf { it.tiles.size.coerceAtMost(CARDS_ACROSS) }
                    val tiles = if (may >= CARDS_ACROSS || may >= row.tiles.size) row.tiles else row.tiles.take(may.coerceAtLeast(0))
                    val state = rememberLazyListState()
                    tv.roxy.tv.ui.phone.KeepsItsStart(state, row.tiles.map { it.key })
                    CoversAhead(row.tiles, tiles.size, reach = CARDS_ACROSS, shows = { state.onScreen }) { i -> row.tiles.getOrNull(i)?.let { tileCovers(it, row.form, cardWidth(row.form)) }.orEmpty() }
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        LazyRow(state = state, modifier = Modifier.fillMaxWidth().heightIn(min = rowHeight(row)), contentPadding = PaddingValues(end = TvMusicDims.PaneEnd), horizontalArrangement = Arrangement.spacedBy(TvMusicDims.Gap)) {
                            itemsIndexed(tiles, key = { _, t -> t.key }) { i, tile ->
                                val key = cardKey(row, tile)
                                DisposableEffect(key) { place.composed += key; onDispose { place.composed -= key } }
                                TvMusicTile(
                                    tile, playing = tile.track != null && tile.track.id == plays, width = cardWidth(row.form), form = row.form,
                                    onClick = { pressTile(row.tiles, tile, nowThen, hands) }, onLongClick = if (holds(tile, hands)) ({ holdTile(tile, hands) }) else null,
                                    modifier = Modifier.focusKey(memory, key)
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                place.lastInRow[row.key] = key
                                                place.row.value = row.key
                                                place.focused = row.key to tile.key
                                                pages?.ahead?.rest(pages.at(tile.open))
                                            } else if (place.focused == row.key to tile.key) place.focused = null
                                        }
                                        .focusProperties {
                                            // The page's edges are edges: past them the focus went to whatever of the list at the side lay that way.
                                            up = place.requester(place.into(ri - 1))
                                            down = place.requester(place.into(ri + 1))
                                            if (i == 0) left = toShelf()
                                            if (i == row.tiles.lastIndex) right = FocusRequester.Cancel
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Home being read: its rows' places, standing still. */
@Composable
internal fun HomeWaits() {
    val look = LocalMusicLook.current
    Box(
        modifier = Modifier.fillMaxSize().testTag("music-reading").drawBehind {
            var y = (TvMusicDims.FirstLine - 17.dp).toPx()
            for (form in listOf(TileForm.Mix, TileForm.Song, TileForm.Cover)) {
                drawRoundRect(look.card, topLeft = Offset(4.dp.toPx(), y + 8.dp.toPx()), size = Size(150.dp.toPx(), 16.dp.toPx()), cornerRadius = CornerRadius(8.dp.toPx()))
                y += (34.dp + TvMusicDims.UnderHead).toPx()
                val wide = cardWidth(form).toPx()
                val high = wide + 40.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawRoundRect(look.card, topLeft = Offset(x + 3.dp.toPx(), y + 3.dp.toPx()), size = Size(wide - 6.dp.toPx(), high - 6.dp.toPx()), cornerRadius = CornerRadius(12.dp.toPx()))
                    x += wide + TvMusicDims.Gap.toPx()
                }
                y += high + 14.dp.toPx()
            }
        },
    )
}
