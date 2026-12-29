package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.NotInterested
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Discover
import tv.roxy.tv.music.Gets
import tv.roxy.tv.ui.components.LoadingCircle

/*
 * What the music side's Discover is built from (docs/api/music-discover.md): the card of a
 * suggested song with its Get and its states, the cards of a suggested album and artist,
 * their menus, and a suggested song as a row of a list. The rules are the web's
 * (apps/web/src/music/DiscoverParts.tsx); the forms are the side's own cards and rows.
 *
 * A suggestion is not a row of the library (no heart, nothing to play) until it arrives:
 * then it is drawn as the library's own song, and plays.
 */

// ---- words

/** When the source tries again, as a time of day (with the day when it is not today); empty for no time, or one that cannot be read. */
fun retryWhen(at: String?, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val then = runCatching { java.time.Instant.parse(at ?: return "").atZone(zone) }.getOrNull() ?: return ""
    val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return then.format(java.time.format.DateTimeFormatter.ofPattern(if (then.toLocalDate() == today) "H:mm" else "EEE H:mm", java.util.Locale.ENGLISH))
}

private fun percent(get: DiscoverGet): Int? = get.progress?.takeIf { it > 0 }?.let { Math.round(it * 100).toInt().coerceIn(1, 100) }

/** How a get stands, in a few words: what its mark says to who cannot see it, and what a row has room for. */
fun getWords(get: DiscoverGet, nowMs: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = when (get.state) {
    GetState.QUEUED -> "Waiting to be fetched"
    GetState.FETCHING -> percent(get)?.let { "Being fetched: $it%" } ?: "Being fetched"
    GetState.LATER -> retryWhen(get.retryAt, nowMs, zone).let { if (it.isEmpty()) "Held back: tried again later" else "Held back: tried again at $it" }
    GetState.FAILED -> get.message?.takeIf { it.isNotBlank() } ?: "It could not be fetched"
    else -> "In your library"
}

/** The same in the two or three words a small card has room for under its artist. */
fun getShort(get: DiscoverGet, nowMs: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = when (get.state) {
    GetState.QUEUED -> "Waiting"
    GetState.FETCHING -> percent(get)?.let { "Fetching $it%" } ?: "Fetching"
    GetState.LATER -> retryWhen(get.retryAt, nowMs, zone).let { if (it.isEmpty()) "Later" else "Later, $it" }
    GetState.FAILED -> when (get.reason) {
        "not_found" -> "Not found"
        "refused", "later" -> "Held back"
        "too_long" -> "Too long"
        "no_room" -> "No room"
        "source_away" -> "Source away"
        "unsupported" -> "Cannot be fetched"
        else -> "Not fetched"
    }
    else -> "In your library"
}

/** "Single", "EP" or "Album", and its year: what an album's card says when nothing says why it is suggested. */
fun releaseFacts(card: DiscoverCard): String =
    listOfNotNull(when (card.release) { "single" -> "Single"; "ep" -> "EP"; else -> "Album" }, card.year?.takeIf { it > 0 }?.toString()).joinToString("  ·  ")

/** The library's own song of a card, once it is there: its get arrived, or the library has it after all. Null while the song is still a suggestion. */
fun songOf(card: DiscoverCard, get: DiscoverGet?): MusicTrack? = (get?.track ?: card.track)?.takeIf { get == null || get.arrived }

// ---- the rows of Home

/** The section of Home a row of Discover belongs to (MusicMore.kt, HOME_SECTIONS), by the row's key. */
fun discoverSection(rowKey: String): String = when {
    rowKey == "history" -> "d-history"
    rowKey.startsWith("because:") -> "d-because"
    rowKey == "more" -> "d-more"
    rowKey.startsWith("like:") -> "d-like"
    else -> "d-other"
}

/** The picture before a row's name. */
fun discoverRowIcon(rowKey: String): ImageVector = when (discoverSection(rowKey)) {
    "d-history" -> Icons.Outlined.Restore
    "d-more" -> Icons.Outlined.NewReleases
    "d-like" -> Icons.Outlined.Groups
    else -> Icons.Outlined.Explore
}

/** How many cards of a row Home shows: the head's arrow leads to the whole of it. */
const val DISCOVER_HOME_ROW = 12

/** What Home shows of Discover: the rows (what was hidden here left out), how the profile's gets stand, and whether the source fetches. */
class DiscoverHome(val rows: List<MusicDiscoverRow>, val gets: Gets.Now = Gets.Now(), val canGet: Boolean = true)

// ---- where things lead, and what can be done

/** Where Discover's cards and menus lead. Set by the phone's shell. [page]: the Discover page, on the row of that key (null: on all of them). */
class DiscoverGo(val page: (row: String?) -> Unit = {}, val artist: (ref: String) -> Unit = {}, val album: (ref: String) -> Unit = {}, val like: (ref: String) -> Unit = {})

/** What Discover's menus and buttons do. [DiscoverHands] does it; a test writes it down. */
class DiscoverActs(
    val get: (DiscoverCard) -> Unit = {}, val giveUp: (DiscoverGet) -> Unit = {}, val hide: (DiscoverCard) -> Unit = {},
    val artist: (ref: String) -> Unit = {}, val album: (ref: String) -> Unit = {}, val like: (ref: String) -> Unit = {},
)

/**
 * The menu of a suggested song: get it (or stop getting it, or try again), go to its artist
 * and its album at the source, more like it, not interested. Every entry has a picture.
 * [pages]: there are pages to go to (the TV has none of its own for these).
 */
fun discoverSongMenu(card: DiscoverCard, get: DiscoverGet?, canGet: Boolean, acts: DiscoverActs, pages: Boolean = true, nowMs: Long = System.currentTimeMillis()): SheetAsk = SheetAsk(
    card.title, listOfNotNull(card.credit.takeIf { it.isNotEmpty() }, card.album?.title?.takeIf { it.isNotEmpty() }).joinToString("  •  "), art = card.art, suggested = true,
    // How its get stands, where it has one that did not arrive: the whole of why it failed is read here.
    note = get?.takeIf { it.underWay || it.failed }?.let { getWords(it, nowMs) },
    entries = buildList {
        if (get != null && get.underWay) add(SheetEntry(if (get.state == GetState.LATER) "Stop waiting for it" else "Stop getting it", icon = Icons.Outlined.Cancel) { acts.giveUp(get) })
        else if (canGet) add(SheetEntry(if (get?.failed == true) "Try again" else "Get", icon = if (get?.failed == true) Icons.Outlined.Refresh else Icons.Filled.Add) { acts.get(card) })
        if (get?.failed == true) add(SheetEntry("Dismiss", icon = Icons.Filled.Close) { acts.giveUp(get) })
        if (pages) {
            card.artists.firstOrNull { !it.ref.isNullOrEmpty() }?.ref?.let { ref -> add(SheetEntry("Go to artist", icon = Icons.Outlined.Person) { acts.artist(ref) }) }
            card.album?.ref?.takeIf { it.isNotEmpty() }?.let { ref -> add(SheetEntry("Go to album", icon = Icons.Outlined.Album) { acts.album(ref) }) }
            if (card.ref.isNotEmpty()) add(SheetEntry("More like this", icon = Icons.Outlined.AutoAwesome) { acts.like(card.ref) })
        }
        add(SheetEntry("Not interested", icon = Icons.Outlined.NotInterested) { acts.hide(card) })
    },
)

/** The menu of a card that only leads somewhere (an album, an artist): where to, and not interested. */
fun discoverPlaceMenu(card: DiscoverCard, acts: DiscoverActs): SheetAsk = SheetAsk(
    card.title, if (card.kind == "artist") "Artist" else listOfNotNull(card.credit.takeIf { it.isNotEmpty() }, releaseFacts(card)).joinToString("  •  "), art = card.art, suggested = true,
    entries = buildList {
        if (card.kind == "artist") {
            if (card.ref.isNotEmpty()) add(SheetEntry("Go to artist", icon = Icons.Outlined.Person) { acts.artist(card.ref) })
        } else {
            if (card.ref.isNotEmpty()) add(SheetEntry("Go to album", icon = Icons.Outlined.Album) { acts.album(card.ref) })
            card.artists.firstOrNull { !it.ref.isNullOrEmpty() }?.ref?.let { ref -> add(SheetEntry("Go to artist", icon = Icons.Outlined.Person) { acts.artist(ref) }) }
        }
        add(SheetEntry("Not interested", icon = Icons.Outlined.NotInterested) { acts.hide(card) })
    },
)

/**
 * Discover for the pages of the music's side: the stores ([store]), where things lead, and
 * the menus. Made by the phone's shell while the server says it has a music source; a page
 * drawn without one (LocalDiscover is null) shows nothing of Discover.
 */
class DiscoverHands(val store: Discover, val sheet: SheetHost, private val scope: CoroutineScope, val go: DiscoverGo = DiscoverGo()) {
    val acts = DiscoverActs(
        get = { card -> get(card) }, giveUp = { g -> scope.launch { store.gets.giveUp(g) } }, hide = { card -> store.hidden.hide(card) },
        artist = { go.artist(it) }, album = { go.album(it) }, like = { go.like(it) },
    )

    /** Asks for a card's song; [done] when the server has said yes or no (a button is busy until then). */
    fun get(card: DiscoverCard, done: () -> Unit = {}) {
        scope.launch {
            try {
                store.gets.ask(card)
            } finally {
                done()
            }
        }
    }

    /** A get of the list, asked for again after it failed (the list has no card of it: one is made of what the get says). */
    fun again(get: DiscoverGet) = get(cardOf(get))

    fun songMenu(card: DiscoverCard, get: DiscoverGet?, canGet: Boolean) = sheet.show(discoverSongMenu(card, get, canGet, acts))
    fun placeMenu(card: DiscoverCard) = sheet.show(discoverPlaceMenu(card, acts))

    /** A press on an album's or an artist's card: its page at the source, where it has one. */
    fun open(card: DiscoverCard) {
        if (card.ref.isEmpty()) return
        if (card.kind == "artist") go.artist(card.ref) else go.album(card.ref)
    }
}

/** A get as the card it was asked by: what the server needs to ask for it again. */
fun cardOf(get: DiscoverGet): DiscoverCard = DiscoverCard(
    kind = "song", ref = get.ref, key = get.key, title = get.title,
    artists = if (get.artist.isEmpty()) emptyList() else listOf(tv.roxy.tv.api.DiscoverNamed(get.artist)),
    album = get.album?.takeIf { it.isNotEmpty() }?.let { tv.roxy.tv.api.DiscoverAlbumOf(it) }, seconds = get.seconds, art = get.art,
)

/** Discover, for any page of the music's side; null where the server has none (and in a test or a drawing of something else). */
val LocalDiscover = staticCompositionLocalOf<DiscoverHands?> { null }

// ---- the mark on a suggestion's cover

/**
 * The colours of the mark in the corner of a suggestion's cover: its disc, and what is
 * drawn on it. The disc is solid, whatever the mark: the picture behind it is any picture
 * (MusicLookTest holds each mark readable on its disc for every cover's colour).
 */
class MarkColours(val disc: Color, val glyph: Color)

/** [pressed]: it is the Get itself (filled with the colour, as what is pressed to play is); else it says how a get stands. */
fun markColours(look: MusicLook, pressed: Boolean): MarkColours = if (pressed) MarkColours(look.fill, look.onFill) else MarkColours(look.cardHigh, look.text)

/** The ring that turns while a song is fetched, on the mark's disc. */
fun ringColour(look: MusicLook): Color = look.accent

/** How wide the mark's disc is, and how wide what is pressed for it: a thumb's width, as the small things at a song row's end. */
val GetMarkSize = 30.dp

/**
 * The mark of a suggested song: the Get (a plus; after a failure, the sign of trying
 * again), then a clock while the source has it waiting, a ring while it is fetched, and a
 * check once the song is in the library. [onGet] null: there is nothing to press (the
 * source does not fetch: then no Get is shown at all).
 */
@Composable
internal fun GetMark(title: String, get: DiscoverGet?, has: Boolean, busy: Boolean, modifier: Modifier = Modifier, onGet: (() -> Unit)?) {
    val look = LocalMusicLook.current
    val quiet = markColours(look, pressed = false)
    @Composable fun disc(colours: MarkColours, says: String, tag: String, content: @Composable () -> Unit) {
        Box(modifier = modifier.size(SongRowTouch).semantics { contentDescription = says }.testTag(tag), contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.size(GetMarkSize).clip(CircleShape).background(colours.disc), contentAlignment = Alignment.Center) { content() }
        }
    }
    when {
        has -> disc(quiet, "In your library", "discover-has") { Icon(Icons.Filled.Check, contentDescription = null, tint = quiet.glyph, modifier = Modifier.size(18.dp)) }
        get != null && get.state == GetState.FETCHING -> disc(quiet, getWords(get), "discover-fetching") { LoadingCircle(size = 18.dp, color = ringColour(look), stroke = 2.dp, tag = "discover-ring") }
        get != null && get.underWay -> disc(quiet, getWords(get), "discover-waiting") {
            Icon(if (get.state == GetState.LATER) Icons.Outlined.HourglassEmpty else Icons.Outlined.Schedule, contentDescription = null, tint = quiet.glyph, modifier = Modifier.size(18.dp))
        }
        onGet != null -> {
            val failed = get?.failed == true
            val colours = markColours(look, pressed = true)
            Box(
                modifier = modifier.size(SongRowTouch).clip(CircleShape).clickable(enabled = !busy, role = Role.Button, onClick = onGet)
                    .semantics { contentDescription = (if (failed) "Try again: " else "Get ") + title }.testTag("discover-get"),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.size(GetMarkSize).clip(CircleShape).background(colours.disc.copy(alpha = if (busy) 0.6f else 1f)), contentAlignment = Alignment.Center) {
                    Icon(if (failed) Icons.Outlined.Refresh else Icons.Filled.Add, contentDescription = null, tint = colours.glyph, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

// ---- cards

/** The quiet third line of a suggested song: how its get stands while it has one that did not arrive, else why it is suggested. */
@Composable
private fun WhyLine(card: DiscoverCard, get: DiscoverGet?, has: Boolean, short: Boolean, modifier: Modifier = Modifier, fontSize: androidx.compose.ui.unit.TextUnit = 9.5.sp) {
    val look = LocalMusicLook.current
    val moving = get != null && (get.underWay || get.failed)
    val words = when {
        has -> "In your library"
        moving -> if (short) getShort(get) else getWords(get)
        else -> card.why.orEmpty()
    }
    // (It keeps its place when it is empty, so every card of a row is as tall.)
    Text(words, fontSize = fontSize, lineHeight = 13.sp, color = if (moving) look.accent else look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.oneLine(13.sp).testTag("discover-why"))
}

/**
 * A suggested song as a small card of a row (a song's card on Home, 98 wide): its cover,
 * its name, its artist and a quiet line saying why. A press on the card opens its menu, as
 * holding it does; the plus in the cover's corner gets it. Then the corner shows a clock
 * while the source has it waiting and a ring while it is fetched, and once it arrived the
 * card is the library's own song: a press plays it, and held it has the song's own menu.
 */
@Composable
internal fun DiscoverSongCard(card: DiscoverCard, get: DiscoverGet?, canGet: Boolean, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    val hands = LocalDiscover.current
    val track = songOf(card, get)
    val player = LocalPlayer.current
    val now = LocalNowPlaying.current
    val menus = LocalMenus.current
    var busy by remember(card.key) { mutableStateOf(false) }
    val press: (() -> Unit)? = if (track != null) ({ player.press(listOf(track), 0, markedRow(listOf(track), now, null), null) }) else hands?.let { h -> { h.songMenu(card, get, canGet) } }
    val hold: (() -> Unit)? = if (track != null) menus?.let { m -> { m.sheet.show(m.song(track)) } } else press
    Column(modifier = modifier.width(SongCardWidth).tile(press, hold).clip(RoundedCornerShape(10.dp)).background(look.card).testTag(if (track != null) "discover-arrived" else "discover-song")) {
        Box {
            // The suggestion's own picture stays when the song arrives: the card does not blink as it becomes the library's.
            if (card.art != null || track == null) Cover(card.art, card.title, SongCardWidth, shape = MusicShape.smallCover, suggested = true)
            else Cover(track.art, track.title, SongCardWidth, shape = MusicShape.smallCover)
            GetMark(card.title, get, has = track != null, busy = busy, modifier = Modifier.align(Alignment.BottomEnd), onGet = if (canGet && hands != null) ({ busy = true; hands.get(card) { busy = false } }) else null)
        }
        Text(track?.title ?: card.title, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = if (track != null && now.track?.id == track.id) look.accent else look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp).oneLine(14.sp))
        Text(track?.artist ?: card.credit, fontSize = 10.sp, lineHeight = 13.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp).oneLine(13.sp))
        WhyLine(card, get, has = track != null, short = true, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp))
    }
}

/** The mark "in your library" in the corner of an album's or an artist's picture. */
@Composable
private fun HasMark(modifier: Modifier = Modifier) {
    val colours = markColours(LocalMusicLook.current, pressed = false)
    Box(modifier = modifier.padding(6.dp).size(22.dp).clip(CircleShape).background(colours.disc).semantics { contentDescription = "In your library" }.testTag("discover-has"), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = colours.glyph, modifier = Modifier.size(14.dp))
    }
}

/**
 * A suggested album (or single, or EP), or a suggested artist: a press opens its page at
 * the source, where each song has its own Get; held, its menu. A thing the source has no
 * page for is only looked at.
 */
@Composable
internal fun DiscoverPlaceCard(card: DiscoverCard, modifier: Modifier = Modifier, width: Dp = if (card.kind == "artist") 86.dp else AlbumCardWidth) {
    val look = LocalMusicLook.current
    val hands = LocalDiscover.current
    val open: (() -> Unit)? = hands?.takeIf { card.ref.isNotEmpty() }?.let { h -> { h.open(card) } }
    val hold: (() -> Unit)? = hands?.let { h -> { h.placeMenu(card) } }
    if (card.kind == "artist") {
        // An artist: no card, the picture in a thin ring, the name under its middle (SquareTile's round form).
        Column(modifier = modifier.width(width).tile(open ?: hold, hold).testTag("discover-artist"), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                Box(modifier = Modifier.size(width).clip(CircleShape).background(look.card.copy(alpha = 0.63f)).padding(3.dp)) { Cover(card.art, card.title, width - 6.dp, shape = CircleShape, suggested = true) }
                if (card.inLibrary) HasMark(Modifier.align(Alignment.BottomEnd))
            }
            Text(card.title, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).oneLine(15.sp))
            Text(if (card.inLibrary) "In your library" else card.why?.takeIf { it.isNotEmpty() } ?: "Artist", fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.oneLine(15.sp))
        }
        return
    }
    Column(modifier = modifier.width(width).tile(open ?: hold, hold).clip(MusicShape.card).background(look.card).testTag("discover-album")) {
        Box {
            Cover(card.art, card.title, width, suggested = true)
            if (card.inLibrary) HasMark(Modifier.align(Alignment.BottomEnd))
        }
        Text(card.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp).oneLine(17.sp))
        Text(card.credit, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp).oneLine(15.sp))
        Text(card.why?.takeIf { it.isNotEmpty() } ?: releaseFacts(card), fontSize = 10.sp, lineHeight = 13.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 7.dp).oneLine(13.sp))
    }
}

