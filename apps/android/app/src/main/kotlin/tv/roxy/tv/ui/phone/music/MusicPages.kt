package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.BackCircle
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.albumBannerHeight
import tv.roxy.tv.ui.phone.titleWide
import tv.roxy.tv.ui.readsAlbum

/* The pages behind the music side's tiles: an album, an artist, a genre. */

/** What a page that reads one thing is doing. */
sealed interface Read<out T> {
    data object Loading : Read<Nothing>
    data class Failed(val message: String) : Read<Nothing>
    data class Ready<T>(val value: T) : Read<T>
}

/**
 * What a page about something that can be kept on the phone shows: [state], and whether it is
 * made of what is [onPhone] because the server does not answer (a line says so, and nothing
 * that needs the server is offered). [unread]: it is what is on the phone while the server's
 * answer is still on its way.
 */
internal data class Shown<out T>(val state: Read<T>, val onPhone: Boolean = false, val unread: Boolean = false)

/**
 * The page's [state] as the server gave it, or [kept], the thing as it is on the phone. With
 * the server [away]: what there is of it here (OM-2). With the server there, only of a thing
 * that is here [whole]: it is shown at once instead of an empty page until the answer comes
 * (on a slow line the page of a playlist that was on the phone stood empty for as long as a
 * download would have taken), and in place of an error when no answer comes. (What is on the
 * phone is put together only where it is shown: the kept songs change with every piece of one
 * that is being fetched.)
 */
internal fun <T> shown(state: Read<T>, away: Boolean, whole: () -> Boolean, kept: () -> T?): Shown<T> {
    if (!away && (state is Read.Ready || !whole())) return Shown(state)
    val here = kept() ?: return Shown(state)
    return Shown(Read.Ready(here), onPhone = away || state is Read.Failed, unread = !away && state is Read.Loading)
}

/**
 * Reads one thing for a page ([what] names it in "Couldn't load …"). Read again, what is
 * shown stays, and stays when that read fails: an old page is better than none.
 */
class ReadViewModel<T : Any>(
    private val what: String,
    /** The thing as it was read before, shown until it has been read again. */
    remembered: T? = null,
    /** Reads it; [first]: for the page that opens, not once more behind it. */
    private val read: suspend (first: Boolean) -> T,
) : ViewModel() {
    private val _state = MutableStateFlow(if (remembered == null) Read.Loading else Read.Ready(remembered))
    val state: StateFlow<Read<T>> = _state
    private var reading = false
    private var reads = 0

    fun load() {
        if (reading) return
        reading = true
        val first = reads++ == 0
        val shown = _state.value as? Read.Ready<T>
        if (shown == null) _state.value = Read.Loading
        viewModelScope.launch {
            try {
                _state.value = Read.Ready(read(first))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "music: %s", what)
                if (shown == null) _state.value = Read.Failed(tv.roxy.tv.data.friendlyError(e, what))
            } finally {
                reading = false
            }
        }
    }
}

/** "40 min", "1 h 12 min": how long an album or a list is. */
fun longDuration(ms: Long): String {
    val minutes = ((ms.coerceAtLeast(0) + 30_000) / 60_000).toInt()
    return when {
        minutes < 1 -> "under a minute"
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0 -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

/** The frame of a page behind a tile: the music's own page with a way back at its top left, and [content] under that. */
@Composable
internal fun <T> ReadPage(state: Read<T>, onBack: () -> Unit, onRetry: () -> Unit, skeleton: @Composable () -> Unit, art: String? = null, banner: Boolean = false, content: @Composable (T) -> Unit) {
    // A page about one thing wears that thing's colour while it is open ([art]: its cover), as the
    // reference's album and artist pages do; until that is known, and for a thing with no cover, the side's own.
    MusicPage(seed = rememberCoverSeed(art) ?: LocalMusicSeed.current) {
        Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // A page whose head is a banner starts at the very top, under the way back; any other leaves that row free.
                if (!(banner && state is Read.Ready)) Spacer(Modifier.height(48.dp))
                when (state) {
                    // With the server away nothing is coming: that is said at once.
                    Read.Loading -> if (rememberMusicAway()) MusicAwayPage(onRetry) else skeleton()
                    is Read.Failed -> MusicLoadError(state.message, onRetry = onRetry)
                    is Read.Ready -> content(state.value)
                }
            }
            BackCircle(onClick = onBack, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = if (banner && state is Read.Ready) 0.30f else 0f)))
        }
    }
}

