package tv.roxy.tv.ui.tv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.components.tapClick
import tv.roxy.tv.ui.phone.music.Collage
import tv.roxy.tv.ui.phone.music.collageCovers
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.CoverAsk
import tv.roxy.tv.ui.phone.music.LOOK_CHANGES_MS
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.MusicIcons
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.clock
import tv.roxy.tv.ui.phone.music.musicFont
import tv.roxy.tv.ui.phone.music.oneLine

/*
 * How the TV's music looks: the phone's music, for a screen across the room. The colours
 * are the phone's (MusicLook: one cover's colour for everything), so are the typeface, the
 * shapes and the line-drawn icons; the words are larger. What is the TV's own is how the
 * thing the remote is on is told from the rest: a button is filled with the look's pale
 * tone, a card or a row gets a frame of it and a lighter ground.
 */

/** The sizes of the words, as the phone's (MusicType) are told apart, for a screen across the room. */
object TvMusicType {
    val brand = 28.sp
    /** The name of the page: an album's, a list's. */
    val page = 28.sp
    /** The song that plays, on its page. */
    val playing = 25.sp
    /** Who it is by, under that. */
    val by = 17.sp
    val head = 18.sp
    /** A row's first line, a button. */
    val row = 16.sp
    val second = 14.5.sp
    /** The words of a small card. */
    val card = 14.sp
    val small = 13.sp
}

/** Where the music's side column begins and how wide it is; what it shows begins after it. */
internal object TvMusicDims {
    val SideStart = TvDims.RailWidth + 10.dp
    val SideWidth = 200.dp
    val PaneStart = SideStart + SideWidth + 18.dp
    val PaneEnd = 32.dp
    /** Between two tiles of a grid or a row, each with its frame's room: what is seen between their cards is this and two frames, across and down. */
    val Gap = 4.dp
    val Top = 26.dp
    /** The middle of the page's first line, wherever it is and whatever stands on it: the side list's name, a list's name and its buttons, the search's field, Home's first head. */
    val FirstLine = Top + 20.dp
    /** The frame about what the remote is on; its room is always kept, so nothing moves when it comes. */
    val Frame = 3.dp
    /** Between a head and the cards under it, their frame's room apart: the frame, when it comes, stands clear of the head and still nearer to it than to what is above. */
    val UnderHead = 8.dp
}

/**
 * A list, or a pane that ends in one, that Down never leaves: at its last row the remote stays there. (A TV scrolls a list to
 * its very end, so its last row stands above the foot of what is beside it, and Down went over to that: from the albums to
 * the song in the player at the left, where the next OK opened its page.)
 */
internal fun Modifier.endsBelow(): Modifier = focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Down) cancelFocusChange() } }.focusGroup()

/**
 * The music's colours for [content], made from [seed]: the phone's MusicColors without its
 * fade. (There each step of the fade makes a new look, and everything that reads it is
 * composed again; a phone does that in passing and a TV does not. Here the look changes
 * once, and only the page's ground fades to it: TvMusicPage.)
 */
@Composable
fun TvMusicColors(seed: Color = LocalMusicSeed.current, content: @Composable () -> Unit) {
    val look = remember(seed) { MusicLook(seed) }
    val font = musicFont(LocalContext.current)
    val words = androidx.compose.material3.LocalTextStyle.current
    val tvWords = androidx.tv.material3.LocalTextStyle.current
    CompositionLocalProvider(
        LocalMusicLook provides look,
        androidx.compose.material3.LocalTextStyle provides if (font == null) words else words.copy(fontFamily = font),
        androidx.tv.material3.LocalTextStyle provides if (font == null) tvWords else tvWords.copy(fontFamily = font),
        content = content,
    )
}

/**
 * A page of the TV's music: the look, and the page's ground, a breath of the colour at its
 * top. Another song's colour comes over a quarter of a second, in the drawing alone.
 */
