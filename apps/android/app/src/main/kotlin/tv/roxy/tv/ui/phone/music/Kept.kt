package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.outlined.MusicNote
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
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.KeptWait
import androidx.compose.ui.text.style.TextOverflow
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
 * The way to what is on the phone, as a card on Home (a page that could not be read has it as
 * a button: MusicLoadError in Away.kt).
 * Nothing when nothing is kept, or where there is no way to the page.
 */
@Composable
fun KeptCard(modifier: Modifier = Modifier) {
    val open = LocalOpenKept.current ?: return
    val here = LocalKeptIds.current.size
    if (here == 0) return
    BlockCard("On this phone", plural(here, "song"), Icons.Filled.DownloadDone, androidx.compose.ui.graphics.Color(0xFF3E9BE9), modifier.fillMaxWidth().testTag("kept-card"), onClick = open)
}

/**
 * What the page says under its name: how many songs and how long, and what is still to
 * come (being fetched, or waiting and for what: [waits]) or did not come. Songs that only
 * wait for the Wi-Fi were said to be "being fetched" (error audit 2026-12-20, PM-5).
 */
fun keptSays(index: KeptIndex, waits: KeptWait? = null, /** The fetching was paused by hand (OM-6). */ paused: Boolean = false): String {
    val here = index.kept
    val failed = index.songs.values.count { it.state == KeptState.Failed }
    val fetching = index.songs.values.any { it.state == KeptState.Fetching }
    return listOfNotNull(
        plural(here.size, "song") + (if (here.isNotEmpty()) "  ·  " + longDuration(here.sumOf { it.track.measuredMs ?: it.track.durationMs }) else "") +
            // And the room they take (the copies as they are on the phone).
            here.sumOf { maxOf(it.bytes, it.track.size) }.let { if (it > 0) "  ·  " + tv.roxy.tv.data.downloads.formatBytes(it) else "" },
        index.waiting.takeIf { it > 0 }?.let { n ->
            when {
                paused -> (if (n == 1) "1 more waits" else "$n more wait") + ": paused"
                fetching || waits == null -> if (n == 1) "1 more is being fetched" else "$n more are being fetched"
                waits == KeptWait.Wifi -> (if (n == 1) "1 more waits" else "$n more wait") + " for Wi-Fi"
                waits == KeptWait.Network -> (if (n == 1) "1 more waits" else "$n more wait") + " for a network connection"
                else -> (if (n == 1) "1 more waits" else "$n more wait") + " for you to sign in"
            }
        },
        failed.takeIf { it > 0 }?.let { if (it == 1) "1 could not be kept" else "$it could not be kept" },
    ).joinToString("\n")
}

@Composable
fun MusicKeptPage(bottomInset: Dp, onBack: () -> Unit, /** Opens a kept group's page (an album's, a playlist's, the liked songs'). */ onOpenGroup: (tv.roxy.tv.music.KeptGroup) -> Unit = {}) {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.keptSongs.index.collectAsStateWithLifecycle()
    val records by app.keptGroups.records.collectAsStateWithLifecycle()
    val groups = remember(index, records) { app.keptGroups.list(index, records) }
    val keep = LocalMenus.current?.keep
    val waits by app.keptSongs.waiting.collectAsStateWithLifecycle()
    val batch by app.keptSongs.batch.collectAsStateWithLifecycle()
    val paused by app.keptSongs.paused.collectAsStateWithLifecycle()
    val context = LocalContext.current
    MusicKeptBody(
        index, bottomInset, onBack, groups = groups, onOpenGroup = onOpenGroup, onLetGoGroup = { g -> keep?.askToLetGo(GroupRef(g.key, g.title, g.art)) },
        waits = waits, onTryAgain = app.keptSongs::retry, onTryAll = { app.keptSongs.retry() }, onRemove = app.keptSongs::dropSong,
        batch = batch, paused = paused,
        onPause = { app.keptSongs.pause(); tv.roxy.tv.music.KeptService.showPaused(context, app.keptSongs.batch.value) },
        onResume = { tv.roxy.tv.music.KeptService.showPaused(context, null); app.keptSongs.resume() },
        onCancel = { tv.roxy.tv.music.KeptService.showPaused(context, null); app.keptGroups.cancelComing() },
    )
}

/**
 * The batch being kept, as a whole, at the head of the page (OM-6): how many of its songs
 * are here and how much of its room, a bar, Pause (or Resume) and Cancel, which asks first
 * and says what goes and what stays.
 */
@Composable
private fun BatchRow(batch: tv.roxy.tv.music.BatchProgress, paused: Boolean, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    val look = LocalMusicLook.current
    val sheet = LocalSheet.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp).clip(MusicShape.card).background(look.card).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp).testTag("kept-batch")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    (if (paused) "Paused: " else "Keeping ") + "${batch.here} of ${batch.songs} songs",
                    fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, modifier = Modifier.testTag("kept-batch-says"),
                )
                if (batch.bytes > 0) Text(tv.roxy.tv.data.downloads.formatBytes(batch.hereBytes) + " of " + tv.roxy.tv.data.downloads.formatBytes(batch.bytes), fontSize = MusicType.small, color = look.soft, maxLines = 1)
            }
            if (paused) WordButton("Resume", "Resume keeping", "kept-batch-resume", onResume) else WordButton("Pause", "Pause keeping", "kept-batch-pause", onPause)
            WordButton("Cancel", "Stop keeping what has not come", "kept-batch-cancel") {
                sheet.show(
                    SheetAsk(
                        "Stop keeping these songs?", null,
                        listOf(SheetEntry("Stop keeping them", danger = true, second = true) { onCancel() }, SheetEntry("Keep it going") {}),
                        note = tv.roxy.tv.music.cancelWords(batch),
                    ),
                )
            }
        }
        val done = if (batch.bytes > 0) batch.hereBytes.toFloat() / batch.bytes else if (batch.songs > 0) batch.here.toFloat() / batch.songs else 0f
        Box(modifier = Modifier.padding(top = 8.dp, end = 8.dp).fillMaxWidth().height(3.dp).clip(MusicShape.chip).background(look.text.copy(alpha = 0.12f))) {
            Box(modifier = Modifier.fillMaxWidth(done.coerceIn(0f, 1f)).height(3.dp).background(look.accent))
        }
    }
}