/** The head of such a page: its picture, its name, a line or two under it. [link]: the second line leads somewhere (an album's artist). */
@Composable
internal fun PageHead(
    art: String?, name: String, second: String?, facts: String, round: Boolean = false, /** The picture is a suggestion's (see [Cover]). */ suggested: Boolean = false,
    /** How it stands on the phone, when it is kept there whole (keptLine). */ kept: String? = null, onSecond: (() -> Unit)? = null,
    /** The page's buttons, where the head has them ([WideHead]; elsewhere the page has them under it). */ buttons: (@Composable () -> Unit)? = null,
) {
    val look = LocalMusicLook.current
    if (titleWide()) {
        WideHead(name, second, facts, kept, onSecond, buttons) { size ->
            if (round) Box(modifier = Modifier.size(size).clip(CircleShape).background(look.card.copy(alpha = 0.63f)).padding(3.dp)) { Cover(art, name, size - 6.dp, shape = CircleShape, suggested = suggested) }
            else Cover(art, name, size, shape = RoundedCornerShape(16.dp), suggested = suggested)
        }
        return
    }
    val screen = LocalConfiguration.current
    if (round) {
        // An artist, the reference's way: the picture in its thin ring at the left, the name and a line beside it.
        val size = minOf(screen.screenWidthDp.dp * 0.5f, screen.screenHeightDp.dp * 0.35f) * 0.85f
        Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 8.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(size).clip(CircleShape).background(look.card.copy(alpha = 0.63f)).padding(3.dp)) { Cover(art, name, size - 6.dp, shape = CircleShape, suggested = suggested) }
            Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
                Text(name, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(facts, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft, modifier = Modifier.padding(top = 3.dp))
            }
        }
        return
    }
    // An album, the reference's way: its cover from edge to edge as a banner, fading into the
    // page at its foot, and the name, the artist and the facts written over that fade.
    val high = albumBannerHeight(screen.screenWidthDp.dp, screen.screenHeightDp.dp)
    val music = RoxyApp.get(LocalContext.current).api.music
    val (url, under) = if (suggested) ArtFrom(music.discoverArtUrl(art, widthPx(screen.screenWidthDp.dp))) else rememberArt(art, widthPx(screen.screenWidthDp.dp))
    remember(url) { tv.roxy.tv.ui.PageClock.cover(url) }
    Box(modifier = Modifier.fillMaxWidth().height(high).testTag("page-banner")) {
        if (url != null) RoxyImage(url, name, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0, under = under)
        else Box(modifier = Modifier.fillMaxSize().background(look.cardHigh), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = look.soft, modifier = Modifier.size(72.dp)) }
        Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.30f to Color.Transparent, 0.55f to look.page.copy(alpha = 0.8f), 1f to look.page)))
        Column(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 4.dp)) {
            Text(name, fontSize = 22.5.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!second.isNullOrEmpty()) {
                Text(
                    second, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (onSecond != null) look.accent else look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(8.dp)).then(if (onSecond != null) Modifier.clickable(onClick = onSecond) else Modifier).padding(vertical = 2.dp).testTag("page-second"),
                )
            }
            Text(facts, fontSize = MusicType.small, color = look.soft, modifier = Modifier.padding(top = 2.dp))
            if (kept != null) Text(kept, fontSize = MusicType.small, fontWeight = FontWeight.SemiBold, color = look.accent, maxLines = 1, modifier = Modifier.padding(top = 2.dp).testTag("page-kept"))
        }
    }
    Spacer(Modifier.height(12.dp))
}

/** How large the picture of a page's head is on a tablet ([WideHead]). */
internal val WideCover = 220.dp

/** How much of the screen's width it takes from the words and buttons beside it, its margins with it (dp). */
internal const val WIDE_HEAD_TAKES = 220 + 24 + 32