@Composable
fun TvMusicPage(seed: Color = LocalMusicSeed.current, content: @Composable BoxScope.() -> Unit) {
    TvMusicColors(seed) {
        val look = LocalMusicLook.current
        val page = animateColorAsState(look.page, tween(LOOK_CHANGES_MS), label = "tv music page")
        val top = animateColorAsState(topOf(look), tween(LOOK_CHANGES_MS), label = "tv music top")
        Box(
            modifier = Modifier.fillMaxSize().drawBehind { drawRect(Brush.verticalGradient(0f to top.value, 0.62f to page.value)) },
            content = content,
        )
    }
}

/** The page's ground at its top: the page with a little of the colour in it; the shows' own black while nothing plays. */
internal fun topOf(look: MusicLook): Color = look.fill.copy(alpha = 0.16f * (1f - look.own)).compositeOver(look.page)

/** What a card or a row lies on while the remote is on it. */
internal fun lit(ground: Color): Color = Color.White.copy(alpha = 0.09f).compositeOver(ground)

/**
 * A card or a row that takes the remote: [ground] under it, and with the remote on it a
 * frame of the look's pale tone and a lighter ground. All of that is only drawn, so the
 * focus going along a row composes nothing (as TvCard; a tile composed takes the TV 4 to
 * 8 ms). [round]: the frame goes about a round picture as wide as the card, at its top.
 */
@Composable
fun TvMusicCard(
    onClick: () -> Unit, modifier: Modifier = Modifier, corner: Dp = 12.dp, ground: Color? = null, fade: Color? = null, round: Boolean = false,
    onFocused: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit,
) {
    val look = LocalMusicLook.current
    val focused = remember { mutableStateOf(false) }
    val focusedNow by rememberUpdatedState(onFocused)
    val clickNow by rememberUpdatedState(onClick)
    val tapped = remember { { clickNow() } }
    Box(
        modifier = modifier
            .onFocusChanged { val f = it.isFocused; if (f && !focused.value) focusedNow?.invoke(); focused.value = f }
            .okPress(true, onClick, onLongClick)
            .focusable()
            .drawWithContent {
                val w = TvMusicDims.Frame.toPx()
                val on = focused.value
                if (round) {
                    drawContent()
                    if (on) drawCircle(look.accent, radius = (size.width - w) / 2, center = Offset(size.width / 2, size.width / 2), style = Stroke(w))
                    return@drawWithContent
                }
                val inside = Size(size.width - 2 * w, size.height - 2 * w)
                val r = corner.toPx()
                if (ground != null && inside.minDimension > 0f) {
                    val from = if (on) lit(ground) else ground
                    if (fade == null) drawRoundRect(from, topLeft = Offset(w, w), size = inside, cornerRadius = CornerRadius(r))
                    else drawRoundRect(Brush.linearGradient(listOf(from, if (on) lit(fade) else fade), start = Offset(w, w), end = Offset(size.width - w, size.height - w)), topLeft = Offset(w, w), size = inside, cornerRadius = CornerRadius(r))
                }
                drawContent()
                if (on) drawRoundRect(look.accent, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(r + w / 2), style = Stroke(w))
            }
            .tapClick(tapped)
            .padding(TvMusicDims.Frame),
        content = content,
    )
}

/**
 * A button with words: a pill, filled with the look's pale tone while the remote is on it.
 * [strong]: the page's first button (Play), filled with the colour itself at rest.
 */
