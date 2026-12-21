package tv.roxy.tv.ui.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import timber.log.Timber
import tv.roxy.tv.RoxyApp

/*
 * Watched state and the Watchlist change from many places (card menus, title pages, the
 * episode list, the bookmark button), on the phone and on the TV. Every change goes through
 * these, so every list and title page on screen refreshes: Home, Browse, My Lists, the
 * series / movie / episode pages. And every one the server does not take is said where the
 * person is (SaveFailures: the phone's toast, the TV's words at the foot of the screen): the
 * menu closed, nothing changed and only the log knew (error audit 2026-12-20, PV-5, TV-5).
 */

/** Mark watched / unwatched (a show or season: every episode under it), then refresh everywhere. */
suspend fun RoxyApp.markWatched(itemId: String, on: Boolean): Result<Unit> =
    runCatching { api.setPlayed(itemId, on) }
        .recoverCatching { e ->
            // Away from the server, "watched" on a download is kept on this device and sent
            // when the server is back, like the progress of an episode played offline.
            // ("Unwatched" has no such report to queue, and nothing is known of other titles.)
            if (!markWatchedOffline(e, on, downloaded = downloads.entry(itemId)?.isDone == true)) throw e
            // Written to disk before this returns (a kill right after keeps it), and not on the main thread (six-area audit L10).
            if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { downloads.recordProgress(itemId, 0, reportedToServer = false, played = true, durableNow = true) }) throw e
        }
        .onSuccess { items.userDataChanged() }
        .onFailure { Timber.w(it, "mark watched failed"); notSaved(if (on) "Couldn't mark it as watched" else "Couldn't mark it as unwatched", it) }

/** A failed "mark watched" that can wait on this device: the server did not answer (not: it refused), and the item is a download. */
internal fun markWatchedOffline(failure: Throwable, on: Boolean, downloaded: Boolean): Boolean =
    on && downloaded && failure is java.io.IOException && failure !is tv.roxy.tv.api.ApiException

/** Add to / remove from the Watchlist, then refresh everywhere. */
suspend fun RoxyApp.setWatchlist(itemId: String, on: Boolean): Result<Unit> =
    runCatching { api.setFavorite(itemId, on) }
        .onSuccess { items.userDataChanged() }
        .onFailure { Timber.w(it, "watchlist failed"); notSaved(if (on) "Couldn't add it to your Watchlist" else "Couldn't remove it from your Watchlist", it) }

/** Take a Continue Watching card's show (or film) off it until it is played again, then refresh everywhere. */
suspend fun RoxyApp.removeFromContinue(itemId: String): Result<Unit> =
    runCatching { api.removeFromContinue(itemId) }
        .onSuccess { items.userDataChanged() }
        .onFailure { Timber.w(it, "remove from Continue Watching failed"); notSaved("Couldn't remove it from Continue Watching", it) }

/** A save that did not take is said (not when it was given up: the page went, and the press with it). */
private fun RoxyApp.notSaved(what: String, t: Throwable) {
    if (t is kotlinx.coroutines.CancellationException) return
    saveFailures.tell(what, t)
}

/** Runs [action] each time watched state or the Watchlist changes after this screen appeared. */
@Composable
fun OnUserDataChanged(action: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val n by app.items.changes.collectAsStateWithLifecycle()
    val start = remember { n }
    LaunchedEffect(n) { if (n != start) action() }
}