/**
 * The head of a page that is one thing made of songs (an album, an artist, a playlist) on a
 * tablet or an open fold: its [picture] whole at the left, and beside it the name, what it
 * holds and its [buttons]. An album's cover from edge to edge, as a phone has it, was a strip
 * of its middle there, with the buttons at the far end of an empty line.
 */
@Composable
internal fun WideHead(name: String, second: String?, facts: String, kept: String? = null, onSecond: (() -> Unit)? = null, buttons: (@Composable () -> Unit)? = null, picture: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 8.dp, bottom = 22.dp).testTag("wide-head"), verticalAlignment = Alignment.CenterVertically) {
        picture(WideCover)
        Column(modifier = Modifier.weight(1f).padding(start = 24.dp)) {
            Text(name, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!second.isNullOrEmpty()) Text(
                second, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (onSecond != null) look.accent else look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(8.dp)).then(if (onSecond != null) Modifier.clickable(onClick = onSecond) else Modifier).padding(vertical = 4.dp).testTag("page-second"),
            )
            Text(facts, fontSize = MusicType.medium, color = look.soft, modifier = Modifier.padding(top = 4.dp))
            if (kept != null) Text(kept, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.accent, maxLines = 1, modifier = Modifier.padding(top = 4.dp).testTag("page-kept"))
            if (buttons != null) Box(modifier = Modifier.padding(top = 14.dp)) { buttons() }
        }
    }
}

