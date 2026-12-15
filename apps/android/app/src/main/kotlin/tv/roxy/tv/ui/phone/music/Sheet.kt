package tv.roxy.tv.ui.phone.music

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One thing a sheet offers. [danger]: it takes something away (drawn apart from the rest).
 * [detail]: a word beside its name (how many songs a playlist holds). [second]: it is the
 * second press of something asked twice ("Delete it for good" after "Delete"), and is not
 * taken in the first moment its sheet is up ([pressCounts]).
 */
class SheetEntry(val label: String, val icon: ImageVector? = null, val danger: Boolean = false, val detail: String? = null, val second: Boolean = false, val onSelect: () -> Unit)

/** What a sheet is asked to show: what it is about, and what can be done with that. */
class SheetAsk(val title: String, val subtitle: String? = null, val entries: List<SheetEntry>)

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
}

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
    // When this sheet came up: the second press of what is asked twice is not made by the tail of the first.
    val shownAt = remember(ask) { now() }
    BackHandler { host.close() }
    Box(modifier = modifier.fillMaxSize().testTag("music-sheet")) {
        Box(
            modifier = Modifier.fillMaxSize().background(look.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { host.close() }
                .semantics { contentDescription = "Close the menu" }.testTag("music-sheet-veil"),
        )
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().clip(MusicShape.sheet).background(look.sheet)
                // A press on the card itself is not a press on the veil behind it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().padding(top = 18.dp, bottom = 12.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 22.dp).padding(bottom = 10.dp)) {
                Text(ask.title, fontSize = MusicType.head, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!ask.subtitle.isNullOrEmpty()) Text(ask.subtitle, fontSize = MusicType.small, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                ask.entries.forEach { e ->
                    Row(
                        modifier = Modifier.fillMaxWidth().tile { if (pressCounts(e.second, now() - shownAt)) { host.close(); e.onSelect() } }.padding(horizontal = 22.dp, vertical = 14.dp).testTag("sheet-entry"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (e.icon != null) Icon(e.icon, contentDescription = null, tint = look.accent.copy(alpha = if (e.danger) 1f else 0.7f), modifier = Modifier.padding(end = 16.dp).size(22.dp))
                        Text(e.label, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (e.danger) look.accent else look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (e.detail != null) Text(e.detail, fontSize = MusicType.small, color = look.soft, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}
