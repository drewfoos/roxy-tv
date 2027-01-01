@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package tv.roxy.tv.ui.phone.music

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PageMenu
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.Tab
import tv.roxy.tv.ui.phone.WitchHat
import tv.roxy.tv.ui.profiles.AvatarCircle

/* The pieces the music side's pages are made of. They take their colours from LocalMusicLook. */

/** "3:07", "1:02:45". */
fun clock(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 500) / 1000
    val h = s / 3600
    val m = s % 3600 / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** "1 song", "816 songs". */
fun plural(n: Int, one: String): String = "%,d %s".format(n, if (n == 1) one else one + "s")

/**
 * What every tile of the music side does under a finger: it lights up a little, and
 * goes back. Nothing moves or shrinks and no ring spreads (the reference's way: a flat
 * light, no ripple). The same on a song, an album, an artist and a playlist, so no kind
 * of tile feels more alive than another. No [onClick]: the tile is only looked at.
 */
const val PRESS_LIGHT = 0.08f

/** See [PRESS_LIGHT]. */
fun Modifier.tile(onClick: (() -> Unit)?): Modifier = tile(onClick, onHold = null)

/** A tile that also answers being held down ([onHold]: a song's menu), with a small knock of the phone. */
fun Modifier.tile(onClick: (() -> Unit)?, onHold: (() -> Unit)?): Modifier = if (onClick == null) this else composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val lit by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 60 else 200), label = "tile press")
    // Lit only where the tile is drawn (its rounded corners stay as they are); the layer of its own is there only while it is lit.
    graphicsLayer { compositingStrategy = if (lit > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
        .drawWithContent {
            drawContent()
            if (lit > 0f) drawRect(Color.White.copy(alpha = PRESS_LIGHT * lit), blendMode = BlendMode.SrcAtop)
        }
        .then(
            if (onHold == null) Modifier.clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            else {
                val knock = LocalHapticFeedback.current
                Modifier.combinedClickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick, onLongClick = { knock.performHapticFeedback(HapticFeedbackType.LongPress); onHold() })
            },
        )
}

/**
 * A cover: the picture when there is one, a note on a card when there is none. [art] is the
 * picture's name (MusicApi.artUrl), or, of a [suggested] thing the library does not have,
 * the key of the server's copy of its picture (MusicApi.discoverArtUrl).
 */
@Composable
fun Cover(art: String?, name: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = MusicShape.cover, suggested: Boolean = false) {
    val look = LocalMusicLook.current
    val music = RoxyApp.get(LocalContext.current).api.music
    val (url, under) = if (suggested) ArtFrom(music.discoverArtUrl(art, widthPx(size))) else rememberArt(art, widthPx(size))
    Box(modifier = modifier.size(size).clip(shape).background(look.cardHigh), contentAlignment = Alignment.Center) {
        if (url == null) Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = look.soft, modifier = Modifier.size(size * 0.42f))
        else RoxyImage(url, name, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0, under = under)
    }
}

/**
 * A playlist's cover, made of the pictures of its first songs: four as a square of four,
 * fewer as the first one alone (two or three would leave a hole or show one twice).
 */
@Composable
fun Collage(art: List<String>, name: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = MusicShape.cover) {
    if (art.size < 4) {
        Cover(art.firstOrNull(), name, size, modifier, shape)
        return
    }
    Column(modifier = modifier.size(size).clip(shape)) {
        for (row in 0..1) Row {
            for (col in 0..1) Cover(art[row * 2 + col], name, size / 2, shape = RoundedCornerShape(0.dp))
        }
    }
}

/** A row's heading: an icon, its name in the weight of a head, and an arrow at the right when there is more behind it. */
@Composable
fun RowHead(title: String, icon: ImageVector, modifier: Modifier = Modifier, /** How many it heads, said after its name ("Albums • 3"). */ count: Int? = null, onSeeAll: (() -> Unit)? = null) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad - 8.dp, bottom = 10.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = look.accent.copy(alpha = 0.8f), modifier = Modifier.size(24.dp))
        // The words take all the room there is, so the arrow stands at the row's end whatever the words' length.
        // (The name had half the room at most and a gap the other half: the arrow stood where a short name's half ended.)
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp))
            if (count != null) Text("  \u2022  $count", fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.soft, maxLines = 1)
        }
        if (onSeeAll != null) Box(
            modifier = Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onSeeAll).semantics { contentDescription = "See all" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = look.soft, modifier = Modifier.size(20.dp)) }
    }
}