/** A page's head before it is read: the picture's place, a name's and a line's. */
@Composable
internal fun PageSkeleton(round: Boolean = false) {
    if (titleWide()) {
        Column(modifier = Modifier.fillMaxSize().testTag("music-page-loading")) {
            Row(modifier = Modifier.padding(horizontal = PhonePad).padding(top = 8.dp, bottom = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Bone(Modifier.size(WideCover), shape = if (round) CircleShape else RoundedCornerShape(16.dp))
                Column(modifier = Modifier.padding(start = 24.dp)) {
                    Bone(Modifier.width(300.dp).height(28.dp), shape = RoundedCornerShape(5.dp))
                    Bone(Modifier.padding(top = 14.dp).width(170.dp).height(14.dp), shape = RoundedCornerShape(4.dp))
                }
            }
            SongsWaiting(6)
        }
        return
    }
    val size = (LocalConfiguration.current.screenWidthDp.dp * 0.56f).coerceAtMost(260.dp)
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = PhonePad).testTag("music-page-loading"), horizontalAlignment = Alignment.CenterHorizontally) {
        Bone(Modifier.size(size), shape = if (round) CircleShape else RoundedCornerShape(18.dp))
        Bone(Modifier.padding(top = 20.dp).width(200.dp).height(22.dp), shape = RoundedCornerShape(5.dp))
        Bone(Modifier.padding(top = 10.dp).width(130.dp).height(14.dp), shape = RoundedCornerShape(4.dp))
        Column(modifier = Modifier.padding(top = 26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(5) { Bone(Modifier.fillMaxWidth().height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
        }
    }
}

/**
 * Songs as cards under a heading of their own. A press plays the list from that song; on
 * the row that plays ([marked], see [markedRow]) it pauses or goes on. [from]: what the
 * songs are, when they are one thing. [lead]: what stands before a song's cover (its
 * number on the album).
 */
internal fun LazyListScope.songs(
    /** How many lie beside each other ([songsAcross]; the page's list is [rememberSongList]'s). */ across: Int,
    tracks: List<MusicTrack>, from: PlayedFrom? = null, marked: Int = -1,
    /** What this place adds to a song's menu (a playlist: "Remove from this playlist"). */
    extra: (Int, MusicTrack) -> List<SheetEntry> = { _, _ -> emptyList() },
    lead: (Int, MusicTrack) -> String? = { _, _ -> null },
    /** Told of a song pressed, once it is in the player (a search keeps it among what was found and played: SearchedMusic). */
    pressed: (MusicTrack) -> Unit = {},
) {
    songLines(tracks.size, across, key = { SONG_KEY + (tracks[it].entryId ?: tracks[it].id) + ":" + it }) { i, row ->
        SongRow(tracks, i, marked, from, lead(i, tracks[i]), row, extra(i, tracks[i]), pressed)
    }
}

/** The song at [i] of [tracks] as a row that plays the list from there (or pauses, on the row that plays). */
@Composable
internal fun SongRow(tracks: List<MusicTrack>, i: Int, marked: Int, from: PlayedFrom?, lead: String? = null, modifier: Modifier = Modifier, extra: List<SheetEntry> = emptyList(), pressed: (MusicTrack) -> Unit = {}) {
    val hands = LocalPlayer.current
    val now = LocalNowPlaying.current
    val menus = LocalMenus.current
    TrackCard(
        tracks[i], modifier = modifier, lead = lead, current = i == marked, playing = i == marked && (now.playing || now.loading),
        // The song's menu, with what this place adds to it ([extra]: a playlist's "Remove from this playlist").
        onMore = menus?.let { m -> { m.sheet.show(m.song(tracks[i], extra)) } },
        onClick = {
            hands.press(tracks, i, marked, from)
            pressed(tracks[i])
        },
    )
}

/** The three dots of a page that is one thing made of songs (an album, an artist, a playlist): its menu, without Play and Shuffle, which the page has as buttons. */
@Composable
internal fun PageMore(title: String, subtitle: String?, from: PlayedFrom, tracks: List<MusicTrack>, extra: List<SheetEntry> = emptyList()) {
    val menus = LocalMenus.current ?: return
    MoreButton("More for $title", size = 46.dp, tag = "page-more") { menus.sheet.show(menus.songsOf(title, subtitle, from, play = false, extra = extra) { tracks }) }
}

/** A sideways row of albums under its heading. */
@Composable
private fun AlbumRow(title: String, albums: List<MusicAlbum>, onOpen: (MusicAlbum) -> Unit) {
    val width = (tv.roxy.tv.ui.phone.rowWidth() - PhonePad - 12.dp * 2) / 2.5f
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
        RowHead(title, Icons.Outlined.Album)
        LazyRow(contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(albums, key = { it.id }) { a -> SquareTile(a.title, a.year?.toString().orEmpty(), width, modifier = Modifier.readsAlbum(a.id), onClick = { onOpen(a) }) { Cover(a.art, a.title, it) } }
        }
    }
}

// ---- an album

/**
 * An album: its cover, name, artist (a press goes to the artist) and what it holds, then
 * its songs in the album's order, each with its number; an album of several discs says
 * where each disc starts.
 */
@Composable
fun MusicAlbumPage(albumId: String, bottomInset: Dp, onBack: () -> Unit, onOpenArtist: (id: String, name: String) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<AlbumDetail> = viewModel(key = "music-album:$albumId") {
        // (Often begun before the page opened; the same reading brings one kept on the phone up to date: RoxyApp.readAlbum.)
        ReadViewModel("the album", remembered = app.pages.rememberedAlbum(albumId)) { first -> checkNotNull(app.pages.ahead.read(app.pages.album(albumId), first)) }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    // On the phone whole, or the server away: the album as it is on the phone (OM-2; see shown).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val page = remember(state, away, kept, albumId) { shown(state, away, { kept.whole(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_ALBUM, albumId)) }) { kept.album(albumId) } }
    // Opened from a search, it is among the recent ones from now on, not from the press (SearchedMusic).
    val isShown = page.state is Read.Ready
    LaunchedEffect(albumId, isShown) { if (isShown) app.searched.shown("album", albumId) }
    tv.roxy.tv.ui.PageMarks(albumId, "songs" to isShown)
    MusicAlbumBody(page.state, bottomInset, onBack, onRetry = { vm.load() }, onOpenArtist, onPhone = page.onPhone, unread = page.unread)
}

/**
 * [onPhone]: the album as far as it is kept on the phone, the server away (a line says so, and it is not kept from here).
 * [unread]: the album as it is on the phone until the server has answered: whether it has a heart is not known yet.
 */
@Composable
internal fun MusicAlbumBody(state: Read<AlbumDetail>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onOpenArtist: (id: String, name: String) -> Unit = { _, _ -> }, onPhone: Boolean = false, unread: Boolean = false) {
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }, art = (state as? Read.Ready)?.value?.album?.art, banner = !titleWide()) { d ->
        val a = d.album
        val wide = titleWide()
        val discs = d.tracks.mapNotNull { it.disc }.distinct().size > 1
        val across = songsAcross()
        // Where its discs begin among its songs: each begins a line of its own.
        val starts = remember(d.tracks) { d.tracks.indices.filter { it == 0 || discs && d.tracks[it - 1].disc != d.tracks[it].disc } }
        val from = remember(a.id) { PlayedFrom.album(a.id) }
        val marked = rememberMarked(d.tracks, from)
        val keep = remember(a.id, a.title, a.art) { GroupRef(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_ALBUM, a.id), a.title, listOfNotNull(a.art)) }
        val kept = rememberKept(keep.key)
        val buttons = @Composable {
            PlayButtons(d.tracks, from, keep = keep.takeIf { !onPhone }, inHead = wide) {
                // Its place stays free until it is known: no empty heart that fills.
                if (unread) Spacer(Modifier.size(38.dp)) else HeartButton("album", a.id, a.favorite, a.title, size = 38.dp, glyph = 22.dp)
                PageMore(a.title, a.artist, from, d.tracks)
            }
        }
        LazyColumn(state = rememberSongList(across, starts), modifier = Modifier.fillMaxSize().testTag("music-album"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                PageHead(
                    a.art, a.title, a.artist,
                    facts = listOfNotNull(a.year?.toString(), plural(d.tracks.size, "song"), longDuration(d.tracks.sumOf { it.measuredMs ?: it.durationMs })).joinToString("  ·  "),
                    kept = kept?.let { (on, p) -> keptLine(on, p) },
                    onSecond = if (a.artistId.isNotEmpty()) ({ onOpenArtist(a.artistId, a.artist) }) else null,
                    buttons = buttons,
                )
            }
            if (onPhone) item(key = "away") { AwayNote(Modifier.padding(bottom = 6.dp)) }
            if (!wide) item(key = "play") { buttons() }
            starts.forEachIndexed { run, at ->
                // Where a disc starts, on an album of several.
                d.tracks.getOrNull(at)?.disc?.takeIf { discs }?.let { disc -> item(key = "disc$disc:$at") { DiscLine(disc) } }
                songLines((starts.getOrNull(run + 1) ?: d.tracks.size) - at, across, key = { SONG_KEY + d.tracks[at + it].id + ":" + (at + it) }) { k, row ->
                    SongRow(d.tracks, at + k, marked, from, lead = d.tracks[at + k].let { it.track?.toString() ?: (at + k + 1).toString() }, modifier = row)
                }
            }
        }
    }
}