@Composable
fun TvMusicPill(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, strong: Boolean = false, height: Dp = 44.dp, says: String? = null,
    trailing: (@Composable RowScope.(Color) -> Unit)? = null,
) {
    val look = LocalMusicLook.current
    TvFocusable(
        onClick = onClick, modifier = modifier.semantics(mergeDescendants = true) { if (says != null) contentDescription = says },
        focusedBackground = look.accent, background = if (strong) look.fill else look.cardHigh, shape = RoundedCornerShape(50),
    ) { focused ->
        val ink = when { focused -> look.onAccent; strong -> look.onFill; else -> look.mid }
        Row(modifier = Modifier.height(height).padding(start = if (icon != null) 16.dp else 20.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.padding(end = 8.dp).size(20.dp))
            Text(text, color = ink, fontSize = TvMusicType.row, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            trailing?.invoke(this, ink)
        }
    }
}

/**
 * A round button: a picture alone, as the phone's player has them. Off they are all of one
 * tone; what is on ([on]) wears the colour and a small dot ([dot]: not a heart, which is
 * full then); the one the remote is on lies on a disc of the pale tone. [disc]: the play button, a disc of the colour with its glow.
 */
@Composable
fun TvMusicButton(icon: ImageVector, says: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false, size: Dp = 48.dp, disc: Boolean = false, ground: Boolean = false, dot: Boolean = true, onFocused: (() -> Unit)? = null) {
    val look = LocalMusicLook.current
    val glow = if (disc) Modifier.drawBehind {
        val r = this.size.minDimension * 0.82f
        drawCircle(Brush.radialGradient(listOf(look.glow.copy(alpha = 0.55f), look.glow.copy(alpha = 0f)), radius = r), radius = r)
    } else Modifier
    TvFocusable(onClick = onClick, modifier = modifier.then(glow).semantics { contentDescription = says }, focusedBackground = look.accent, background = if (ground) look.cardHigh else Color.Transparent, shape = CircleShape, onFocused = onFocused) { focused ->
        Box(
            modifier = Modifier.size(size).then(if (disc && !focused) Modifier.background(Brush.linearGradient(listOf(look.disc, look.fill))).border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            val ink = when { focused -> look.onAccent; disc -> look.onFill; on -> look.accent; else -> look.mid }
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(size * (if (disc) 0.46f else 0.52f)))
            if (on && dot) Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp).background(ink, CircleShape).testTag("button-on"))
        }
    }
}

