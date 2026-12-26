package tv.roxy.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.roxy.tv.api.ErrorWords
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.components.tryFocus
import tv.roxy.tv.ui.phone.GreyButton
import tv.roxy.tv.ui.phone.takesTouches
import tv.roxy.tv.ui.tv.TvButton

/** What a refusal's button says. */
internal fun refusalButton(action: RefusalAction): String = when (action) {
    RefusalAction.TryAgain -> "Try again"
    RefusalAction.SignIn -> "Sign in"
    RefusalAction.Back -> "Go back"
}

/**
 * The player stopped because the server would not open the video ([refusal]): its words
 * over a dim picture, the server's reference small under them, and the button the cause
 * asks for (Try again, Sign in, Go back), with Close beside it when that is not already
 * the way out. On the TV the button has the remote's focus (Drew's rule 8). The controls
 * give way to it: a seek bar over a video that cannot play said nothing.
 */
@Composable
internal fun RefusedPanel(refusal: Refusal, tv: Boolean, onAction: () -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    // Its touches are its own: under it a double tap still sought a video that was not there.
    Box(Modifier.fillMaxSize().takesTouches().background(Color(0xCC000000)).testTag("player-refused"), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = if (tv) 620.dp else 420.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(refusal.words.text, color = Color.White, fontSize = if (tv) 22.sp else 16.sp, lineHeight = if (tv) 30.sp else 22.sp, textAlign = TextAlign.Center)
            refusal.words.ref?.let {
                Text("${ErrorWords.REFERENCE} $it", color = Color(0xFFB0B3B8), fontSize = if (tv) 15.sp else 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).testTag("player-refused-ref"))
            }
            Row(Modifier.padding(top = if (tv) 26.dp else 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                val label = refusalButton(refusal.action)
                if (tv) {
                    TvButton(label, onClick = onAction, modifier = Modifier.focusRequester(focus).testTag("player-refused-action"))
                    if (refusal.action != RefusalAction.Back) TvButton("Close", onClick = onClose, modifier = Modifier.testTag("player-refused-close"))
                } else {
                    GreyButton(label, onClick = onAction, modifier = Modifier.testTag("player-refused-action"))
                    if (refusal.action != RefusalAction.Back) GreyButton("Close", onClick = onClose, modifier = Modifier.testTag("player-refused-close"))
                }
            }
        }
    }
    if (tv) LaunchedEffect(refusal) { retryEachFrame("player: refused") { focus.tryFocus() } }
}

/** The docked player's line: a refusal ("Couldn't play: …"), else the player's own line (reconnecting, waiting), else none. */
internal fun dockLine(refusal: Refusal?, osd: String?): String? = refusal?.let { "Couldn't play: ${it.words.text}" } ?: osd

/**
 * The docked player (and a picture-in-picture window) says why it is not playing: one or
 * two lines at its foot. It showed a spinner, then a black card with Play, and nothing
 * else (error audit PV-10).
 */
@Composable
internal fun DockNotice(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Text(
            text, color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 8.dp, vertical = 5.dp).testTag("dock-notice"),
        )
    }
}