@Composable
private fun DiscLine(disc: Int) {
    Text("Disc $disc", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = LocalMusicLook.current.soft, modifier = Modifier.padding(start = PhonePad + 4.dp, top = 8.dp, bottom = 10.dp))
}

// ---- an artist

/** An artist: their picture and name, their albums in a row (newest first), then the songs they are credited on, the most played first. */
@Composable
fun MusicArtistPage(artistId: String, bottomInset: Dp, onBack: () -> Unit, onOpenAlbum: (MusicAlbum) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<ArtistDetail> = viewModel(key = "music-artist:$artistId") { ReadViewModel("the artist") { app.api.music.artist(artistId) } }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    // The server away: the artist's songs and albums that are on the phone (OM-2).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val here = remember(away, kept, artistId) { if (away) kept.artist(artistId) else null }
    val shown = here != null || state is Read.Ready
    LaunchedEffect(artistId, shown) { if (shown) app.searched.shown("artist", artistId) }
    MusicArtistBody(here?.let { Read.Ready(it) } ?: state, bottomInset, onBack, onRetry = { vm.load() }, onOpenAlbum, onPhone = here != null)
}

@Composable
internal fun MusicArtistBody(state: Read<ArtistDetail>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onOpenAlbum: (MusicAlbum) -> Unit = {}, onPhone: Boolean = false) {
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton(round = true) }, art = (state as? Read.Ready)?.value?.artist?.art) { d ->
        val from = remember(d.artist.id) { PlayedFrom.artist(d.artist.id) }
        val across = songsAcross()
        val marked = rememberMarked(d.tracks, from)
        val wide = titleWide()
        val buttons = @Composable {
            PlayButtons(d.tracks, from, inHead = wide) {
                HeartButton("artist", d.artist.id, d.artist.favorite, d.artist.name, size = 46.dp)
                PageMore(d.artist.name, null, from, d.tracks)
            }
        }
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-artist"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                PageHead(d.artist.art, d.artist.name, null, round = true, facts = listOfNotNull(plural(d.tracks.size, "song"), d.albums.size.takeIf { it > 0 }?.let { plural(it, "album") }).joinToString("  ·  "), buttons = buttons)
            }
            if (onPhone) item(key = "away") { AwayNote(Modifier.padding(bottom = 6.dp)) }
            if (!wide) item(key = "play") { buttons() }
            if (d.albums.isNotEmpty()) item(key = "albums") { AlbumRow("Albums", d.albums, onOpenAlbum) }
            if (d.tracks.isNotEmpty()) {
                item(key = "songs-head") { RowHead("Songs", Icons.Outlined.MusicNote) }
                songs(across, d.tracks, from, marked)
            }
        }
    }
}