/** A head over a row or a part of a list: its picture, its name, and how many there are. */
@Composable
fun TvMusicHead(title: String, icon: ImageVector?, modifier: Modifier = Modifier, count: String? = null) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, contentDescription = null, tint = look.accent.copy(alpha = 0.85f), modifier = Modifier.padding(end = 9.dp).size(22.dp))
        Text(title, color = look.text, fontSize = TvMusicType.head, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (count != null) Text("  •  $count", color = look.soft, fontSize = TvMusicType.head, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** What a page says in the place of its list: that it is empty, what went wrong. */
@Composable
fun TvMusicSays(text: String, modifier: Modifier = Modifier) {
    Text(text, color = LocalMusicLook.current.soft, fontSize = TvMusicType.row, lineHeight = 23.sp, modifier = modifier.padding(horizontal = 6.dp, vertical = 14.dp))
}

/** A word in a cover's corner: a song's place, how long ago it was heard. */
@Composable
internal fun BoxScope.CornerMark(text: String, corner: Dp) {
    val look = LocalMusicLook.current
    Text(
        text, color = look.text, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
        modifier = Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(bottomStart = 7.dp, topEnd = corner)).background(look.card.copy(alpha = 0.88f)).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** The song that plays, said on its cover: the play sign on a veil, where the eye already is. */
@Composable
internal fun BoxScope.PlaysMark(tag: String, size: Dp) {
    val look = LocalMusicLook.current
    Box(modifier = Modifier.align(Alignment.Center).size(size).clip(CircleShape).background(look.page.copy(alpha = 0.72f)).testTag(tag), contentAlignment = Alignment.Center) {
        Icon(MusicIcons.Play, contentDescription = "Playing", tint = look.accent, modifier = Modifier.size(size * 0.56f))
    }
}

/** A song as a row of a list, as high as this. */
internal val TvSongRowHeight = 62.dp

/** The cover in a row [height] high. */
internal fun songCover(height: Dp): Dp = height - TvMusicDims.Frame * 2 - 8.dp

/**
 * A song as a row of a list: its cover (with its place in the corner, where it has one
 * worth saying), its name over its artist, a heart when it has one, its length. The song
 * that plays lies on the colour, as on the phone.
 */
@Composable
fun TvSongRow(
    track: MusicTrack, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, onFocused: (() -> Unit)? = null,
    mark: String? = null, liked: Boolean = false, height: Dp = TvSongRowHeight, line: String = track.artist, tag: String = "music-row", playsTag: String = "row-plays",
) {
    val look = LocalMusicLook.current
    TvMusicCard(
        onClick = onClick, onLongClick = onLongClick, onFocused = onFocused, ground = if (playing) look.fill else look.row, fade = if (playing) look.fillEnd else null,
        modifier = modifier.testTag(tag),
    ) {
        val cover = songCover(height)
        Row(modifier = Modifier.height(height - TvMusicDims.Frame * 2).padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Cover(track.art, track.title, cover, shape = MusicShape.smallCover)
                if (playing) PlaysMark(playsTag, 28.dp) else if (mark != null) CornerMark(mark, 8.dp)
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(track.title, color = if (playing) look.onFill else look.text, fontSize = TvMusicType.row, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(20.sp))
                Text(line, color = look.soft, fontSize = TvMusicType.second, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(17.sp))
            }
            if (liked) Icon(MusicIcons.HeartFull, contentDescription = "Liked", tint = if (playing) look.onFill else look.accent, modifier = Modifier.padding(start = 10.dp).size(15.dp))
            Text(clock(track.measuredMs ?: track.durationMs), color = look.soft, fontSize = TvMusicType.second, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** How a tile is drawn: a song's small card, a cover with its words, an artist's circle, a mix's stack, a song as a row, a genre's name. */
enum class TileForm { Song, Cover, Round, Mix, Row, Name }

/** The form a tile has where nothing else is said. */
internal fun formOf(tile: MusicTile): TileForm = when {
    tile.radio != null -> TileForm.Mix
    tile.round -> TileForm.Round
    else -> TileForm.Cover
}

/** A tile's picture: a playlist's is made of its songs' covers, the liked songs' is a heart. */
@Composable
private fun TilePicture(tile: MusicTile, size: Dp, shape: androidx.compose.ui.graphics.Shape) {
    val look = LocalMusicLook.current
    when {
        tile.arts.isNotEmpty() -> Collage(tile.arts, tile.title, size, shape = shape)
        tile.key == LikedTile.key -> Box(modifier = Modifier.size(size).clip(shape).background(Brush.linearGradient(listOf(look.disc, look.fill))), contentAlignment = Alignment.Center) {
            Icon(MusicIcons.HeartFull, contentDescription = null, tint = look.onFill, modifier = Modifier.size(size * 0.4f))
        }
        // (A suggestion keeps its own picture when its song arrives: the tile does not blink as it becomes the library's.)
        else -> Cover(tile.art, tile.title, size, shape = shape, suggested = tile.card != null)
    }
}

/** How wide the picture of a tile is, in a tile of [form] that is [width] wide with its frame's room (a genre's has none). */
internal fun pictureSide(form: TileForm, width: Dp): Dp = when (form) {
    TileForm.Row -> songCover(TvSongRowHeight)
    TileForm.Name -> 0.dp
    TileForm.Round -> width - TvMusicDims.Frame * 2 - 8.dp
    else -> width - TvMusicDims.Frame * 2 - 10.dp
}

/** The covers a tile draws, for what fetches them before the tile is there (CoversAhead). A suggestion's picture is the source's and is not fetched ahead. */
internal fun tileCovers(tile: MusicTile, form: TileForm, width: Dp): List<CoverAsk> {
    val side = pictureSide(form, width)
    return when {
        form == TileForm.Name || tile.card != null -> emptyList()
        tile.arts.isNotEmpty() -> collageCovers(tile.arts, side)
        else -> listOfNotNull(tile.art?.let { CoverAsk(it, side) })
    }
}

/**
 * A tile, [width] wide with its frame's room: its cover, its name and a line under it, on a
 * card of the look. [form]: see [TileForm].
 */
@Composable
fun TvMusicTile(tile: MusicTile, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = 150.dp, form: TileForm = formOf(tile), onLongClick: (() -> Unit)? = null, onFocused: (() -> Unit)? = null, liked: Boolean = false) {
    val look = LocalMusicLook.current
    val tagged = modifier.testTag("music-tile")
    val inside = width - TvMusicDims.Frame * 2
    val first = if (playing) look.accent else look.text
    when (form) {
        TileForm.Row -> {
            val track = tile.track
            if (track != null) TvSongRow(track, playing, onClick, modifier, onLongClick, onFocused, liked = liked, tag = "music-tile", playsTag = "tile-plays")
        }
        TileForm.Name -> TvMusicCard(onClick, tagged, ground = look.card, onFocused = onFocused, onLongClick = onLongClick) {
            Column(modifier = Modifier.size(inside, 62.dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center) {
                Text(tile.title, color = look.text, fontSize = TvMusicType.row, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(21.sp))
                Text(tile.line, color = look.soft, fontSize = TvMusicType.second, lineHeight = 17.sp, maxLines = 1, modifier = Modifier.oneLine(17.sp))
            }
        }
        TileForm.Round -> TvMusicCard(onClick, tagged, round = true, onFocused = onFocused, onLongClick = onLongClick) {
            Column(modifier = Modifier.size(inside, inside + 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(modifier = Modifier.size(inside).clip(CircleShape).background(look.card).padding(4.dp)) { TilePicture(tile, pictureSide(form, width), CircleShape) }
                Text(tile.title, color = look.text, fontSize = TvMusicType.card, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 7.dp).oneLine(18.sp))
                Text(tile.line, color = look.soft, fontSize = TvMusicType.small, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.oneLine(16.sp))
            }
        }
        TileForm.Mix -> TvMusicCard(onClick, tagged, onFocused = onFocused, onLongClick = onLongClick) {
            // The cover on two more behind it: many songs, not one album.
            Column(modifier = Modifier.padding(horizontal = 5.dp)) {
                val side = pictureSide(form, width)
                Box(modifier = Modifier.padding(top = 5.dp).size(side, side + 9.dp)) {
                    Box(modifier = Modifier.align(Alignment.TopCenter).size(side - 34.dp, 24.dp).clip(RoundedCornerShape(10.dp)).background(look.cardHigh))
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp).size(side - 18.dp, 24.dp).clip(RoundedCornerShape(10.dp)).background(lit(look.cardHigh)))
                    Box(modifier = Modifier.align(Alignment.BottomCenter).size(side)) {
                        TilePicture(tile, side, MusicShape.cover)
                        Box(modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(34.dp).clip(CircleShape).background(look.page.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                            Icon(MusicIcons.Play, contentDescription = null, tint = look.text, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                TileWords(tile, first, side)
            }
        }
        TileForm.Song, TileForm.Cover -> TvMusicCard(onClick, tagged, ground = look.card, onFocused = onFocused, onLongClick = onLongClick) {
            Column(modifier = Modifier.padding(5.dp)) {
                val side = pictureSide(form, width)
                Box {
                    TilePicture(tile, side, MusicShape.smallCover)
                    if (playing) PlaysMark("tile-plays", 44.dp)
                    if (tile.mark != null) CornerMark(tile.mark, 8.dp)
                }
                TileWords(tile, first, side)
            }
        }
    }
}

/** The words under a tile's cover, as wide as that ([wide]); a suggestion's third line says why it is suggested, or how its get stands. */
@Composable
private fun TileWords(tile: MusicTile, first: Color, wide: Dp) {
    val look = LocalMusicLook.current
    Text(tile.title, color = first, fontSize = TvMusicType.card, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(wide).padding(start = 3.dp, end = 3.dp, top = 6.dp).oneLine(18.sp))
    Text(tile.line, color = look.soft, fontSize = TvMusicType.small, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(wide).padding(start = 3.dp, end = 3.dp, bottom = 3.dp).oneLine(16.sp))
    if (tile.note != null) Text(
        tile.note, color = if (tile.noted) look.accent else look.soft, fontSize = TvMusicType.small, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.width(wide).padding(start = 3.dp, end = 3.dp, bottom = 3.dp).oneLine(16.sp).testTag("tile-note"),
    )
}