/** The card of a suggestion, whatever it is of. */
@Composable
internal fun DiscoverCardOf(card: DiscoverCard, gets: Gets.Now, canGet: Boolean, modifier: Modifier = Modifier) {
    if (card.kind == "song") DiscoverSongCard(card, gets.of(card), canGet, modifier) else DiscoverPlaceCard(card, modifier)
}

/**
 * A key for each card of a row, in order: the card's own name, and for a name that comes
 * again (a source lists an album and its deluxe edition under one title, or simply repeats
 * itself) the name with its count. A row draws every card it is given, each under a key of
 * its own: two cards of one key ended the app.
 */
fun cardKeys(cards: List<DiscoverCard>): List<String> {
    val seen = HashMap<String, Int>()
    return cards.map { c ->
        val n = seen.merge(c.name, 1, Int::plus)!!
        if (n == 1) c.name else c.name + "#" + n
    }
}

/** Suggestions in a row that scrolls sideways, in a section's place: Home's rows of Discover, and the albums and artists of a page. */
@Composable
internal fun DiscoverCards(cards: List<DiscoverCard>, gets: Gets.Now, canGet: Boolean, modifier: Modifier = Modifier, tag: String = "discover-cards") {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val keys = remember(cards) { cardKeys(cards) }
    tv.roxy.tv.ui.phone.KeepsItsStart(state, keys)
    LazyRow(state = state, modifier = modifier.testTag(tag), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(cards.size, key = { keys[it] }) { i -> DiscoverCardOf(cards[i], gets, canGet) }
    }
}

