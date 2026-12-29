package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.Collage
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.CoverAsk
import tv.roxy.tv.ui.phone.music.CoversAhead
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.MusicIcons
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.clock
import tv.roxy.tv.ui.phone.music.markedRow
import tv.roxy.tv.ui.phone.music.onScreen
import tv.roxy.tv.ui.phone.music.pausesHere
import tv.roxy.tv.ui.phone.music.plural
import tv.roxy.tv.ui.phone.music.press
import tv.roxy.tv.ui.phone.music.rememberCoverSeed

/*
 * One thing made of songs on the TV: an album, an artist, a playlist, the liked songs, a
 * genre. At the left what it is and its buttons, at the right its songs, in its own
 * cover's colour, as the phone's page of it is.
 */

/** A heart that can be pressed: what it is on, and what the server said of it when it was read. */
class HeartOf(val kind: String, val id: String, val loaded: Boolean)

/** An album, an artist, a playlist, the liked songs, a genre: what its page shows. */
class TvSongs(
    val title: String, val line: String, val tracks: List<MusicTrack>,
    val art: String? = null, val arts: List<String> = emptyList(), val round: Boolean = false,
    /** What it is, when it is one thing a queue can be said to come from. */
    val from: PlayedFrom? = null,
    val heart: HeartOf? = null,
    /** An artist's albums: a row of them stands over the songs. */
    val albums: List<MusicAlbum> = emptyList(),
)

internal fun says(vararg parts: String?): String = parts.filter { !it.isNullOrEmpty() }.joinToString("  ·  ")
private fun lengthOf(tracks: List<MusicTrack>): String = clock(tracks.sumOf { it.measuredMs ?: it.durationMs })

private fun songsOf(d: AlbumDetail) = TvSongs(
    d.album.title, says(d.album.artist, d.album.year?.toString(), plural(d.tracks.size, "song"), lengthOf(d.tracks)), d.tracks,
    art = d.album.art, from = PlayedFrom.album(d.album.id), heart = HeartOf("album", d.album.id, d.album.favorite),
)

