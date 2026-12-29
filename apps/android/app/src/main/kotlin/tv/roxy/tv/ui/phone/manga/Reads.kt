package tv.roxy.tv.ui.phone.manga

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.data.friendlyError
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.components.ReadsWhenShown

/**
 * One answer of the server's that a page shows: as it was last time at once ([kept]), and
 * as it is now when it has come. Read as the page opens, each time it comes back to the
 * front, and when the server is back; a failure is a page's only while there is nothing
 * to show.
 */
@Stable
internal class Read<T>(kept: T?, private val scope: CoroutineScope, private val what: String, private val keep: (T) -> Unit, private val ask: suspend () -> T) {
    var value by mutableStateOf(kept)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** Read because it was asked for by hand: the page's circle turns. */
    var refreshing by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun again(byHand: Boolean = false) {
        job?.cancel()
        if (byHand) refreshing = true
        job = scope.launch {
            try {
                val now = ask()
                value = now
                error = null
                keep(now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("manga: %s could not be read: %s", what, e.message)
                error = friendlyError(e, what)
            }
            refreshing = false
        }
    }

    /** What a press just changed, shown before the server has said it back. */
    fun put(now: T) { value = now; keep(now) }
}

/** [key]: what is read; another one is read anew. [on]: nothing is asked while it is false. */
@Composable
internal fun <T> rememberRead(key: Any?, what: String, kept: () -> T?, keep: (T) -> Unit, on: Boolean = true, ask: suspend () -> T): Read<T> {
    val scope = rememberCoroutineScope()
    val read = remember(key) { Read(kept(), scope, what, keep, ask) }
    if (on) {
        ReadsWhenShown { read.again() }
        OnServerBack { read.again() }
    }
    return read
}