// ---- a suggested song as a row of a list

/**
 * One suggested song as a row of a list (the Discover page, an album's and an artist's
 * page at the source, what a search found beyond the library). A song the library has, or
 * that arrived, is the library's own row: a press plays it, and it has its heart and its
 * own menu. Any other has a Get of its own at its end, and its states in that place; a
 * press on the row opens its menu, as its three dots do.
 */
@Composable
internal fun DiscoverSongRow(card: DiscoverCard, get: DiscoverGet?, canGet: Boolean, modifier: Modifier = Modifier, lead: String? = null) {
    val look = LocalMusicLook.current
    val hands = LocalDiscover.current
    val track = songOf(card, get)
    if (track != null) {
        val player = LocalPlayer.current
        val now = LocalNowPlaying.current
        val menus = LocalMenus.current
        val current = now.track?.id == track.id
        TrackCard(
            track, modifier = modifier.testTag("discover-row-has"), lead = lead, current = current, playing = current && (now.playing || now.loading),
            onMore = menus?.let { m -> { m.sheet.show(m.song(track)) } },
            onClick = { player.press(listOf(track), 0, if (current) 0 else -1, null) },
        )
        return
    }
    var busy by remember(card.key) { mutableStateOf(false) }
    val menu: (() -> Unit)? = hands?.let { h -> { h.songMenu(card, get, canGet) } }
    Row(modifier = modifier.fillMaxWidth().height(SongRowHeight).tile(menu, menu).background(look.row).padding(start = 12.dp).testTag("discover-row"), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Cover(card.art, card.title, 70.dp, shape = MusicShape.smallCover, suggested = true)
            if (lead != null) Text(
                lead, fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(topStart = 8.dp, bottomEnd = 6.dp)).background(look.card.copy(alpha = 0.86f)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
            Text(card.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(card.credit, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Its third line: how its get stands, else why it is suggested, else its album.
            val moving = get != null && (get.underWay || get.failed)
            val third = when {
                moving -> getWords(get)
                !card.why.isNullOrEmpty() -> card.why
                else -> card.album?.title.orEmpty()
            }
            if (third.isNotEmpty()) Text(third, fontSize = MusicType.small, lineHeight = 15.sp, color = if (moving) look.accent else look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("discover-why"))
        }
        card.seconds?.takeIf { it > 0 }?.let { Text(clock(it * 1000L), fontSize = MusicType.small, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = look.soft, maxLines = 1) }
        GetMark(card.title, get, has = false, busy = busy, onGet = if (canGet && hands != null) ({ busy = true; hands.get(card) { busy = false } }) else null)
        if (menu != null) Box(
            modifier = Modifier.fillMaxHeight().width(SongRowTouch).clickable(role = Role.Button, onClick = menu).semantics { contentDescription = "More for " + card.title }.testTag("discover-more"),
            contentAlignment = Alignment.Center,
        ) { Icon(MusicIcons.More, contentDescription = null, tint = look.soft, modifier = Modifier.size(20.dp)) }
        else Spacer(Modifier.width(12.dp))
    }
}

// ---- the songs being fetched

/**
 * A get of the profile's list, on the Discover page: what it is of, how it stands in whole
 * words, and what can be done about it (one that failed is tried again or dismissed, one
 * under way is stopped).
 */
@Composable
internal fun GetRow(get: DiscoverGet, modifier: Modifier = Modifier, nowMs: Long = System.currentTimeMillis()) {
    val look = LocalMusicLook.current
    val hands = LocalDiscover.current
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp).clip(MusicShape.card).background(look.card).padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp).testTag("discover-get-row"), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            Cover(get.art, get.title, 46.dp, shape = MusicShape.smallCover, suggested = true)
            if (get.state == GetState.FETCHING) Box(modifier = Modifier.size(26.dp).clip(CircleShape).background(markColours(look, pressed = false).disc), contentAlignment = Alignment.Center) {
                LoadingCircle(size = 16.dp, color = ringColour(look), stroke = 2.dp, tag = "discover-ring")
            }
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
            Text(get.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (get.artist.isNotEmpty()) Text(get.artist, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(getWords(get, nowMs), fontSize = MusicType.small, lineHeight = 15.sp, color = look.accent, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("discover-get-words"))
        }
        if (hands != null) {
            if (get.failed) WordButton("Try again", "Try again: " + get.title, "discover-again") { hands.again(get) }
            WordButton(if (get.failed) "Dismiss" else "Stop", (if (get.failed) "Dismiss " else "Stop getting ") + get.title, "discover-stop") { hands.acts.giveUp(get) }
        }
    }
}

/** A word to press at a row's end. */
@Composable
internal fun WordButton(word: String, says: String, tag: String, onClick: () -> Unit) {
    Text(
        word, fontSize = MusicType.small, fontWeight = FontWeight.SemiBold, color = LocalMusicLook.current.accent, maxLines = 1,
        modifier = Modifier.clip(MusicShape.button).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.padding(horizontal = 10.dp, vertical = 14.dp).testTag(tag),
    )
}