/** Reads what [route] names. Null: a route that is no thing made of songs. */
suspend fun readSongs(route: Route, music: MusicBrowse): TvSongs? = when (route) {
    is Route.MusicAlbum -> songsOf(music.album(route.id))
    is Route.MusicArtist -> music.artist(route.id).let { d ->
        TvSongs(
            d.artist.name, says(plural(d.tracks.size, "song"), lengthOf(d.tracks)), d.tracks, art = d.artist.art, round = true,
            from = PlayedFrom.artist(d.artist.id), heart = HeartOf("artist", d.artist.id, d.artist.favorite), albums = d.albums,
        )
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
    var asked by remember(route) { mutableIntStateOf(0) }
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
    // The page wears its own cover's colour, as the phone's page of an album does; until that is known, the music's.
    val songs = (state as? Shown.Ready)?.data
    val own = rememberCoverSeed(songs?.art ?: songs?.arts?.firstOrNull())
    TvMusicPage(own ?: LocalMusicSeed.current) {
        when (val s = state) {
            Shown.Reading -> SongsWait(round = route is Route.MusicArtist)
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
}

/** What a list of songs is drawn of: its songs ([track] at [at]), the heads between them, an artist's row of albums. */
internal class SongLine(val key: String, val at: Int = -1, val track: MusicTrack? = null, val head: String? = null, val albums: Boolean = false)

/**
 * A page's list, line by line: an artist's albums first, over the songs; an album of
 * several discs with a head for each. A line's key names its song and not its place, so a
 * page read again behind itself keeps the remote on the song it is on.
 */
internal fun songLines(songs: TvSongs): List<SongLine> = buildList {
    if (songs.albums.isNotEmpty()) {
        add(SongLine("#albums", albums = true))
        add(SongLine("#songs", head = "Songs"))
    }
    val discs = songs.from?.kind == "album" && songs.tracks.mapNotNull { it.disc }.distinct().size > 1
    val seen = HashMap<String, Int>()
    songs.tracks.forEachIndexed { i, t ->
        if (discs && t.disc != null && t.disc != songs.tracks.getOrNull(i - 1)?.disc) add(SongLine("#disc$i", head = "Disc " + t.disc))
        // (A song that is in a playlist twice is two rows of it: the playlist's own word for each, else a count.)
        val nth = seen.merge(t.id, 1, Int::plus) ?: 1
        add(SongLine("row/" + (t.entryId?.let { "e$it" } ?: if (nth == 1) t.id else t.id + "#" + nth), at = i, track = t))
    }
}

/** Where focus goes when it enters a list of songs from its side: the row it was last on while that shows, else the song that plays, else the first row showing. */
internal fun rowTarget(list: LazyListState, last: String?, marked: String?): String? {
    val onScreen = list.layoutInfo.visibleItemsInfo.map { it.key.toString() }.filter { !it.startsWith("#") }
    return when {
        last in onScreen -> last
        marked in onScreen -> marked
        else -> onScreen.firstOrNull()
    }
}

/** This menu with the picture of what it is about in its head. */
internal fun SheetAsk.about(art: String?): SheetAsk = if (art == null) this else SheetAsk(title, subtitle, entries, art = art, suggested = suggested, note = note)

/** Where the page's two halves stand. */
private val SongsStart = 48.dp
private val SongsSide = 268.dp
private val SongsEnd = TvMusicDims.PaneEnd
private val SongsTop = 38.dp

@Composable
fun TvMusicSongsBody(songs: TvSongs, now: NowPlaying, hands: TvMusicHands) {
    val look = LocalMusicLook.current
    val memory = rememberFocusMemory()
    val list = rememberLazyListState()
    val lines = remember(songs) { songLines(songs) }
    val lastRow = remember { arrayOf(memory.key?.takeIf { it.startsWith("row/") }) }
    val albums = remember { AlbumPlace(memory.key?.takeIf { it.startsWith("album/") }) }
    val lastButton = remember { arrayOf("play") }
    val marked = markedRow(songs.tracks, now, songs.from)
    val markedKey = lines.firstOrNull { it.at == marked && it.track != null }?.key
    val pauses = pausesHere(now, songs.from)
    // The page's first focus is its Play; coming back to it (from what plays), the row or button it was left on.
    LaunchedEffect(Unit) { retryEachFrame("music: a page of songs") { memory.restore("play") } }
    val toList = { rowTarget(list, lastRow[0], markedKey)?.let(memory::requester) ?: FocusRequester.Cancel }
    val toButtons = { memory.requester(lastButton[0]) }
    val version = hands.hearts?.version?.collectAsStateWithLifecycle()
    Row(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(start = SongsStart, top = SongsTop).width(SongsSide).fillMaxHeight()) {
            val shape = if (songs.round) CircleShape else MusicShape.cover
            if (songs.arts.isNotEmpty()) Collage(songs.arts, songs.title, AlbumCoverSize, shape = shape) else Cover(songs.art, songs.title, AlbumCoverSize, shape = shape, modifier = Modifier.testTag("songs-cover"))
            Text(songs.title, color = look.text, fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp))
            Text(songs.line, color = look.soft, fontSize = TvMusicType.card, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
            // The page's buttons: Down from any of them is the list, as Right is from the last.
            val heart = songs.heart?.takeIf { hands.hearts != null }
            val buttons = buildList {
                if (songs.tracks.isNotEmpty()) { add("play"); add("shuffle") }
                if (heart != null) add("heart")
                if (songs.tracks.isNotEmpty() && hands.menus != null) add("more")
            }
            fun button(key: String) = Modifier.focusKey(memory, key).onFocusChanged { if (it.isFocused) lastButton[0] = key }.focusProperties {
                up = FocusRequester.Cancel
                down = toList()
                if (key == buttons.first()) left = FocusRequester.Cancel
                if (key == buttons.last()) right = toList()
            }.testTag("songs-$key")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if ("play" in buttons) {
                    TvMusicPill(
                        if (pauses) "Pause" else "Play", { if (songs.from != null && now.from == songs.from) hands.player.toggle() else hands.player.play(songs.tracks, 0, songs.from) },
                        icon = if (pauses) MusicIcons.Pause else MusicIcons.Play, strong = true, modifier = button("play"),
                    )
                    TvMusicButton(MusicIcons.Shuffle, "Shuffle", { hands.player.shuffle(songs.tracks, songs.from) }, size = 44.dp, ground = true, modifier = button("shuffle"))
                }
                if (heart != null && hands.hearts != null) {
                    val on = remember(version?.value, heart) { hands.hearts.isOn(heart.kind, heart.id, heart.loaded) }
                    TvMusicButton(if (on) MusicIcons.HeartFull else MusicIcons.Heart, if (on) "Liked" else "Like", { hands.hearts.toggle(heart.kind, heart.id, heart.loaded) }, on = on, dot = false, size = 44.dp, ground = true, modifier = button("heart"))
                }
                if ("more" in buttons) TvMusicButton(MusicIcons.More, "More", {
                    hands.menus?.let { m -> hands.sheet.show(m.songsOf(songs.title, songs.line, songs.from, play = false) { songs.tracks }.about(songs.art ?: songs.arts.firstOrNull())) }
                }, size = 44.dp, ground = true, modifier = button("more"))
            }
        }
        if (songs.tracks.isEmpty()) TvMusicSays("No songs here yet.", modifier = Modifier.padding(start = 24.dp, top = SongsTop))
        else {
            val firstSong = lines.firstOrNull { it.track != null }?.key
            CoversAhead(lines, lines.size, reach = linesOnScreen(TileForm.Row), shows = { list.onScreen }) { i -> listOfNotNull(lines.getOrNull(i)?.track?.art?.let { CoverAsk(it, songCover(TvSongRowHeight)) }) }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().endsBelow().testTag("songs-list"), contentPadding = PaddingValues(
                // What stands first begins where the cover does: a song's card, or a head's words.
                start = 24.dp, top = if (lines.first().track != null) SongsTop - TvMusicDims.Frame else SongsTop - 10.dp, bottom = 32.dp,
            )) {
                items(lines, key = { it.key }, contentType = { if (it.track != null) 0 else if (it.albums) 1 else 2 }) { l ->
                    if (l.albums) {
                        AlbumsRow(songs.albums, hands, memory, albums, left = toButtons, down = { firstSong?.let(memory::requester) ?: FocusRequester.Cancel })
                        return@items
                    }
                    val track = l.track
                    if (track == null) {
                        TvMusicHead(l.head.orEmpty(), if (l.key == "#songs") Icons.Outlined.MusicNote else null, modifier = Modifier.padding(start = 4.dp, top = if (l.at < 0) 6.dp else 0.dp, bottom = TvMusicDims.UnderHead))
                        return@items
                    }
                    val liked = hands.hearts != null && remember(version?.value, track) { hands.hearts.isOn("track", track.id, track.favorite) }
                    TvSongRow(
                        track, playing = l.at == marked, mark = (l.at + 1).toString(), liked = liked,
                        // On an artist's page every row says the artist: the album tells more.
                        line = if (songs.from?.kind == "artist") track.album?.takeIf { it.isNotEmpty() } ?: track.artist else track.artist,
                        onClick = { hands.player.press(songs.tracks, l.at, marked, songs.from) },
                        onLongClick = { hands.menus?.let { hands.sheet.show(it.song(track)) } },
                        modifier = Modifier.padding(end = SongsEnd, bottom = 2.dp).fillMaxWidth().focusKey(memory, l.key).onFocusChanged { if (it.isFocused) lastRow[0] = l.key }.focusProperties {
                            left = toButtons()
                            if (l.key == firstSong) up = if (songs.albums.isEmpty()) FocusRequester.Cancel else albums.target()?.let(memory::requester) ?: FocusRequester.Default
                        },
                    )
                }
            }
        }
    }
}

