package tv.roxy.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * Runs [step] every [everyMs] while [on], and only while the page is on screen (its
 * lifecycle at least STARTED); back on screen it goes on. A page's `delay()` loop does not
 * stop when the app is left, unlike its frames: in a process kept running (music playing, a
 * download) it asked the server every few seconds for nobody (six-area audit L, the library
 * scan's poll).
 */
@Composable
fun PollWhileOnScreen(on: Boolean, everyMs: Long, step: suspend () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(step)
    LaunchedEffect(on, lifecycle, everyMs) {
        if (!on) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { delay(everyMs); latest() }
        }
    }
}
