package tv.roxy.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * [read]s what a page shows as the page is put up, and again each time it comes back to the
 * front (from the player, from another app). The opening is not left to the page's first
 * "resumed": Navigation says that only once the page has slid in, a third of a second in
 * which a page whose answer was at hand stood there without it.
 */
@Composable
fun ReadsWhenShown(read: () -> Unit) {
    val latest by rememberUpdatedState(read)
    val opening = remember { booleanArrayOf(true) } // (the first "resumed" belongs to the reading below)
    LaunchedEffect(Unit) { latest() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (opening[0]) opening[0] = false else latest() }
}
