package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.KeptLibrary
import tv.roxy.tv.music.SHOWING_KEPT
import tv.roxy.tv.music.musicAwayWords
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.rememberRetry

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

/**
 * The line over a page made of what is kept while the server is away: it says so, quietly,
 * so the page is not taken for the whole library. A press looks for the server again.
 */
@Composable
fun AwayNote(modifier: Modifier = Modifier, /** How far in from the page's sides (none where the list has its own margins). */ inset: androidx.compose.ui.unit.Dp = PhonePad) {
    val look = LocalMusicLook.current
    val app = RoxyApp.get(LocalContext.current)
    Row(
        modifier = modifier.fillMaxWidth().clickable(role = Role.Button) { app.server.checkSoon() }.padding(horizontal = inset, vertical = 6.dp).testTag("music-away-note"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = look.soft, modifier = Modifier.size(16.dp))
        Text(SHOWING_KEPT, fontSize = MusicType.small, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * The music side's page for the server away when nothing kept stands in for what was asked
 * for: what is wrong in the music's words, how many songs are on the phone, the way to them
 * ("On this phone"), and Try again. It reads itself again when the server is back.
 */
@Composable
fun MusicAwayPage(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val app = RoxyApp.get(LocalContext.current)
    val hasNetwork by app.server.hasNetwork.collectAsStateWithLifecycle()
    OnServerBack(onRetry)
    MusicAwayBody(hasNetwork, kept = LocalKeptIds.current.size, onRetry = rememberRetry(onRetry), open = LocalOpenKept.current, modifier = modifier)
}

/** That page with what it says handed in (a test, a drawing). [onRetry]: the word on its button and what it does. */
@Composable
internal fun MusicAwayBody(hasNetwork: Boolean, kept: Int, onRetry: Pair<String, () -> Unit>, open: (() -> Unit)?, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    val words = remember(hasNetwork, kept) { musicAwayWords(hasNetwork, kept) }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 36.dp, vertical = 32.dp).testTag("music-away"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = look.soft, modifier = Modifier.size(52.dp))
        Text(words.title, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = look.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp).testTag("music-away-title"))
        Text(words.body, fontSize = 14.sp, lineHeight = 21.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 22.dp).testTag("music-away-body"))
        if (open != null && kept > 0) {
            Row(
                modifier = Modifier.height(44.dp).clip(CircleShape).background(look.fill).clickable(role = Role.Button, onClick = open).padding(start = 16.dp, end = 20.dp).testTag("music-away-kept"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.DownloadDone, contentDescription = null, tint = look.onFill, modifier = Modifier.size(20.dp))
                Text("On this phone", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = look.onFill, modifier = Modifier.padding(start = 8.dp))
            }
        }
        val (word, retry) = onRetry
        Row(
            modifier = Modifier.padding(top = 8.dp).clip(CircleShape).clickable(role = Role.Button, onClick = retry).padding(horizontal = 14.dp, vertical = 10.dp).testTag("music-away-retry"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, tint = look.mid, modifier = Modifier.size(18.dp))
            Text(word, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/**
 * A page of the music side that could not be read: with the server away, the music's own
 * page (above); with it there, the app's error with Retry.
 */
@Composable
fun MusicLoadError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (rememberMusicAway()) MusicAwayPage(onRetry, modifier) else LoadError(message, onRetry, modifier)
}
