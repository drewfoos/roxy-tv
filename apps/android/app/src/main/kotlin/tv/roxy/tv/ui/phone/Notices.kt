package tv.roxy.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import tv.roxy.tv.data.offlineWords
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.AppUpdate
import tv.roxy.tv.data.UpdateState
import tv.roxy.tv.data.downloads.formatBytes
import tv.roxy.tv.ui.phone.music.LocalToast
import tv.roxy.tv.ui.phone.music.ToastAction
import tv.roxy.tv.ui.phone.music.ToastHost
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/*
 * What the phone tells you without a strip of its own at the screen's foot (where the
 * music's player floats over the bottom bar, and two strips on it made a stack of five):
 *
 *  - the server away: a crossed-out cloud in the tab's head while it lasts (Finamp's way),
 *    and a word in passing when it goes and when it is back;
 *  - an app update: a dot on the Account tab, a card at the top of the Account page, and
 *    a word in passing with "Update" on it, once a build.
 */

/** The build an update state is about; null when there is none. */
internal fun updateOf(state: UpdateState): AppUpdate? = tv.roxy.tv.data.updateOfState(state)

/** The Account tab carries the dot while an update is offered, on its way, ready or failed. */
internal fun updateWaiting(state: UpdateState): Boolean = state !is UpdateState.None

/** The update to say in passing: one offered that has not been said yet ([told] = the build last said). */
internal fun updateToTell(state: UpdateState, told: Int): AppUpdate? =
    (state as? UpdateState.Available)?.update?.takeIf { it.versionCode != told }

/**
 * What is said while an update is under way, until Android's own window asks to install
 * it: its download with how far it is, then its hand-over to Android (a copy of the whole
 * package, seconds on a phone). Null when nothing is under way. Said in passing only, it
 * went before the download was done, and Android's window came out of nowhere.
 */
internal fun updateWork(state: UpdateState): String? = when {
    state is UpdateState.Downloading -> "Downloading Roxy TV ${state.update.versionName}  ·  ${(state.fraction * 100).toInt()}%"
    state is UpdateState.Ready && state.installing -> "Handing Roxy TV ${state.update.versionName} to Android…"
    else -> null
}

/** The dot on the Account tab: something there waits for you. */
private val UpdateDotColour = Color(0xFFFF5A5F)

@Composable
internal fun UpdateDot(ring: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(11.dp).clip(CircleShape).background(UpdateDotColour).border(2.dp, ring, CircleShape)
            .semantics { contentDescription = "Update available" }.testTag("update-dot"),
    )
}

/**
 * The crossed-out cloud in a tab's head while the server is away. Pressed, it says why
 * (no network, or the server not answering) and looks for the server again at once.
 */
@Composable
fun OfflineMark(modifier: Modifier = Modifier) {
    val app = RoxyApp.get(LocalContext.current)
    val online by app.server.online.collectAsStateWithLifecycle()
    if (online) return
    val words = rememberOfflineWords()
    val toast = LocalToast.current
    Box(
        modifier = modifier.size(36.dp).clip(CircleShape).clickable { app.server.checkSoon(); toast.show(words.strip + "  ·  looking again") }
            .semantics { contentDescription = words.strip }.testTag("offline-mark"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(22.dp))
    }
}

/**
 * What the shell says in passing about the server and the app's updates ([toast] is the
 * one the music's side says its words with): a save the server did not take; the server gone ("No network connection",
 * "Can't reach your Roxy server") and back ("Back online"); an update offered, once a build,
 * with "Update" to press; an update under way, for as long as it is ([updateWork]); an update
 * that failed, with "Retry".
 */
@Composable
fun ShellNotices(toast: ToastHost) {
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    SaysWhatWasNotSaved(toast)
    // The state when the shell opens is not news: the head's cloud says it. A change after that is.
    // The words are read as the change comes (the network and the server are often lost together).
    LaunchedEffect(Unit) {
        app.server.online.drop(1).collect { on ->
            val words = offlineWords(app.server.hasNetwork.value, app.downloads.settled.value.entries.values.count { it.isDone })
            toast.show(if (on) "Back online" else words.strip)
        }
    }
    val update by app.updates.state.collectAsStateWithLifecycle()
    val told by app.prefs.toldUpdate.collectAsStateWithLifecycle()
    LaunchedEffect(update, told) {
        val u = updateToTell(update, told) ?: return@LaunchedEffect
        // Said first, then remembered outside this effect: remembering it changes [told], which ends this effect.
        scope.launch { app.prefs.setToldUpdate(u.versionCode) }
        toast.show("Roxy TV ${u.versionName} is available", ToastAction("Update") { app.updates.install() })
    }
    // While it downloads and is handed to Android, it is said and stays said: it goes when Android's window opens.
    val work = updateWork(update)
    LaunchedEffect(work) { if (work != null) toast.hold(work) else toast.letGo() }
    LaunchedEffect(update is UpdateState.Failed) {
        if (update is UpdateState.Failed) toast.show("The update failed", ToastAction("Retry") { app.updates.install() })
    }
}