/**
 * A square tile of a sideways row: the cover, a name and a line under it. [round]: an
 * artist's (a circle, the words in the middle). [cover] draws the picture at the tile's width.
 */
@Composable
fun SquareTile(title: String, subtitle: String, width: Dp, modifier: Modifier = Modifier, round: Boolean = false, onClick: (() -> Unit)? = null, onHold: (() -> Unit)? = null, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    if (round) {
        // An artist: no card, the picture in a thin ring, the name under its middle.
        Column(modifier = modifier.width(width).tile(onClick, onHold), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(modifier = Modifier.size(width).clip(CircleShape).background(look.card.copy(alpha = 0.63f)).padding(ROUND_RING / 2)) { cover(width - ROUND_RING) }
            Text(title, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).oneLine(15.sp))
            Text(subtitle, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.oneLine(15.sp))
        }
        return
    }
    // Anything else: a card with the cover across its top and its words inside it.
    Column(modifier = modifier.width(width).tile(onClick, onHold).clip(MusicShape.card).background(look.card)) {
        cover(width)
        Text(title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp).oneLine(17.sp))
        // The second line keeps its place when it is empty, so every tile of a row is as tall.
        Text(subtitle, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 7.dp).oneLine(15.sp))
    }
}

/** A small wide tile: a cover at the left and a name, for the things last played at the top of Home. */
@Composable
fun QuickTile(title: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.height(QuickTileHeight).tile(onClick).clip(MusicShape.cover).background(look.card), verticalAlignment = Alignment.CenterVertically) {
        cover(QuickTileHeight)
        Text(title, fontSize = MusicType.medium, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
    }
}

val QuickTileHeight = 56.dp

/** A song's row is this tall (its cover's 70 and 4 over and under it), and rows lie this far apart: the page shows between them. */
val SongRowHeight = 78.dp

/** The cover in a song's row. */
internal val SongRowCover = 70.dp

/** What the thin ring about an artist's picture takes of its width, both sides. */
internal val ROUND_RING = 6.dp
val SongRowGap = 4.dp

/**
 * The head of a tab of the music's side: a bar of its own across the screen's top, in the
 * bottom bar's colour, with the hat, what the tab puts in the name's place ([middle]) and
 * the way to the search. The reference's top bar is such a bar: the page under it begins
 * at a clear edge (its Home's large name stands under that edge, not in the bar).
 */
@Composable
fun MusicTopBar(title: String, search: Boolean = true, middle: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null) {
    val look = LocalMusicLook.current
    Box(modifier = Modifier.fillMaxWidth().background(look.bar).statusBarsPadding().testTag("music-top")) {
        tv.roxy.tv.ui.phone.TabHeader(title, onSearch = if (search) LocalMusicSearch.current else null, cast = false, middle = middle, glass = MusicIcons.Search)
    }
}

/** How far a song row's figures stand over its middle, and its heart's middle under it: the two are one group, 4 dp apart. */
val HEART_GROUP_UP = (-11).dp
val HEART_GROUP_DOWN = 10.dp

/** What opens the music's search from a tab's head (the picture at its right); null where there is no such tab to go to (a drawing, a test). */
val LocalMusicSearch = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/** How wide what is pressed is, for the small things at a song row's end (its heart, its menu): a thumb's width. */
val SongRowTouch = 44.dp

/** A song's row in a list: nothing at its sides, and the gap under it. */
fun Modifier.songRow(): Modifier = padding(bottom = SongRowGap)

/** A song's third line: its album, and its year when it has one. */
fun albumLine(track: MusicTrack): String = listOfNotNull(track.album?.takeIf { it.isNotEmpty() }, track.year?.toString()).joinToString("  \u2022  ")

/**
 * A song as a row of a list: a band right across the page, not a rounded card (the
 * reference's way: only covers, cards and buttons are rounded). Its cover fills the
 * band's height; beside it the title, the artist and the album with its year; at the
 * end how long it is over its heart ([heart]: not where the row has other things there,
 * as in the queue), then three dots for its menu where it has one ([onMore]). [lead]:
 * its place (in an album, in a chart), a small mark in the cover's corner.
 *
 * [current]: it is the song in the player. Its whole band takes the colour, fading
 * towards its end, its words turn white and its cover draws back a little; [playing]:
 * and it plays just now (said to a screen reader; nothing more is drawn for it).
 */
