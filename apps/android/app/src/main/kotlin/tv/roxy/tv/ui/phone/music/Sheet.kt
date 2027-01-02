package tv.roxy.tv.ui.phone.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NorthWest
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardDoubleArrowDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.ui.components.NameBeside
import tv.roxy.tv.ui.components.showsItScrolls

/**
 * One thing a sheet offers. [danger]: it takes something away (drawn apart from the rest).
 * [detail]: a word beside its name (how many songs a playlist holds; under it when the two
 * do not fit: keep it short). [second]: it is the
 * second press of something asked twice ("Delete it for good" after "Delete"), and is not
 * taken in the first moment its sheet is up ([pressCounts]). [opens]: a list that is asked of
 * the server first: the sheet stays up until the list takes its place, and is not away and
 * back in between.
 */
class SheetEntry(val label: String, val icon: ImageVector? = null, val danger: Boolean = false, val detail: String? = null, val second: Boolean = false, val opens: Boolean = false, val onSelect: () -> Unit)

/** What a sheet is asked to show: what it is about, and what can be done with that. */
class SheetAsk(
    val title: String, val subtitle: String? = null, val entries: List<SheetEntry>,
    /** The cover of what the menu is about, for its head. */
    val art: String? = null,
    /** It is about a suggestion (music Discover): [art] is the key of the server's copy of its picture, not a cover of the library's. */
    val suggested: Boolean = false,
    /** How the thing stands, in a sentence or two under the head (why a song could not be fetched). */
    val note: String? = null,
    /** In the cover's place, where the picture is none of the music's (a podcast's): drawn at the size it is given. */
    val picture: (@Composable (androidx.compose.ui.unit.Dp) -> Unit)? = null,
    /** Over the entries: what is set by more than one press (how fast something is heard). */
    val top: (@Composable () -> Unit)? = null,
)

/** The two entries that stand side by side at a menu's foot when it has both, as the reference's menu ends. */
val SHEET_FOOT = listOf("Play next", "Add to queue")

/** The entries of a menu's body, and the pair for its foot (empty when it has not got both). */
fun sheetParts(entries: List<SheetEntry>): Pair<List<SheetEntry>, List<SheetEntry>> {
    val foot = SHEET_FOOT.mapNotNull { label -> entries.firstOrNull { it.label == label } }
    return if (foot.size == SHEET_FOOT.size) entries.filter { it.label !in SHEET_FOOT } to foot else entries to emptyList()
}

/**
 * The picture before an entry: its own, or the one that goes with what it says. An entry
 * whose words are not known here is a playlist's name (the list of playlists to add to),
 * and has a playlist's picture: no entry of a menu stands without one.
 */
fun entryIcon(e: SheetEntry): ImageVector = e.icon ?: when {
    e.label == "Play" -> MusicIcons.Play
    e.label == "Shuffle" -> MusicIcons.Shuffle
    e.label == "Play next" -> MusicIcons.Next
    e.label == "Add to queue" -> MusicIcons.Queue
    e.label.startsWith("Add to playlist") || e.label.startsWith("New playlist") || e.label.startsWith("Save") -> Icons.AutoMirrored.Outlined.PlaylistAdd
    e.label == "Keep on the phone" || e.label == "Keep on its own too" -> Icons.Outlined.DownloadForOffline
    e.label == "Remove from the phone" -> Icons.Outlined.PhonelinkErase
    e.label == "Start radio" -> Icons.Outlined.Sensors
    e.label == "Go to artist" -> Icons.Outlined.Person
    e.label == "Go to album" -> Icons.Outlined.Album
    e.label == "Volume levelling" -> Icons.Outlined.GraphicEq
    e.label == "Search" -> Icons.Outlined.Search
    e.label == "Put in the search box" -> Icons.Outlined.NorthWest
    e.label.startsWith("Rename") -> Icons.Outlined.Edit
    e.label.startsWith("Delete") -> Icons.Outlined.Delete
    e.label == "Move to next" -> Icons.Filled.KeyboardArrowUp
    e.label == "Move to the end" -> Icons.Filled.KeyboardDoubleArrowDown
    e.label == "Like" -> MusicIcons.Heart
    e.label == "Unlike" -> MusicIcons.HeartFull
    e.label.startsWith("Keep it") -> Icons.Filled.Check
    e.label.startsWith("Remove") || e.label.startsWith("Clear") -> Icons.Outlined.RemoveCircleOutline
    else -> MusicIcons.Queue
}