/**
 * A save the server did not take (a heart, the Watchlist, a watched mark, Continue Watching):
 * it went back, and [toast] says so with why (SaveFailures). The phone's shell and the TV's
 * both say them this way, over whatever page is there: the menu that asked has closed.
 */
@Composable
fun SaysWhatWasNotSaved(toast: ToastHost) {
    val app = RoxyApp.get(LocalContext.current)
    androidx.compose.runtime.DisposableEffect(app.saveFailures, toast) {
        val hearing = app.saveFailures.hear { said -> toast.show(said.words, said.tryAgain?.let { again -> ToastAction("Try again", again) }) }
        onDispose { hearing.close() }
    }
}

/** What an update is doing, in a line: "Roxy TV 0.9.0 is available", "Downloading … · 42%". */
internal fun updateTitle(state: UpdateState): String {
    val update = updateOf(state) ?: return ""
    return when (state) {
        is UpdateState.Downloading -> "Downloading Roxy TV ${update.versionName}  ·  ${(state.fraction * 100).toInt()}%"
        is UpdateState.Ready -> if (state.installing) "Installing Roxy TV ${update.versionName}…" else "Roxy TV ${update.versionName} is ready to install"
        is UpdateState.Failed -> "Update failed  ·  ${state.message}"
        else -> "Roxy TV ${update.versionName} is available"
    }
}

/** What pressing the update's button does, as its word (null: nothing to press while it downloads or is handed to Android). */
internal fun updatePress(state: UpdateState): String? = when {
    state is UpdateState.Downloading || (state is UpdateState.Ready && state.installing) || state is UpdateState.None -> null
    state is UpdateState.Ready -> "Install"
    state is UpdateState.Failed -> "Retry"
    else -> "Update"
}

/** The update's button: Update, Install or Retry, in the accent's pill. */
@Composable
internal fun UpdatePill(state: UpdateState, onInstall: () -> Unit, tag: String) {
    val word = updatePress(state) ?: return
    Text(
        word, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ShowsColors.onAccent,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(ShowsColors.accent).clickable(onClick = onInstall).padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag),
    )
}

/**
 * Whether the Account page shows the update card at its top: while an update waits, when
 * the page was opened with it waiting ([shown]) or it came while the page was at its top.
 * One that comes while the page is scrolled down ("Check for updates" at its foot finds
 * it) is not put in above what is being read: it pushed the page down under the finger and
 * the row pressed out of sight (Drew 2026-12-17: "the settings page glitches out"). That
 * row offers it instead, and the card is there the next time the page is opened.
 */
internal fun updateCardShown(waiting: Boolean, shown: Boolean, atTop: Boolean): Boolean = waiting && (shown || atTop)

/**
 * An update at the top of the Account page: what it is, its notes and size, and Update
 * (then its progress, then Install once it is down: the installer opens by itself, this is
 * the way back if it was put away). "Not now" puts it and the tab's dot away for this build;
 * "Check for updates" under About offers it again.
 */
@Composable
fun UpdateCard(state: UpdateState, onInstall: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val update = updateOf(state) ?: return
    Column(modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RoxyColors.surface).testTag("update-card")) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.SystemUpdate, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(24.dp))
            Column(modifier = Modifier.weight(1f).padding(start = 14.dp, end = 12.dp)) {
                Text(updateTitle(state), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(update.notes.takeIf { it.isNotBlank() }, update.size.takeIf { it > 0 }?.let { formatBytes(it) }).joinToString("  ·  ")
                if (sub.isNotEmpty() && state !is UpdateState.Downloading) Text(sub, fontSize = 12.sp, color = RoxyColors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            // Nothing to press while it downloads or is being handed to Android.
            if (updatePress(state) != null) {
                UpdatePill(state, onInstall, tag = "update-install")
                Icon(Icons.Filled.Close, contentDescription = "Not now", tint = RoxyColors.muted, modifier = Modifier.padding(start = 6.dp).size(36.dp).clip(CircleShape).clickable(onClick = onDismiss).padding(8.dp))
            }
        }
        if (state is UpdateState.Downloading) {
            Box(modifier = Modifier.fillMaxWidth().height(3.dp).background(ChipGrey)) {
                Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(state.fraction.coerceIn(0.02f, 1f)).background(ShowsColors.accent))
            }
        }
    }
}