@Composable
fun TrackCard(
    track: MusicTrack, modifier: Modifier = Modifier, lead: String? = null, current: Boolean = false, playing: Boolean = false, heart: Boolean = true, onMore: (() -> Unit)? = null,
    /** It lies in a card of its own (a row of the queue): it has no band behind it, only its words and its cover. */
    plain: Boolean = false,
    /** What holding the row down does: its menu, as its three dots do, unless something else is said. */
    onHold: (() -> Unit)? = onMore,
    onClick: (() -> Unit)? = null,
) {
    val look = LocalMusicLook.current
    val strong = if (current) look.onFill else look.mid
    val soft = if (current) look.onFill.copy(alpha = 0.8f) else look.soft
    val coverScale by animateFloatAsState(if (current) 0.96f else 1f, tween(400), label = "song cover")
    Row(
        modifier = modifier.fillMaxWidth().height(SongRowHeight).tile(onClick, onHold)
            .then(if (plain) Modifier else if (current) Modifier.background(Brush.linearGradient(0.6f to look.fill, 1f to look.fillEnd)) else Modifier.background(look.row))
            .semantics { selected = current }.padding(start = if (plain) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.graphicsLayer { scaleX = coverScale; scaleY = coverScale }) {
            Cover(track.art, track.title, SongRowCover, shape = MusicShape.smallCover)
            if (lead != null) Text(
                lead, fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(topStart = 8.dp, bottomEnd = 6.dp)).background(look.card.copy(alpha = 0.86f)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
            if (current) Box(modifier = Modifier.size(70.dp).semantics { contentDescription = if (playing) "Playing" else "Paused" }.testTag("song-current"))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
            Text(track.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val third = albumLine(track)
            if (third.isNotEmpty()) Text(third, fontSize = MusicType.small, lineHeight = 15.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // How long it is, and its heart right under that: one small group in the row's middle, as the reference's row has
        // it. (The heart is pressed on a thumb's width all the same: its place reaches up behind the figures.)
        Box(modifier = Modifier.fillMaxHeight().widthIn(min = if (heart) SongRowTouch else 0.dp), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.offset(y = if (heart) HEART_GROUP_UP else 0.dp).testTag("song-length")) {
                // Its copy is on the phone: it plays with the server away too.
                if (track.id in LocalKeptIds.current) Icon(Icons.Filled.DownloadDone, contentDescription = "On this phone", tint = soft, modifier = Modifier.padding(end = 4.dp).size(13.dp).testTag("song-kept"))
                Text(clock(track.measuredMs ?: track.durationMs), fontSize = MusicType.small, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = soft)
            }
            if (heart) HeartButton("track", track.id, track.favorite, track.title, modifier = Modifier.offset(y = HEART_GROUP_DOWN), size = SongRowTouch, glyph = 20.dp)
        }
        // Its menu: the three dots are small, but what is pressed is a strip the whole height of the row at its end, as the
        // reference's row has (a 30 dp disc there was hard to hit with a thumb).
        if (onMore != null) Box(
            modifier = Modifier.fillMaxHeight().width(SongRowTouch).clickable(role = Role.Button, onClick = onMore).semantics { contentDescription = "More for " + track.title }.testTag("song-more"),
            contentAlignment = Alignment.Center,
        ) { Icon(MusicIcons.More, contentDescription = null, tint = soft, modifier = Modifier.size(20.dp)) }
        else Spacer(Modifier.width(12.dp))
    }
}

/** Three dots: what more can be done with the thing they stand beside (its menu). */
@Composable
fun MoreButton(says: String, modifier: Modifier = Modifier, size: Dp = 40.dp, tag: String = "more", tint: Color? = null, icon: ImageVector = Icons.Filled.MoreVert, onClick: () -> Unit) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = tint ?: LocalMusicLook.current.soft, modifier = Modifier.size(size * 0.6f)) }
}