/** The cards of an artist's albums that are there right now, and the one the remote was on last ([last]): the focus can only be sent to one of these. */
private class AlbumPlace(var last: String?) {
    val composed = LinkedHashSet<String>()
    fun target(): String? = last?.takeIf { it in composed } ?: composed.firstOrNull()
}

/** An artist's albums, over their songs. */
@Composable
private fun AlbumsRow(albums: List<MusicAlbum>, hands: TvMusicHands, memory: FocusMemory, place: AlbumPlace, left: () -> FocusRequester, down: () -> FocusRequester) {
    val tiles = remember(albums) { albums.map(::albumTile).distinctBy { it.key } }
    val pages = tv.roxy.tv.ui.pages()
    Column {
        TvMusicHead("Albums", Icons.Outlined.Album, modifier = Modifier.padding(start = 4.dp, bottom = TvMusicDims.UnderHead), count = tiles.size.toString())
        LazyRow(modifier = Modifier.fillMaxWidth().testTag("songs-albums"), horizontalArrangement = Arrangement.spacedBy(TvMusicDims.Gap), contentPadding = PaddingValues(end = SongsEnd)) {
            itemsIndexed(tiles, key = { _, t -> t.key }) { i, tile ->
                val key = "album/" + tile.key.removePrefix("album:")
                DisposableEffect(key) { place.composed += key; onDispose { place.composed -= key } }
                TvMusicTile(
                    tile, playing = false, width = 140.dp, onClick = { tile.open?.let(hands.open) }, onLongClick = if (holds(tile, hands)) ({ holdTile(tile, hands) }) else null,
                    modifier = Modifier.focusKey(memory, key).onFocusChanged { if (it.isFocused) { place.last = key; pages?.ahead?.rest(pages.at(tile.open)) } }.focusProperties {
                        up = FocusRequester.Cancel
                        this.down = down()
                        if (i == 0) this.left = left()
                        if (i == tiles.lastIndex) right = FocusRequester.Cancel
                    },
                )
            }
        }
    }
}

