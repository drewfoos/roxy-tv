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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
 * What every tile of the music side does under a finger: it gives a little, and comes
 * back. The same on a song, an album, an artist and a playlist, so no kind of tile feels
 * more alive than another. No [onClick]: the tile is only looked at.
 */
fun Modifier.tile(onClick: (() -> Unit)?): Modifier = if (onClick == null) this else composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(if (pressed) 90 else 180), label = "tile press")
    graphicsLayer { scaleX = scale; scaleY = scale }.clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
}

/** A cover: the picture when there is one, a note on a card when there is none. [art] is the picture's name (MusicApi.artUrl). */
@Composable
fun Cover(art: String?, name: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = MusicShape.cover) {
    val look = LocalMusicLook.current
    val url = RoxyApp.get(LocalContext.current).api.music.artUrl(art, widthPx(size))
    Box(modifier = modifier.size(size).clip(shape).background(look.cardHigh), contentAlignment = Alignment.Center) {
        if (url == null) Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = look.soft, modifier = Modifier.size(size * 0.42f))
        else RoxyImage(url, name, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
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

/** A row's heading: a small icon, its name, and "See all" at the right when there is more behind it. */
@Composable
fun RowHead(title: String, icon: ImageVector, modifier: Modifier = Modifier, onSeeAll: (() -> Unit)? = null) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = look.accent, modifier = Modifier.size(20.dp))
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 10.dp))
        if (onSeeAll != null) Text("See all", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = look.accent, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onSeeAll).padding(horizontal = 8.dp, vertical = 6.dp))
    }
}

/**
 * A square tile of a sideways row: the cover, a name and a line under it. [round]: an
 * artist's (a circle, the words in the middle). [cover] draws the picture at the tile's width.
 */
@Composable
fun SquareTile(title: String, subtitle: String, width: Dp, modifier: Modifier = Modifier, round: Boolean = false, onClick: (() -> Unit)? = null, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    Column(modifier = modifier.width(width).tile(onClick), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
        cover(width)
        Text(title, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.padding(top = 8.dp))
        // The second line keeps its place when it is empty, so every tile of a row is as tall.
        Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.padding(top = 1.dp))
    }
}

/** A small wide tile: a cover at the left and a name, for the things last played at the top of Home. */
@Composable
fun QuickTile(title: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.height(QuickTileHeight).tile(onClick).clip(RoundedCornerShape(12.dp)).background(look.card), verticalAlignment = Alignment.CenterVertically) {
        cover(QuickTileHeight)
        Text(title, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
    }
}

val QuickTileHeight = 56.dp

/**
 * A song as a card of a list: cover, title and artist, its length at the right. [lead]:
 * what stands before the cover (a place in a chart). [current]: it is the song in the
 * player (its name takes the look's accent, a mark lies on its cover); [playing]: and it
 * plays just now. Its heart is at the end of the row ([heart]: not where the row has
 * other things there, as in the queue), and after it three dots for its menu, where the
 * row has one ([onMore]).
 */