/** What a row of square tiles looks like before it is read: a heading and three and a half squares. */
@Composable
fun TileRowSkeleton(width: Dp, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        Bone(Modifier.padding(start = PhonePad, bottom = 14.dp).width(150.dp).height(18.dp), shape = RoundedCornerShape(5.dp))
        Row(modifier = Modifier.padding(start = PhonePad), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(4) {
                Column {
                    Bone(Modifier.size(width), shape = MusicShape.cover)
                    Bone(Modifier.padding(top = 10.dp).width(width * 0.7f).height(13.dp), shape = RoundedCornerShape(4.dp))
                    Bone(Modifier.padding(top = 6.dp).width(width * 0.45f).height(11.dp), shape = RoundedCornerShape(4.dp))
                }
            }
        }
    }
}

/**
 * The music side's bottom bar: line icons on the page's own colour, the tab the app is on
 * marked by a tinted pill behind its icon and by its name. The other tabs are their icon
 * alone, so the bar stays quiet under a page full of covers.
 */
@Composable
internal fun MusicBottomBar(tabs: List<Tab>, current: Tab?, profileName: String, avatarUrl: String?, modifier: Modifier = Modifier, /** An app update waits: the Account tab carries a dot (Notices.kt). */ updateDot: Boolean = false, onSelect: (Tab) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().background(look.bar).navigationBarsPadding().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        tabs.forEach { tab -> MusicTab(tab, tab == current, profileName, avatarUrl, updateDot, Modifier.weight(1f).fillMaxSize(), onSelect = onSelect) }
    }
}

/** A tab of the music's side, in its bar at the foot and in a tablet's rail (TabRail). */
@Composable
internal fun MusicTab(tab: Tab, on: Boolean, profileName: String, avatarUrl: String?, updateDot: Boolean, modifier: Modifier, enabled: Boolean = true, onSelect: (Tab) -> Unit) {
    val look = LocalMusicLook.current
    Column(
        modifier = modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Tab) { onSelect(tab) }
            .semantics { contentDescription = tab.label; selected = on }
            .testTag("music-tab-" + tab.name),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // The same places as on the shows' bar (a picture 26 high, its name under it, every tab's name always
        // there), so nothing jumps when the side changes; the tab the app is on has a soft pill behind its picture.
        Box(modifier = Modifier.width(54.dp).height(26.dp)) {
            Box(modifier = Modifier.matchParentSize().clip(CircleShape).background(if (on) look.pill else androidx.compose.ui.graphics.Color.Transparent), contentAlignment = Alignment.Center) {
                if (tab == Tab.Account) AvatarCircle(name = profileName, imageUrl = avatarUrl, size = BAR_AVATAR)
                else Icon(musicTabIcon(tab), contentDescription = null, tint = if (on) look.accent else look.mid, modifier = Modifier.size(BAR_ICON))
            }
            // At the avatar's upper right, which stands in the middle of the 54.
            if (tab == Tab.Account && updateDot) tv.roxy.tv.ui.phone.UpdateDot(ring = look.bar, modifier = Modifier.align(Alignment.TopCenter).offset(x = 10.dp, y = (-2).dp))
        }
        Text(tab.label, fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) look.accent else look.mid, maxLines = 1)
    }
}

/** The box of a tab's icon on the bars at the foot, the shows' and the music's: its drawing fills about three quarters of it, some 20 dp. */
internal val BAR_ICON = 26.dp

/** The account's picture on a bar in the music's colours: a full disc, so as large as the icons' drawings beside it (at 24 it stood out among icons of 17). */
internal val BAR_AVATAR = 21.dp

private fun musicTabIcon(tab: Tab): ImageVector = when (tab) {
    Tab.MusicLibrary -> MusicIcons.Library
    Tab.MusicPlaylists -> MusicIcons.Playlists
    Tab.MusicSearch -> MusicIcons.Search
    else -> MusicIcons.Home
}

/** A card's shape and colour: a row of a list, a section. */
fun Modifier.cardShape(look: MusicLook): Modifier = clip(MusicShape.card).background(look.card)

/** A chip of a row of choices: a thin frame, and a breath of the colour inside it when it is the one chosen. */
@Composable
fun MusicChip(text: String, selected: Boolean, modifier: Modifier = Modifier, /** A picture after the words (a dropdown's arrow). */ trailing: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    val on by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "chip")
    Box(
        // A small, light chip, as the reference's are: a hairline about it, and a breath of the colour in the one that is on.
        modifier = modifier.height(30.dp).clip(MusicShape.chip).background(look.accent.copy(alpha = 0.18f * on))
            .border(1.dp, look.accent.copy(alpha = 0.22f + 0.38f * on), MusicShape.chip)
            .clickable(role = Role.Tab, onClick = onClick).semantics { this.selected = selected }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (selected) look.text else look.mid, maxLines = 1)
            if (trailing != null) Icon(trailing, contentDescription = null, tint = if (selected) look.text else look.mid, modifier = Modifier.padding(start = 2.dp).size(18.dp))
        }
    }
}

