package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.KeptLibrary
import tv.roxy.tv.music.SHOWING_KEPT
import tv.roxy.tv.music.musicAwayWords
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.OfflineStrip
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.linkIcon
import tv.roxy.tv.ui.phone.rememberLink
import tv.roxy.tv.ui.phone.rememberRetry
import tv.roxy.tv.ui.phone.retryAction

/*
 * The music side with the server away (offline audit 2026-12-20, OM-2): its pages are made
 * of what is kept on the phone (music/KeptLibrary.kt), with a quiet line that says so, and a
 * page that cannot be made of anything kept is the music's own offline page: its own words
 * (no network is said as no network, OA-6) and a way to what is on the phone, not the shows'
 * page with its way to the video downloads.
 */

/** Whether the server is away just now (ServerStatus.online), as the music's pages go by it. */
@Composable
fun rememberMusicAway(): Boolean {
    val online by RoxyApp.get(LocalContext.current).server.online.collectAsStateWithLifecycle()
    return !online
}

/** What is kept on the phone as a library (KeptLibrary), following the kept songs, the kept groups and the profile in use. */
@Composable
fun rememberKeptLibrary(): KeptLibrary {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.keptSongs.index.collectAsStateWithLifecycle()
    val records by app.keptGroups.records.collectAsStateWithLifecycle()
    val profile = app.prefs.session.collectAsStateWithLifecycle().value.profileId
    return remember(index, records, profile) { KeptLibrary(index, app.keptGroups.list(index, records), profile) }
}

/** The kept library as it is now, for what reads it outside a page's drawing (a list read, a search). */
fun keptLibraryNow(app: RoxyApp): KeptLibrary {
    val index = app.keptSongs.index.value
    return KeptLibrary(index, app.keptGroups.list(index), app.prefs.session.value.profileId)
}

/** What the shared offline page and strip (ui/phone/Scene.kt) are drawn in on the music side: the song's colours. */
val musicScene: tv.roxy.tv.ui.phone.SceneLook
    @Composable @androidx.compose.runtime.ReadOnlyComposable get() = LocalMusicLook.current.let {
        tv.roxy.tv.ui.phone.SceneLook(page = it.page, card = it.card, glow = it.accent, words = it.text, soft = it.soft, fill = it.fill, onFill = it.onFill)
    }

/**
 * Over a page made of what is kept while the server is away: it says so, so the page is not
 * taken for the whole library. A press looks for the server again.
 */
@Composable
fun AwayNote(modifier: Modifier = Modifier, /** How far in from the page's sides (none where the list has its own margins). */ inset: androidx.compose.ui.unit.Dp = PhonePad) {
    val link = rememberLink()
    val (looking, retry) = rememberRetry {}
    OfflineStrip(linkIcon(link), tv.roxy.tv.data.linkWords(link).first, SHOWING_KEPT, looking, retry, modifier, look = musicScene, inset = inset, tag = "music-away-note")
}

/**
 * The music side's page for the server away when nothing kept stands in for what was asked
 * for: what is wrong, how many songs are on the phone, the way to them ("On this phone"),
 * and Try again. It reads itself again when the server is back.
 */
@Composable
fun MusicAwayPage(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val link = rememberLink()
    OnServerBack(onRetry)
    MusicAwayBody(link, kept = LocalKeptIds.current.size, onRetry = rememberRetry(onRetry), open = LocalOpenKept.current, modifier = modifier)
}

/** That page with what it says handed in (a test, a drawing). [onRetry]: whether it is looking just now, and what its button does. */
@Composable
internal fun MusicAwayBody(link: tv.roxy.tv.data.Link, kept: Int, onRetry: Pair<Boolean, () -> Unit>, open: (() -> Unit)?, modifier: Modifier = Modifier) {
    val words = remember(link, kept) { musicAwayWords(link, kept) }
    val (looking, retry) = onRetry
    val toKept = toKept(kept, open)
    val again = retryAction(looking, tag = "music-away-retry", onRetry = retry)
    Scene(linkIcon(link), words.title, words.body, modifier = modifier, look = musicScene, looking = looking, tag = "music-away", main = toKept ?: again, second = if (toKept != null) again else null)
}

/** The way to the songs on the phone, where there are any. */
private fun toKept(kept: Int, open: (() -> Unit)?): SceneAction? = if (open != null && kept > 0) SceneAction("On this phone", Icons.Filled.DownloadDone, tag = "music-away-kept", onClick = open) else null

/**
 * A page of the music side that could not be read: with the server away, the music's own
 * page (above); with it there, the app's error with Retry. Both lead to what is on the phone.
 */
@Composable
fun MusicLoadError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (rememberMusicAway()) MusicAwayPage(onRetry, modifier) else LoadError(message, onRetry, modifier, look = musicScene, second = toKept(LocalKeptIds.current.size, LocalOpenKept.current))
}
