package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material3.Icon
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.ui.phone.PhonePad

/*
 * The songs kept on the phone (music/Kept.kt), as a page: what is here plays with the
 * server there or not, so this page reads nothing from the server and is the one page of
 * the music's side that is whole when the phone is away from it.
 */

/** The ids of the songs whose copy is on the phone: a row's mark goes by it, and so does whether there is anything to show here. */
val LocalKeptIds = compositionLocalOf<Set<String>> { emptySet() }

/** Opens the page of what is kept on the phone. Set by the phone's shell; null where there is no way to it (a page drawn on its own). */
val LocalOpenKept = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The way to what is on the phone, as a card: on the Playlists tab under the liked songs,
 * and over a page that could not be read (with the server away it is the music there is).
 * Nothing when nothing is kept, or where there is no way to the page.
 */
@Composable
fun KeptCard(modifier: Modifier = Modifier) {
    val open = LocalOpenKept.current ?: return
    val here = LocalKeptIds.current.size
    if (here == 0) return
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().tile(open).cardShape(look).padding(10.dp).testTag("kept-card"), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(54.dp).clip(MusicShape.smallCover).background(look.pill), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.DownloadDone, contentDescription = null, tint = look.accent, modifier = Modifier.size(26.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text("On this phone", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = look.text)
            Text(plural(here, "song"), fontSize = 12.sp, lineHeight = 16.sp, color = look.soft)
        }
    }
}

/** What the page says under its name: how many songs and how long, and what is still to come or did not come. */
fun keptSays(index: KeptIndex): String {
    val here = index.kept
    val failed = index.songs.values.count { it.state == KeptState.Failed }
    return listOfNotNull(
        plural(here.size, "song") + if (here.isNotEmpty()) "  ·  " + longDuration(here.sumOf { it.track.measuredMs ?: it.track.durationMs }) else "",
        index.waiting.takeIf { it > 0 }?.let { if (it == 1) "1 more is being fetched" else "$it more are being fetched" },
        failed.takeIf { it > 0 }?.let { if (it == 1) "1 could not be fetched" else "$it could not be fetched" },
    ).joinToString("\n")
}

@Composable
fun MusicKeptPage(bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.keptSongs.index.collectAsStateWithLifecycle()
    MusicKeptBody(index, bottomInset, onBack)
}

@Composable
internal fun MusicKeptBody(index: KeptIndex, bottomInset: Dp, onBack: () -> Unit = {}) {
    val look = LocalMusicLook.current
    // The songs that are here, the one kept last first: what a press plays is this list.
    val tracks = remember(index.kept.map { it.track.id }) { index.kept.map { it.track } }
    ReadPage(Read.Ready(index), onBack, onRetry = {}, skeleton = {}) { now ->
        val marked = rememberMarked(tracks, null)
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-kept"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                Column(modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 20.dp)) {
                    Text("On this phone", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = look.text)
                    Text(keptSays(now), fontSize = 13.sp, lineHeight = 18.sp, color = look.soft, modifier = Modifier.padding(top = 4.dp).testTag("kept-says"))
                }
            }
            item(key = "play") { PlayButtons(tracks, null) }
            songs(tracks, null, marked)
            if (now.songs.isEmpty()) item(key = "none") {
                Text(
                    "Nothing is kept on this phone yet. A song's menu, an album's and a playlist's have \"Keep on the phone\": what is kept plays with the server away too.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
    }
}
