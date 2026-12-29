package tv.roxy.tv.ui.tv

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.components.showsItScrolls
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.NameAsk
import tv.roxy.tv.ui.phone.music.NameHost
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.SHEET_GLIDE_MS
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetPlace
import tv.roxy.tv.ui.phone.music.keepsItsTop
import tv.roxy.tv.ui.phone.music.TOAST_SHOWN_MS
import tv.roxy.tv.ui.phone.music.ToastHost
import tv.roxy.tv.ui.phone.music.entryIcon
import tv.roxy.tv.ui.phone.music.nameToSend
import tv.roxy.tv.ui.phone.music.pressCounts
import tv.roxy.tv.ui.phone.music.sheetParts

/*
 * The music's menus, the window that asks for a name and what it says in passing, as a
 * remote takes them: the phone's (ui/phone/music/Sheet.kt, Menus.kt) in a window of the
 * TV's, larger, the pair of queue entries at the top where the remote begins.
 */

/** A menu of the music's (a song's, a playlist to add to): the phone's entries, in the TV's window. */
@Composable
fun TvMusicMenu(host: SheetHost) {
    val ask = host.ask ?: return
    val place = remember { SheetPlace() }
    // The window is as high as the screen the whole time and the menu moves in it: a window
    // that takes each menu's own size is laid out anew by the system, and jumped.
    Dialog(onDismissRequest = host::close) {
        Box(modifier = Modifier.fillMaxHeight().padding(vertical = 24.dp)) {
            TvMusicMenuBody(ask, onPick = host::choose, modifier = Modifier.keepsItsTop(place), glides = true)
        }
    }
}

/** The room between the window's edge and what the remote can be on, at every side: a lit entry stands as far from each. */
private val MENU_EDGE = 12.dp

/** Where the words of its head begin, and the pictures of its entries under them. */
private val MENU_WORDS = 24.dp

/** How tall a menu's list is at most: six rows and half of a seventh, which fades: the list goes on. */
private val MENU_LIST = 312.dp

