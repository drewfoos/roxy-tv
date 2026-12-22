package tv.roxy.tv.ui.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Link
import tv.roxy.tv.data.OfflineWords
import tv.roxy.tv.data.linkOf
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.shortEpisode
import tv.roxy.tv.data.offlineWords
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.theme.RoxyColors

/*
 * The phone with the server out of reach: a crossed-out cloud in the tabs' heads and a
 * word in passing when it goes and comes back (Notices.kt; no strip at the screen's foot,
 * where the music's player lies), pages that say "You're offline" and point at the
 * downloads, and the downloads themselves standing in wherever they can.
 */

/** Where an offline page sends people: the Downloads page, or one downloaded title. */
class OfflineNav(val downloads: () -> Unit, val title: (String) -> Unit)

/** Set by PhoneRoot; null in previews and tests (the buttons that need it are left out). */
val LocalOfflineNav = staticCompositionLocalOf<OfflineNav?> { null }

/** What stands between the phone and Roxy just now ([Link]), followed. */
@Composable
fun rememberLink(): Link {
    val server = RoxyApp.get(LocalContext.current).server
    val online by server.online.collectAsStateWithLifecycle()
    val hasNetwork by server.hasNetwork.collectAsStateWithLifecycle()
    val airplane by server.airplane.collectAsStateWithLifecycle()
    val internet by server.internet.collectAsStateWithLifecycle()
    return linkOf(online, hasNetwork, airplane, internet)
}

/**
 * Whether the server is away just now. A page that has nothing to show yet says so at once
 * then, and never that it is loading: on a plane every page opened on its circle or its
 * grey blocks and stood there for as long as the look for the server took.
 */
@Composable
fun rememberAway(): Boolean = rememberLink() != Link.Online

/** The offline notices' words for the phone as it is now (see [offlineWords]). */
@Composable
fun rememberOfflineWords(link: Link = rememberLink()): OfflineWords {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.downloads.settled.collectAsStateWithLifecycle()
    return remember(link, index) { offlineWords(link, index.entries.values.count { it.isDone }) }
}

/** "Try again" and whether it is looking just now: the answer takes up to a few seconds either way. */
@Composable
fun rememberRetry(onRetry: () -> Unit): Pair<Boolean, () -> Unit> {
    val app = RoxyApp.get(LocalContext.current)
    var checking by remember { mutableStateOf(0) }
    LaunchedEffect(checking) { if (checking > 0) { delay(2500); checking = 0 } }
    return (checking > 0) to { checking++; app.server.checkSoon(); onRetry() }
}

/** The quiet "Try again" of a page whose main button leads to what is on the phone; the main one where there is nothing there. */
fun retryAction(looking: Boolean, tag: String = "", onRetry: () -> Unit) = SceneAction(if (looking) "Looking…" else "Try again", Icons.Filled.Refresh, tag, onRetry)

/**
 * A page that cannot load because the server is away: what is wrong, the way to the
 * downloads when there are any, and Try again. The page reloads by itself when the server
 * is back (its caller's OnServerBack). [bottomInset]: what the bars cover at its foot.
 */
@Composable
fun OfflinePage(onRetry: () -> Unit, modifier: Modifier = Modifier, bottomInset: Dp = LocalBarsInset.current) {
    val link = rememberLink()
    val words = rememberOfflineWords(link)
    val nav = LocalOfflineNav.current
    val index by RoxyApp.get(LocalContext.current).downloads.settled.collectAsStateWithLifecycle()
    val some = remember(index) { index.entries.values.any { it.isDone } }
    val (looking, retry) = rememberRetry(onRetry)
    val toDownloads = if (nav != null && some) SceneAction("Go to Downloads", Icons.Outlined.Download, onClick = nav.downloads) else null
    Scene(
        linkIcon(link), words.title, words.body, modifier = modifier, bottomInset = bottomInset, looking = looking, tag = "offline",
        main = toDownloads ?: retryAction(looking, onRetry = retry), second = if (toDownloads != null) retryAction(looking, onRetry = retry) else null,
    )
}

/** Over a Home made of downloads: what is wrong, that the page shows downloads, and Try again. */
@Composable
fun OfflineNote(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val link = rememberLink()
    val words = rememberOfflineWords(link)
    val (looking, retry) = rememberRetry(onRetry)
    OfflineStrip(linkIcon(link), words.title, words.short, looking, retry, modifier)
}

/** A row's heading with "See all" at its end. */
@Composable
fun RowHeading(title: String, modifier: Modifier = Modifier, onSeeAll: (() -> Unit)? = null) {
    Row(modifier = modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad - 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.weight(1f))
        if (onSeeAll != null) Row(modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onSeeAll).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("See all", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted)
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(20.dp))
        }
    }
}