/**
 * The music side's menus: a sheet that rises from the foot of the screen over everything
 * (the pages, the bars, the now-playing page). There is one, held by the phone's shell; a
 * page asks it to show something ([show]) from wherever it is. It is drawn in the page's
 * own tree and not in a window of its own, so it needs no word from the system to close
 * when the app is left, and a test can read what it offers.
 */
class SheetHost {
    var ask by mutableStateOf<SheetAsk?>(null)
        private set

    fun show(ask: SheetAsk) {
        this.ask = ask
    }

    fun close() {
        ask = null
    }

    /** An entry was pressed: the sheet goes and what the entry says is done, except that one that [SheetEntry.opens] a list leaves the sheet up until the list is there. */
    fun choose(e: SheetEntry) {
        if (!e.opens) close()
        e.onSelect()
    }
}

/** Where a menu's window stands for as long as a menu is up, whatever menus are opened from it. */
class SheetPlace {
    internal var top = -1
}

/**
 * A menu's window in the middle of the room it has; and what is opened from it (the
 * backgrounds, the playlists) with its top where the first one's was, so that a shorter
 * list does not jump to the middle: only its foot moves. A longer one goes up as far as it needs.
 */
fun Modifier.keepsItsTop(place: SheetPlace): Modifier = layout { window, room ->
    val p = window.measure(room.copy(minHeight = 0))
    if (place.top < 0) place.top = (room.maxHeight - p.height) / 2
    val top = place.top.coerceAtMost(room.maxHeight - p.height).coerceAtLeast(0)
    layout(p.width, room.maxHeight) { p.place(0, top) }
}

/** How long a menu's foot takes to its new place when another list takes the menu's. */
const val SHEET_GLIDE_MS = 160

/** How tall a sheet's list is at most: eight rows and most of a ninth, which fades: the list goes on. */
private val SHEET_LIST = 424.dp

/** How long after a sheet came up the second press of something asked twice is not taken. */
const val SHEET_ARMS_AFTER_MS = 600L

/**
 * Whether a press on a sheet's entry counts, [sinceShownMs] after the sheet came up. The
 * [second] press of something asked twice does not at first: "Delete" and then "Delete it
 * for good" lie under the same finger, and a double press deleted (the web's ConfirmButton
 * ignores presses for as long after it is armed). Every other entry is pressed at once,
 * those that take something away too: a row's "Remove from the queue" is asked once.
 */
fun pressCounts(second: Boolean, sinceShownMs: Long): Boolean = !second || sinceShownMs >= SHEET_ARMS_AFTER_MS

/** The sheet of the music's side. A page drawn on its own (a test, a drawing) has one nobody draws. */
val LocalSheet = staticCompositionLocalOf { SheetHost() }

/**
 * Draws [host]'s sheet when it has something to show: a veil over what is behind (a press
 * on it, or Back, closes the sheet) and a card at the foot with what is offered. A press
 * on an entry closes the sheet and then does what the entry says.
 */