@Composable
fun TrackCard(track: MusicTrack, modifier: Modifier = Modifier, lead: String? = null, current: Boolean = false, playing: Boolean = false, heart: Boolean = true, onMore: (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    val look = LocalMusicLook.current
    Row(
        modifier = modifier.fillMaxWidth().tile(onClick).clip(MusicShape.card).background(if (current) look.cardHigh else look.card).semantics { selected = current }.padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Wide enough for two figures, wider for three (a song numbered 117 for disc 1, song 17).
        if (lead != null) Text(lead, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = look.soft, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.widthIn(min = 26.dp).padding(end = 6.dp))
        Box(contentAlignment = Alignment.Center) {
            Cover(track.art, track.title, 46.dp, shape = MusicShape.smallCover)
            if (current) Box(
                modifier = Modifier.size(46.dp).clip(MusicShape.smallCover).background(look.page.copy(alpha = 0.6f)).semantics { contentDescription = if (playing) "Playing" else "Paused" }.testTag("song-current"),
                contentAlignment = Alignment.Center,
            ) { Icon(if (playing) Icons.Filled.GraphicEq else Icons.Filled.Pause, contentDescription = null, tint = look.accent, modifier = Modifier.size(24.dp)) }
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(track.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = if (current) look.accent else look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // Its copy is on the phone: it plays with the server away too.
        if (track.id in LocalKeptIds.current) Icon(Icons.Filled.DownloadDone, contentDescription = "On this phone", tint = look.soft, modifier = Modifier.padding(end = 6.dp).size(15.dp).testTag("song-kept"))
        Text(clock(track.measuredMs ?: track.durationMs), fontSize = 12.sp, color = look.soft, modifier = Modifier.padding(end = 4.dp))
        if (heart) HeartButton("track", track.id, track.favorite, track.title, size = 36.dp)
        if (onMore != null) MoreButton("More for " + track.title, size = 34.dp, tag = "song-more", onClick = onMore)
    }
}

/** Three dots: what more can be done with the thing they stand beside (its menu). */
@Composable
fun MoreButton(says: String, modifier: Modifier = Modifier, size: Dp = 40.dp, tag: String = "more", onClick: () -> Unit) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = LocalMusicLook.current.soft, modifier = Modifier.size(size * 0.58f)) }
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
internal fun MusicBottomBar(tabs: List<Tab>, current: Tab?, profileName: String, avatarUrl: String?, modifier: Modifier = Modifier, onSelect: (Tab) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().background(look.card).navigationBarsPadding().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        tabs.forEach { tab ->
            val on = tab == current
            Column(
                modifier = Modifier.weight(1f).fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(tab) }
                    .semantics { contentDescription = tab.label; selected = on }
                    .testTag("music-tab-" + tab.name),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(modifier = Modifier.width(58.dp).height(30.dp).clip(CircleShape).background(if (on) look.pill else androidx.compose.ui.graphics.Color.Transparent), contentAlignment = Alignment.Center) {
                    if (tab == Tab.Account) AvatarCircle(name = profileName, imageUrl = avatarUrl, size = 24.dp)
                    else Icon(musicTabIcon(tab), contentDescription = null, tint = if (on) look.accent else look.soft, modifier = Modifier.size(24.dp))
                }
                // The name is there for the current tab only; its line is kept for the others so nothing jumps.
                Text(if (on) tab.label else "", fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, modifier = Modifier.padding(top = 2.dp).height(14.dp))
            }
        }
    }
}

private fun musicTabIcon(tab: Tab): ImageVector = when (tab) {
    Tab.MusicLibrary -> Icons.Outlined.LibraryMusic
    Tab.MusicPlaylists -> Icons.AutoMirrored.Outlined.QueueMusic
    Tab.MusicSearch -> Icons.Outlined.Search
    else -> Icons.Outlined.Home
}

/** A card's shape and colour: a row of a list, a section. */
fun Modifier.cardShape(look: MusicLook): Modifier = clip(MusicShape.card).background(look.card)

/** A chip of a row of choices: filled with the look's accent when it is the one chosen. */
@Composable
fun MusicChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        modifier = modifier.height(36.dp).clip(CircleShape).background(if (selected) look.accent else look.card)
            .clickable(role = Role.Tab, onClick = onClick).semantics { this.selected = selected }.padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (selected) look.onAccent else look.text, maxLines = 1)
    }
}

/**
 * What a list is sorted by (a press opens the choices), a button that turns it around,
 * and how many rows it has. The arrow shows which way the list runs now, as on the web:
 * up from A or the smallest, down from Z or the largest. A list with no [sorts] has the
 * count alone.
 */
@Composable
fun OrderRow(sorts: List<SortChoice>, order: Order, count: String?, modifier: Modifier = Modifier, onSort: (String) -> Unit, onTurn: () -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 12.dp).height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        if (sorts.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            val current = sorts.firstOrNull { it.id == order.sort } ?: sorts.first()
            Box {
                Row(
                    modifier = Modifier.height(36.dp).clip(CircleShape).background(look.card).clickable { open = true }
                        .semantics { contentDescription = "Sorted by ${current.label}. Choose another order" }.padding(start = 14.dp, end = 8.dp).testTag("order-sort"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(current.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1)
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = look.soft, modifier = Modifier.size(20.dp))
                }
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
            Box(
                modifier = Modifier.padding(start = 8.dp).size(36.dp).clip(CircleShape).background(look.card).clickable(role = Role.Button, onClick = onTurn)
                    .semantics { contentDescription = if (order.down) "Descending: turn the order around" else "Ascending: turn the order around" }.testTag("order-turn"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (order.down) Icons.Filled.ArrowDownward else Icons.Filled.ArrowUpward, contentDescription = null, tint = look.text, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        if (count != null) Text(count, fontSize = 13.sp, color = look.soft, maxLines = 1)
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