/**
 * What a list is sorted by (a press opens the choices), a button that turns it around,
 * and how many rows it has. The arrow shows which way the list runs now, as on the web:
 * up from A or the smallest, down from Z or the largest. A list with no [sorts] has the
 * count alone.
 */
@Composable
fun OrderRow(
    sorts: List<SortChoice>, order: Order, count: String?, modifier: Modifier = Modifier,
    /** The list can be played as it stands, or in a random order: two small buttons at the bar's start. */
    onPlay: (() -> Unit)? = null, onShuffle: (() -> Unit)? = null,
    onSort: (String) -> Unit, onTurn: () -> Unit,
) {
    val look = LocalMusicLook.current
    // The reference's bar over every list: at the left how many there are, as a chip (with
    // shuffle and play before it where the list is songs); at the right what the list is
    // sorted by and which way, as one pill of two halves.
    Row(modifier = modifier.fillMaxWidth().height(48.dp).padding(start = 12.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onShuffle != null) BarButton(MusicIcons.Shuffle, "Shuffle", "page-shuffle", onShuffle)
        if (onPlay != null) BarButton(MusicIcons.Play, "Play", "page-play", onPlay)
        if (count != null) Row(
            modifier = Modifier.padding(start = if (onPlay != null || onShuffle != null) 4.dp else 0.dp).clip(RoundedCornerShape(10.dp)).background(look.accent.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 7.dp).testTag("list-count"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = look.soft, modifier = Modifier.size(16.dp))
            Text(count, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, modifier = Modifier.padding(start = 5.dp))
        }
        Spacer(Modifier.weight(1f))
        if (sorts.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            val current = sorts.firstOrNull { it.id == order.sort } ?: sorts.first()
            val rim = look.text.copy(alpha = 0.22f)
            Row(modifier = Modifier.height(31.dp).clip(MusicShape.button).border(0.5.dp, rim, MusicShape.button), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Box(
                        modifier = Modifier.fillMaxHeight().clickable { open = true }
                            .semantics { contentDescription = "Sorted by ${current.label}. Choose another order" }.padding(start = 13.dp, end = 8.dp).testTag("order-sort"),
                        contentAlignment = Alignment.Center,
                    ) { Text(current.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1) }
                    PageMenu(expanded = open, onDismissRequest = { open = false }) {
                        sorts.forEach { choice ->
                            val on = choice.id == current.id
                            DropdownMenuItem(
                                text = { Text(choice.label, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = look.text) },
                                trailingIcon = { if (on) Icon(Icons.Filled.Check, contentDescription = "Chosen", tint = look.accent, modifier = Modifier.size(20.dp)) },
                                onClick = {
                                    open = false
                                    if (!on) onSort(choice.id)
                                },
                                modifier = Modifier.testTag("order-" + choice.id),
                            )
                        }
                    }
                }
                Box(modifier = Modifier.width(0.5.dp).height(16.dp).background(rim))
                Box(
                    modifier = Modifier.fillMaxHeight().clickable(role = Role.Button, onClick = onTurn)
                        .semantics { contentDescription = if (order.down) "Descending: turn the order around" else "Ascending: turn the order around" }.padding(start = 7.dp, end = 10.dp).testTag("order-turn"),
                    contentAlignment = Alignment.Center,
                ) { Icon(if (order.down) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = look.mid, modifier = Modifier.size(17.dp)) }
            }
        }
    }
}

/** A small button of a list's bar: a picture alone. */
@Composable
private fun BarButton(icon: ImageVector, says: String, tag: String, onClick: () -> Unit) {
    Box(modifier = Modifier.size(34.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = LocalMusicLook.current.mid, modifier = Modifier.size(19.dp))
    }
}

/**
 * A list with nothing in it: the hat, what is missing and why. Scrolls, so the page can
 * still be pulled down to look again.
 */
@Composable
fun MusicEmpty(title: String, body: String, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    LazyColumn(modifier = modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                WitchHat(size = 84.dp)
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = look.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 22.dp))
                Text(body, fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}