@Composable
fun SheetLayer(host: SheetHost, modifier: Modifier = Modifier, now: () -> Long = System::currentTimeMillis) {
    val ask = host.ask ?: return
    val look = LocalMusicLook.current
    val place = remember { SheetPlace() }
    // When this sheet came up: the second press of what is asked twice is not made by the tail of the first.
    val shownAt = remember(ask) { now() }
    BackHandler { host.close() }
    val (body, foot) = remember(ask) { sheetParts(ask.entries) }
    val pick = { e: SheetEntry -> if (pressCounts(e.second, now() - shownAt)) host.choose(e) }
    Box(modifier = modifier.fillMaxSize().testTag("music-sheet"), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.fillMaxSize().background(look.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { host.close() }
                .semantics { contentDescription = "Close the menu" }.testTag("music-sheet-veil"),
        )
        Column(
            modifier = Modifier.padding(horizontal = 34.dp, vertical = 24.dp).widthIn(max = 428.dp).fillMaxWidth().keepsItsTop(place).clip(MusicShape.window).background(look.sheet).animateContentSize(tween(SHEET_GLIDE_MS))
                // A press on the window itself is not a press on the veil behind it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            // Its head: the cover of what it is about, its name and a line under it.
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ask.art != null) Cover(ask.art, ask.title, 60.dp, shape = MusicShape.smallCover, modifier = Modifier.padding(end = 12.dp), suggested = ask.suggested)
                else if (ask.picture != null) Box(modifier = Modifier.padding(end = 12.dp)) { ask.picture.invoke(60.dp) }
                Column(modifier = Modifier.weight(1f)) {
                    Text(ask.title, fontSize = MusicType.head, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!ask.subtitle.isNullOrEmpty()) Text(ask.subtitle, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (!ask.note.isNullOrEmpty()) Text(ask.note, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("sheet-note"))
            Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(look.text.copy(alpha = 0.14f)))
            // A list of its own begins at its top (one opened from a menu that was scrolled began in its middle); shown again
            // with a choice changed it stays where it was. What is over and under it is measured first, so that sideways, with
            // little room, it is the list that gives way and scrolls, not the foot that goes away.
            val scroll = androidx.compose.runtime.key(ask.title, ask.subtitle) { rememberScrollState() }
            Column(
                modifier = Modifier.weight(1f, fill = false).heightIn(max = SHEET_LIST).showsItScrolls(scroll, look.sheet, look.soft.copy(alpha = 0.6f)).testTag("sheet-list")
                    .verticalScroll(scroll).padding(vertical = 4.dp),
            ) {
                ask.top?.invoke()
                body.forEach { e ->
                    Row(
                        modifier = Modifier.fillMaxWidth().tile { pick(e) }.padding(start = 16.dp, end = 14.dp).heightIn(min = 48.dp).testTag("sheet-entry"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.width(40.dp), contentAlignment = Alignment.CenterStart) {
                            Icon(entryIcon(e), contentDescription = null, tint = look.accent.copy(alpha = if (e.danger) 1f else 0.75f), modifier = Modifier.size(23.dp))
                        }
                        // Its word beside the name, or under it when the two do not fit (NameBeside): "Quiet" was drawn as "…".
                        NameBeside(
                            name = { Text(e.label, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (e.danger) look.accent else look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            word = { if (e.detail != null) Text(e.detail, fontSize = MusicType.small, color = look.soft, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                        )
                    }
                }
            }
            // Its foot: play next and add to the queue's end, side by side with a hairline between them.
            if (foot.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(look.text.copy(alpha = 0.14f)))
                Row(modifier = Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    foot.forEachIndexed { i, e ->
                        if (i > 0) Box(modifier = Modifier.width(0.5.dp).height(30.dp).background(look.text.copy(alpha = 0.14f)))
                        Row(modifier = Modifier.weight(1f).fillMaxHeight().tile { pick(e) }.padding(horizontal = 16.dp).testTag("sheet-entry"), verticalAlignment = Alignment.CenterVertically) {
                            Icon(entryIcon(e), contentDescription = null, tint = look.accent.copy(alpha = 0.75f), modifier = Modifier.padding(end = 12.dp).size(21.dp))
                            Text(e.label, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