/** A page of songs being read: the places of its cover, its words and its rows, standing still. */
@Composable
private fun SongsWait(round: Boolean) {
    val look = LocalMusicLook.current
    Box(
        modifier = Modifier.fillMaxSize().testTag("music-reading").drawBehind {
            val side = AlbumCoverSize.toPx()
            val x = SongsStart.toPx()
            var y = SongsTop.toPx()
            if (round) drawCircle(look.card, radius = side / 2, center = Offset(x + side / 2, y + side / 2)) else drawRoundRect(look.card, topLeft = Offset(x, y), size = Size(side, side), cornerRadius = CornerRadius(14.dp.toPx()))
            y += side + 24.dp.toPx()
            for ((wide, high) in listOf(180.dp to 22.dp, 140.dp to 14.dp)) {
                drawRoundRect(look.card, topLeft = Offset(x, y), size = Size(wide.toPx(), high.toPx()), cornerRadius = CornerRadius(high.toPx() / 2))
                y += high.toPx() + 12.dp.toPx()
            }
            val from = (SongsStart + SongsSide + 27.dp).toPx()
            val row = TvSongRowHeight.toPx()
            y = SongsTop.toPx()
            while (y < size.height) {
                drawRoundRect(look.row, topLeft = Offset(from, y), size = Size(size.width - from - (SongsEnd + TvMusicDims.Frame).toPx(), row - 6.dp.toPx()), cornerRadius = CornerRadius(12.dp.toPx()))
                y += row + 2.dp.toPx()
            }
        },
    )
}