// ---- a genre

/** What a genre's page shows: its albums, oldest first, and its songs by artist. */
data class GenreDetail(val name: String, val albums: List<MusicAlbum>, val tracks: List<MusicTrack>)

@Composable
fun MusicGenrePage(name: String, bottomInset: Dp, onBack: () -> Unit, onOpenAlbum: (MusicAlbum) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<GenreDetail> = viewModel(key = "music-genre:$name") {
        ReadViewModel("the genre") {
            coroutineScope {
                val tracks = async { app.api.music.allTracks(TracksQuery(genre = name, sort = "artist")) }
                val albums = async { app.api.music.allAlbums(AlbumsQuery(genre = name, sort = "year")) }
                GenreDetail(name, albums.await(), tracks.await())
            }
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    // The server away: the genre's songs and albums that are on the phone (OM-2).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val here = remember(away, kept, name) { if (away) kept.genre(name).takeIf { it.second.isNotEmpty() }?.let { (albums, tracks) -> GenreDetail(name, albums, tracks) } else null }
    MusicGenreBody(name, here?.let { Read.Ready(it) } ?: state, bottomInset, onBack, onRetry = { vm.load() }, onOpenAlbum, onPhone = here != null)
}

@Composable
internal fun MusicGenreBody(name: String, state: Read<GenreDetail>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onOpenAlbum: (MusicAlbum) -> Unit = {}, onPhone: Boolean = false) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = {
        // A genre has no picture: its name is known already, the lists are not.
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = PhonePad).testTag("music-page-loading")) {
            Text(name, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Bone(Modifier.padding(top = 10.dp).width(150.dp).height(13.dp), shape = RoundedCornerShape(4.dp))
            SongsWaiting(6, Modifier.padding(top = 26.dp), gap = 8.dp)
        }
    }) { d ->
        val across = songsAcross()
        // A genre is not one thing that plays: its Play always starts its songs from the first.
        val marked = rememberMarked(d.tracks, null)
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-genre"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                Column(modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 22.dp)) {
                    Text(d.name, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(plural(d.tracks.size, "song"), d.albums.size.takeIf { it > 0 }?.let { plural(it, "album") }).joinToString("  ·  "), fontSize = 13.sp, color = look.soft, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (onPhone) item(key = "away") { AwayNote(Modifier.padding(bottom = 6.dp)) }
            item(key = "play") { PlayButtons(d.tracks, null) }
            if (d.albums.isNotEmpty()) item(key = "albums") { AlbumRow("Albums", d.albums, onOpenAlbum) }
            if (d.tracks.isNotEmpty()) {
                item(key = "songs-head") { RowHead("Songs", Icons.Outlined.MusicNote) }
                songs(across, d.tracks, null, marked)
            }
            if (d.tracks.isEmpty() && d.albums.isEmpty()) item(key = "none") {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("No song of this genre is in the library any more.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