/**
 * A song that could not be kept, on the page of what is kept: its name, why in a person's
 * words, and Try again (PM-4: it said only "1 could not be fetched", with no song named,
 * no reason and nothing to press). Remove when it is kept for its own sake.
 */
@Composable
private fun NotKeptRow(song: KeptSong, modifier: Modifier, onTryAgain: () -> Unit, onRemove: (() -> Unit)?) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp).clip(MusicShape.card).background(look.card).padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp).testTag("kept-failed-row"), verticalAlignment = Alignment.CenterVertically) {
        Cover(song.track.art, song.track.title, 46.dp, shape = MusicShape.smallCover)
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
            Text(song.track.title.ifBlank { "A song" }, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (song.track.artist.isNotEmpty()) Text(song.track.artist, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.why ?: "It could not be fetched.", fontSize = MusicType.small, lineHeight = 15.sp, color = look.accent, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("kept-failed-why"))
        }
        WordButton("Try again", "Try again: " + song.track.title, "kept-again", onTryAgain)
        if (onRemove != null) WordButton("Remove", "Remove from the phone: " + song.track.title, "kept-remove", onRemove)
    }
}

@Composable
internal fun MusicKeptBody(
    index: KeptIndex, bottomInset: Dp, onBack: () -> Unit = {},
    /** The albums, playlists and liked songs kept whole (KeptGroups.list), each with how it stands and a way to let it go. */
    groups: List<tv.roxy.tv.music.KeptGroup> = emptyList(), onOpenGroup: (tv.roxy.tv.music.KeptGroup) -> Unit = {}, onLetGoGroup: (tv.roxy.tv.music.KeptGroup) -> Unit = {},
    /** What the songs that wait wait for (KeptSongs.waiting), and what can be done about those that could not be kept. */
    waits: KeptWait? = null, onTryAgain: (String) -> Unit = {}, onTryAll: () -> Unit = {}, onRemove: (String) -> Unit = {},
    /** The batch being kept as a whole, whether it was paused by hand, and its Pause, Resume and Cancel (OM-6). */
    batch: tv.roxy.tv.music.BatchProgress = tv.roxy.tv.music.BatchProgress(), paused: Boolean = false,
    onPause: () -> Unit = {}, onResume: () -> Unit = {}, onCancel: () -> Unit = {},
) {
    val look = LocalMusicLook.current
    // The songs that are here, the one kept last first: what a press plays is this list.
    val tracks = remember(index.kept.map { it.track.id }) { index.kept.map { it.track } }
    ReadPage(Read.Ready(index), onBack, onRetry = {}, skeleton = {}) { now ->
        val marked = rememberMarked(tracks, null)
        val across = songsAcross()
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-kept"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                Column(modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 20.dp)) {
                    Text("On this phone", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = look.text)
                    Text(keptSays(now, waits, paused), fontSize = 13.sp, lineHeight = 18.sp, color = look.soft, modifier = Modifier.padding(top = 4.dp).testTag("kept-says"))
                }
            }
            if (batch.left > 0 && batch.songs > 1 || paused && batch.left > 0) item(key = "batch") { BatchRow(batch, paused, onPause, onResume, onCancel) }
            item(key = "play") { PlayButtons(tracks, null) }
            // What could not be kept, first: each with why, and a way to try again.
            val failed = now.songs.values.filter { it.state == KeptState.Failed }
            if (failed.isNotEmpty()) {
                item(key = "failed-head") {
                    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Could not be kept", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.text, modifier = Modifier.weight(1f))
                        if (failed.size > 1) WordButton("Try all again", "Try all again", "kept-again-all", onTryAll)
                    }
                }
                lines(failed.size, across, 0.dp, key = { "failed-" + failed[it].track.id }, contentType = "failed") { i, row ->
                    val f = failed[i]
                    NotKeptRow(f, row, onTryAgain = { onTryAgain(f.track.id) }, onRemove = if (KEPT_ALONE in f.groups) ({ onRemove(f.track.id) }) else null)
                }
            }
            keptGroups(across, groups, now, onOpenGroup, onLetGoGroup)
            if (groups.isNotEmpty() && tracks.isNotEmpty()) item(key = "songs-head") { RowHead("Songs", androidx.compose.material.icons.Icons.Outlined.MusicNote, count = tracks.size) }
            songs(across, tracks, null, marked)
            if (now.songs.isEmpty()) item(key = "none") {
                Text(
                    "Nothing is kept on this phone yet. A song's menu, an album's and a playlist's have \"Keep on the phone\": what is kept plays with the server away too.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
    }
}