@Composable
fun TvMusicMenuBody(ask: SheetAsk, onPick: (SheetEntry) -> Unit, now: () -> Long = System::currentTimeMillis, modifier: Modifier = Modifier, glides: Boolean = false) {
    val look = LocalMusicLook.current
    val first = remember(ask) { FocusRequester() }
    val shownAt = remember(ask) { now() }
    LaunchedEffect(ask) { retryEachFrame("music: a menu") { runCatching { first.requestFocus() }.getOrDefault(false) } }
    val (body, pair) = remember(ask) { sheetParts(ask.entries) }
    // The remote begins on the pair, else on the choice in use of a list of choices, else on the first entry.
    val begins = remember(ask) { pair.firstOrNull() ?: body.firstOrNull { it.icon == Icons.Filled.RadioButtonChecked } ?: body.firstOrNull() }
    // The second press of something asked twice is not taken in the moment the question came up.
    val pick = { e: SheetEntry -> if (pressCounts(e.second, now() - shownAt)) onPick(e) }
    Column(modifier = modifier.width(520.dp).clip(MusicShape.window).background(look.sheet).testTag("music-menu").then(if (glides) Modifier.animateContentSize(tween(SHEET_GLIDE_MS)) else Modifier)) {
        // Its head: the cover of what it is about, its name and a line under it.
        Row(modifier = Modifier.fillMaxWidth().padding(start = MENU_WORDS, end = MENU_WORDS, top = 20.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ask.art != null) Cover(ask.art, ask.title, 64.dp, shape = MusicShape.smallCover, modifier = Modifier.padding(end = 14.dp), suggested = ask.suggested)
            Column(modifier = Modifier.weight(1f)) {
                Text(ask.title, color = look.text, fontSize = TvMusicType.head, lineHeight = 23.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!ask.subtitle.isNullOrEmpty()) Text(ask.subtitle, color = look.soft, fontSize = TvMusicType.second, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (!ask.note.isNullOrEmpty()) Text(ask.note, color = look.soft, fontSize = TvMusicType.second, lineHeight = 18.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = MENU_WORDS, end = MENU_WORDS, bottom = 12.dp).testTag("menu-note"))
        if (pair.isNotEmpty()) Row(modifier = Modifier.fillMaxWidth().padding(start = MENU_EDGE, end = MENU_EDGE, bottom = MENU_EDGE), horizontalArrangement = Arrangement.spacedBy(MENU_EDGE)) {
            pair.forEach { e -> MenuEntry(e, { pick(e) }, Modifier.weight(1f).then(if (e === begins) Modifier.focusRequester(first) else Modifier), pill = true) }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(look.text.copy(alpha = 0.12f)))
        val scroll = key(ask.title, ask.subtitle) { rememberScrollState() }
        Column(modifier = Modifier.heightIn(max = MENU_LIST).showsItScrolls(scroll, look.sheet, look.soft.copy(alpha = 0.6f)).verticalScroll(scroll).padding(MENU_EDGE)) {
            body.forEach { e -> MenuEntry(e, { pick(e) }, Modifier.fillMaxWidth().then(if (e === begins) Modifier.focusRequester(first) else Modifier)) }
        }
    }
}

/** An entry of a menu: its picture, its words, the word beside them. [pill]: one of the pair at the top, on a ground of its own. */
@Composable
private fun MenuEntry(e: SheetEntry, onPick: () -> Unit, modifier: Modifier, pill: Boolean = false) {
    val look = LocalMusicLook.current
    TvFocusable(onClick = onPick, modifier = modifier.testTag("menu-entry"), focusedBackground = look.accent, background = if (pill) look.cardHigh else androidx.compose.ui.graphics.Color.Transparent, shape = RoundedCornerShape(if (pill) 50 else 24)) { focused ->
        Row(modifier = Modifier.fillMaxWidth().height(46.dp).padding(horizontal = if (pill) 18.dp else MENU_WORDS - MENU_EDGE), verticalAlignment = Alignment.CenterVertically) {
            Icon(entryIcon(e), contentDescription = null, tint = if (focused) look.onAccent else look.accent.copy(alpha = if (e.danger) 1f else 0.75f), modifier = Modifier.size(22.dp))
            Text(
                e.label, color = when { focused -> look.onAccent; e.danger -> look.accent; else -> look.mid }, fontSize = TvMusicType.row, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 14.dp),
            )
            if (e.detail != null) Text(e.detail, color = if (focused) look.onAccent.copy(alpha = 0.8f) else look.soft, fontSize = TvMusicType.second, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp).widthIn(max = 230.dp))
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
    val look = LocalMusicLook.current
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
    Column(modifier = Modifier.width(520.dp).clip(MusicShape.window).background(look.sheet).padding(24.dp).testTag("music-name")) {
        Text(ask.title, color = look.text, fontSize = TvMusicType.head, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TvTextField(
            typed, { typed = it }, placeholder = "Name", imeAction = ImeAction.Done, onDone = { send() }, editRequest = 1, modifier = Modifier.padding(top = 14.dp),
            background = look.cardHigh, textColor = look.text, placeholderColor = look.soft, accent = look.accent,
        )
        Text(refused.orEmpty(), color = look.accent, fontSize = TvMusicType.second, lineHeight = 18.sp, maxLines = 2, modifier = Modifier.padding(top = 6.dp).heightIn(min = 18.dp))
        Row(modifier = Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvMusicPill(ask.action, onClick = { send() }, strong = true, modifier = Modifier.testTag("name-send"))
            TvMusicPill("Cancel", onClick = onCancel)
        }
    }
}

/** What the music says in passing ("Playing next"), at the foot of the screen for a moment. */
@Composable
fun TvMusicToast(host: ToastHost, modifier: Modifier = Modifier) {
    val said = host.said ?: return
    val look = LocalMusicLook.current
    LaunchedEffect(said.first) { delay(TOAST_SHOWN_MS); host.gone(said.first) }
    Box(modifier = modifier.padding(bottom = 30.dp).clip(MusicShape.toast).background(look.cardHigh).border(1.dp, look.text.copy(alpha = 0.2f), MusicShape.toast).padding(horizontal = 22.dp, vertical = 12.dp).testTag("music-toast")) {
        // Two lines: a save that did not take says what and why, and the why may carry the server's reference.
        Text(said.second, color = look.text, fontSize = TvMusicType.row, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
    }
}
