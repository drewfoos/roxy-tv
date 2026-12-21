package tv.roxy.tv.ui.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.DownloadedTitle
import tv.roxy.tv.data.downloads.formatBytes
import tv.roxy.tv.data.downloads.underWay
import tv.roxy.tv.data.downloads.upNextOf
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.music.KeepRing
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.MoreButton
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.MusicType
import tv.roxy.tv.ui.phone.music.RowHead
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.plural
import tv.roxy.tv.ui.phone.music.songRow
import tv.roxy.tv.ui.phone.music.tile
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/*
 * The Downloads pages: what is on the phone, and one show's (or film's) downloads. Built
 * as the music side's pages of what is on the phone are (Drew 2026-12-21: "we can take
 * inspiration from music player to make downloads section look better (get it up to the
 * standard)"): a head that says what is here and how big, a bar with how many and what can
 * be done with all of them, heads over the sections, titles as framed pictures with their
 * state and a ring while they come in, episodes as bands across the page, a menu that
 * rises in the side's sheet, a press held down to choose several. In the shows' own look:
 * their page, cards and words, and the controls in the shows' accent (ShowsColors), which
 * is the song's while the music's bar is on the screen.
 *
 * And what the offline audit asked of them (2026-12-20, OV-9 and OV-10): "Delete watched"
 * with the room it frees, on the page and on a show; several chosen at once (a press held
 * down) to delete or pause; Pause all / Resume all; the room left once the queue is in; a
 * show's page with no big blue mark on every row (everything there is on the phone: a row
 * says only what is not done).
 */

// ---- What the pages say (pure: DownloadsPagesTest).

/** The downloads on the phone that are watched to the end: what "Delete watched" takes away. */
fun watchedOnThePhone(entries: Collection<DownloadEntry>): List<DownloadEntry> = entries.filter { it.isDone && it.item.isWatched }

/** The room [entries] take on the phone now. */
fun roomOf(entries: Collection<DownloadEntry>): Long = entries.sumOf { if (it.isDone) it.bytesTotal else it.bytesDone }

/** What the downloads not done yet (and not failed) still need: the room the queue is still to take. */
fun stillToCome(entries: Collection<DownloadEntry>): Long =
    entries.filter { !it.isDone && it.state != DownloadState.Failed }.sumOf { (it.bytesTotal - it.bytesDone).coerceAtLeast(0L) }

/** "3 episodes", "1 movie": what [entries] are, counted. */
fun downloadsCounted(entries: Collection<DownloadEntry>): String {
    val films = entries.count { it.item.isMovie }
    val episodes = entries.size - films
    return listOfNotNull(episodes.takeIf { it > 0 }?.let { plural(it, "episode") }, films.takeIf { it > 0 }?.let { plural(it, "movie") }).joinToString(" and ").ifEmpty { "Nothing" }
}

/**
 * What the Downloads page says under its name: the shows and movies and the room they
 * take, then (a line each) what is still coming in or waiting, and what failed.
 */
fun downloadsSays(titles: List<DownloadedTitle>): String {
    val all = titles.flatMap { it.entries }
    val films = titles.count { it.title.isMovie }
    val shows = titles.size - films
    val first = listOfNotNull(shows.takeIf { it > 0 }?.let { plural(it, "show") }, films.takeIf { it > 0 }?.let { plural(it, "movie") }, formatBytes(roomOf(all))).joinToString("  ·  ")
    val failed = all.count { it.state == DownloadState.Failed }
    val paused = all.count { it.state == DownloadState.Paused }
    return listOfNotNull(
        first,
        underWay(all).words().takeIf { it.isNotEmpty() },
        paused.takeIf { it > 0 }?.let { "$it paused" },
        failed.takeIf { it > 0 }?.let { if (it == 1) "1 could not be downloaded" else "$it could not be downloaded" },
    ).joinToString("\n")
}

/** A title's line under its name: "3 episodes · 930 MB", "Movie · 2019 · 1.9 GB". */
fun titleHolds(t: DownloadedTitle): String =
    if (t.title.isMovie) listOfNotNull("Movie", t.title.year?.toString(), formatBytes(t.bytes)).joinToString("  ·  ")
    else listOfNotNull(plural(t.doneCount, "episode"), formatBytes(t.bytes)).joinToString("  ·  ")

/** How a title's downloads stand when not all are in: what comes, what waits, what is paused or failed; null when every one is here. */
fun titleState(entries: List<DownloadEntry>): String? {
    val under = underWay(entries)
    val paused = entries.count { it.state == DownloadState.Paused }
    val failed = entries.count { it.state == DownloadState.Failed }
    val coming = entries.filter { !it.isDone && it.state != DownloadState.Failed }
    val pct = coming.sumOf { it.bytesTotal }.takeIf { it > 0 }?.let { total -> (coming.sumOf { it.bytesDone } * 100 / total).toInt() }
    return listOfNotNull(
        under.words().takeIf { it.isNotEmpty() }?.let { if (under.coming > 0 && pct != null) "$it  ·  $pct%" else it },
        paused.takeIf { it > 0 }?.let { "$it paused" },
        failed.takeIf { it > 0 }?.let { "$it failed" },
    ).joinToString("  ·  ").ifEmpty { null }
}

/** The room left on the phone once the queue is in: [free] less what is still to come (below zero: it will not all fit). */
fun freeAfterQueue(free: Long, entries: Collection<DownloadEntry>): Long = free - stillToCome(entries)

/** A queued entry says why it waits: the server is away, or it is retrying after a dropped connection. */
private fun queuedWord(e: DownloadEntry): String = when {
    e.error == tv.roxy.tv.data.downloads.DownloadService.WAITING_FOR_SERVER -> "Waiting for Roxy"
    e.error != null -> "Retrying"
    else -> "Queued"
}

/** One download's state in a few words: its size when it is here, else how far it is or what it waits for. */
internal fun entryLine(e: DownloadEntry): String = when (e.state) {
    DownloadState.Done -> formatBytes(e.bytesTotal)
    DownloadState.Downloading -> "Downloading  ·  ${(e.fraction * 100).toInt()}%"
    DownloadState.Queued -> queuedWord(e) + if (e.bytesDone > 0) "  ·  ${(e.fraction * 100).toInt()}%" else ""
    DownloadState.Paused -> "Paused  ·  ${(e.fraction * 100).toInt()}%"
    DownloadState.WaitingForWifi -> "Waiting for Wi-Fi"
    DownloadState.Failed -> "Failed"
}

// ---- The shows' own look for these pages: their surfaces and words (the controls take ShowsColors).

private val Card = RoxyColors.surface
private val CardHigh = RoxyColors.surfaceHigh
private val Words = RoxyColors.onBackground
private val Soft = RoxyColors.muted

/** What a page asks before it takes something away (a dialog that says how much room it frees). */
private class Ask(val title: String, val text: String, val confirm: String, val then: () -> Unit)

/**
 * The Downloads page: shows and movies on this phone, the newest first, with what is still
 * coming in. Works entirely from the local index. [onBack] null: it is My Lists' Downloads
 * tab, under that page's head and tabs.
 */
@Composable
fun PhoneDownloads(onBack: (() -> Unit)?, onOpenTitle: (String) -> Unit, onBrowse: () -> Unit, bottomInset: Dp = 0.dp) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val index by app.downloads.index.collectAsStateWithLifecycle()
    val wifiOnly by app.prefs.downloadsWifiOnly.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val titles = remember(index) { app.downloads.titles() }
    val online by app.server.online.collectAsStateWithLifecycle()
    // A show known only by an episode's word of it (see filedUnderTheirSeries) is read from the
    // server while it answers, with its pictures saved for offline.
    LaunchedEffect(online) { if (online) { app.downloads.mendTitles(app.api); app.downloads.learnWatchState(app.api) } }
    val sheet = LocalSheet.current
    // The titles chosen by a press held down (null: none is being chosen). A title stands for all its downloads.
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    BackHandler(enabled = chosen != null) { chosen = null }
    // A title deleted meanwhile is no longer among those chosen (the choosing itself goes on: progress changes the list every moment).
    LaunchedEffect(titles) { chosen = chosen?.filter { id -> titles.any { it.id == id } }?.toSet() }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var confirmTitle by remember { mutableStateOf<DownloadedTitle?>(null) }
    val all = remember(titles) { titles.flatMap { it.entries } }
    val watched = remember(all) { watchedOnThePhone(all) }
    fun play(item: Item) { scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } } }
    fun askDeleteWatched(of: List<DownloadEntry>) {
        ask = Ask(
            "Delete watched downloads?", "${downloadsCounted(of)} you have watched (${formatBytes(roomOf(of))}) will be removed from this phone.", "Delete",
        ) { app.downloads.deleteItems(of.map { it.itemId }) }
    }
    fun pick(t: DownloadedTitle) { chosen = chosen?.let { if (t.id in it) (it - t.id).takeIf { s -> s.isNotEmpty() } else it + t.id } }
    fun titleMenu(t: DownloadedTitle) {
        val movie = t.title.isMovie
        val active = t.entries.filter { it.state.isActive }
        val stopped = t.entries.filter { it.state == DownloadState.Paused || it.state == DownloadState.Failed }
        val seen = watchedOnThePhone(t.entries)
        val failedWhy = t.entries.firstOrNull { it.state == DownloadState.Failed }?.error
        sheet.show(
            SheetAsk(
                t.title.title, titleHolds(t), note = listOfNotNull(titleState(t.entries), failedWhy).joinToString("\n").ifEmpty { null },
                entries = buildList {
                    if (movie && t.entries.single().isDone) add(SheetEntry("Play", icon = Icons.Filled.PlayArrow) { play(t.entries.single().item) })
                    if (!movie) add(SheetEntry("Open", icon = Icons.Outlined.OpenInNew) { onOpenTitle(t.id) })
                    if (active.isNotEmpty()) add(SheetEntry(if (active.size == 1) "Pause download" else "Pause downloads", icon = Icons.Filled.Pause) { app.downloads.pauseAll(active.map { it.itemId }) })
                    if (stopped.isNotEmpty()) add(SheetEntry(if (stopped.all { it.state == DownloadState.Failed }) "Try again" else "Resume", icon = Icons.Filled.Refresh) { app.downloads.resumeAll(stopped.map { it.itemId }) })
                    if (!movie && seen.isNotEmpty()) add(SheetEntry("Delete watched", icon = Icons.Outlined.CheckCircle, detail = plural(seen.size, "episode") + "  ·  " + formatBytes(roomOf(seen))) { askDeleteWatched(seen) })
                    add(SheetEntry("Choose several", icon = Icons.Filled.Check) { chosen = setOf(t.id) })
                    add(SheetEntry(if (movie) "Delete download" else "Delete downloads", icon = Icons.Filled.Delete, danger = true) { confirmTitle = t })
                },
            ),
        )
    }
    fun pageMenu() {
        val active = all.filter { it.state.isActive }
        val paused = all.filter { it.state == DownloadState.Paused }
        val failed = all.filter { it.state == DownloadState.Failed }
        sheet.show(
            SheetAsk(
                "Downloads", downloadsSays(titles).lineSequence().first(),
                entries = buildList {
                    if (active.isNotEmpty()) add(SheetEntry("Pause all", icon = Icons.Filled.Pause, detail = plural(active.size, "download")) { app.downloads.pauseAll(active.map { it.itemId }) })
                    if (paused.isNotEmpty()) add(SheetEntry("Resume all", icon = Icons.Filled.PlayArrow, detail = plural(paused.size, "download")) { app.downloads.resumeAll(paused.map { it.itemId }) })
                    if (failed.isNotEmpty()) add(SheetEntry("Try the failed ones again", icon = Icons.Filled.Refresh, detail = failed.size.toString()) { app.downloads.resumeAll(failed.map { it.itemId }) })
                    if (watched.isNotEmpty()) add(SheetEntry("Delete watched", icon = Icons.Outlined.CheckCircle, detail = formatBytes(roomOf(watched))) { askDeleteWatched(watched) })
                    add(SheetEntry("Choose several", icon = Icons.Filled.Check) { chosen = emptySet() })
                    add(SheetEntry("Delete all", icon = Icons.Filled.Delete, danger = true, detail = formatBytes(roomOf(all))) {
                        ask = Ask("Delete all downloads?", "Everything downloaded to this phone (${formatBytes(app.downloads.usedBytes())}) will be removed.", "Delete all") { app.downloads.deleteAll() }
                    })
                },
            ),
        )
    }

    Column(modifier = Modifier.fillMaxSize().then(if (onBack != null) Modifier.statusBarsPadding() else Modifier).testTag("downloads-page")) {
        if (onBack != null) Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { BackCircle(onBack) }
        if (titles.isEmpty()) {
            if (onBack != null) PageName("Downloads")
            NothingDownloaded(online, onBrowse, Modifier.weight(1f))
            Spacer(Modifier.height(bottomInset))
            return@Column
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                Column(modifier = Modifier.padding(start = PhonePad, end = PhonePad, top = if (onBack != null) 0.dp else 14.dp, bottom = 14.dp)) {
                    if (onBack != null) Text("Downloads", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Words)
                    Text(downloadsSays(titles), fontSize = 13.sp, lineHeight = 18.sp, color = Soft, modifier = Modifier.padding(top = 4.dp).testTag("downloads-says"))
                }
            }
            item(key = "room") {
                RoomCard(used = app.downloads.usedBytes(), free = app.downloads.freeBytes(), toCome = stillToCome(all), wifiOnly = wifiOnly, onWifiOnly = { scope.launch { app.prefs.setDownloadsWifiOnly(it) } })
            }
            item(key = "bar") {
                val picked = chosen
                if (picked != null) {
                    val of = titles.filter { it.id in picked }.flatMap { it.entries }
                    ChoosingBar(
                        count = picked.size, room = roomOf(of), canPause = of.any { it.state.isActive },
                        onDone = { chosen = null },
                        onPause = { app.downloads.pauseAll(of.filter { it.state.isActive }.map { it.itemId }) },
                        onDelete = {
                            ask = Ask(
                                "Delete " + plural(picked.size, "title").let { if (picked.size == 1) "it" else it } + "?",
                                "${titles.filter { it.id in picked }.joinToString(", ") { it.title.title }}: ${downloadsCounted(of)} (${formatBytes(roomOf(of))}) will be removed from this phone." +
                                    if (of.any { !it.isDone }) " Downloads under way stop." else "",
                                "Delete",
                            ) { app.downloads.deleteItems(of.map { it.itemId }); chosen = null }
                        },
                    )
                } else {
                    val active = all.any { it.state.isActive }
                    val paused = all.filter { it.state == DownloadState.Paused }
                    ListBar(
                        count = plural(titles.size, "title"), icon = Icons.Outlined.Download,
                        actions = {
                            if (active) WordPill("Pause all", "downloads-pause-all") { app.downloads.pauseAll(all.filter { it.state.isActive }.map { it.itemId }) }
                            else if (paused.isNotEmpty()) WordPill("Resume all", "downloads-resume-all") { app.downloads.resumeAll(paused.map { it.itemId }) }
                        },
                        onMore = { pageMenu() },
                    )
                }
            }
            if (watched.isNotEmpty() && chosen == null) item(key = "watched") {
                WatchedCard(watched, Modifier.padding(horizontal = PhonePad).padding(bottom = 10.dp)) { askDeleteWatched(watched) }
            }
            val (films, shows) = titles.partition { it.title.isMovie }
            fun LazyListScope.section(key: String, name: String, icon: ImageVector, list: List<DownloadedTitle>) {
                if (list.isEmpty()) return
                item(key = "$key-head") { RowHead(name, icon, count = list.size, modifier = Modifier.padding(top = 6.dp)) }
                items(list, key = { it.id }) { t ->
                    val picked = chosen
                    TitleRow(
                        t, choosing = picked != null, chosen = picked?.contains(t.id) == true,
                        onClick = {
                            when {
                                picked != null -> pick(t)
                                t.title.isMovie && t.entries.single().isDone -> play(t.entries.single().item)
                                t.title.isMovie -> titleMenu(t)
                                else -> onOpenTitle(t.id)
                            }
                        },
                        onHold = { chosen = (picked ?: emptySet()) + t.id },
                        onMore = { titleMenu(t) },
                    )
                }
            }
            section("shows", "Shows", Icons.Outlined.Tv, shows)
            section("movies", "Movies", Icons.Outlined.Movie, films)
        }
    }
    ask?.let { a -> ConfirmDialog(a.title, a.text, a.confirm, onConfirm = { ask = null; a.then() }, onDismiss = { ask = null }) }
    confirmTitle?.let { t -> DeleteTitleDialog(t, onDeleted = { confirmTitle = null }, onDismiss = { confirmTitle = null }) }
}

/** A page's own name, large, as the music's pages of what is on the phone have it. */
@Composable
private fun PageName(name: String) {
    Text(name, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Words, modifier = Modifier.padding(horizontal = PhonePad))
}

@Composable
private fun NothingDownloaded(online: Boolean, onBrowse: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Outlined.Download, contentDescription = null, tint = Soft, modifier = Modifier.size(56.dp))
        Text("Nothing downloaded yet", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Words, modifier = Modifier.padding(top = 16.dp))
        Text(
            "Episodes and movies you download appear here and play even when your server is out of reach.",
            fontSize = 14.sp, lineHeight = 20.sp, color = Soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp, bottom = 20.dp),
        )
        // With the server away there is nothing to browse: say when downloading works.
        if (online) PlayButton("Find something to download", icon = Icons.Outlined.Download, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = onBrowse)
        else Text("Connect to your Roxy server to download something.", fontSize = 13.sp, color = Soft, textAlign = TextAlign.Center)
    }
}

/**
 * The room on the phone, as a card: a thin bar of what Roxy's downloads take, what the
 * queue is still to take and what is free, the figures under it (with what is left once
 * the queue is in, or that it will not all fit), and the Wi-Fi-only switch.
 */
@Composable
private fun RoomCard(used: Long, free: Long, toCome: Long, wifiOnly: Boolean, onWifiOnly: (Boolean) -> Unit) {
    val accent = ShowsColors.accent
    val total = (used + free).coerceAtLeast(1)
    val after = free - toCome
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(bottom = 6.dp).clip(MusicShape.card).background(Card).padding(horizontal = 14.dp, vertical = 12.dp).testTag("downloads-room")) {
        Row(modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(ChipGrey)) {
            Box(modifier = Modifier.fillMaxHeight().weight((used.toFloat() / total).coerceIn(0.01f, 1f)).background(accent))
            if (toCome > 0) Box(modifier = Modifier.fillMaxHeight().weight((toCome.coerceAtMost(free).toFloat() / total).coerceIn(0.01f, 1f)).background(accent.copy(alpha = 0.4f)))
            val rest = (1f - (used + toCome.coerceAtMost(free)).toFloat() / total).coerceAtLeast(0f)
            if (rest > 0f) Spacer(Modifier.weight(rest))
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Text("Roxy ${formatBytes(used)}", fontSize = 12.sp, color = Words, modifier = Modifier.padding(start = 6.dp))
            Spacer(Modifier.weight(1f))
            Text("${formatBytes(free)} free", fontSize = 12.sp, color = Soft)
        }
        if (toCome > 0) Text(
            if (after >= 0) "${formatBytes(after)} free once the queue is in" else "The queue needs ${formatBytes(-after)} more than is free",
            fontSize = 12.sp, color = if (after >= 0) Soft else RoxyColors.error, modifier = Modifier.padding(top = 2.dp).testTag("downloads-after-queue"),
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clickable { onWifiOnly(!wifiOnly) }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Wifi, contentDescription = null, tint = Soft, modifier = Modifier.size(16.dp))
            Text("Download over Wi-Fi only", fontSize = 13.sp, color = Words, modifier = Modifier.weight(1f).padding(start = 8.dp))
            Switch(
                checked = wifiOnly, onCheckedChange = onWifiOnly, modifier = Modifier.testTag("downloads-wifi-only"),
                colors = SwitchDefaults.colors(checkedThumbColor = ShowsColors.mark, checkedTrackColor = accent, uncheckedThumbColor = Soft, uncheckedTrackColor = ChipGrey, uncheckedBorderColor = Color.Transparent, checkedBorderColor = Color.Transparent),
            )
        }
    }
}

/**
 * The bar over a list (the music's, over its lists): how many as a chip at its start, and
 * at its end what can be done with all of them ([actions], small pills) and the page's
 * menu (its dots).
 */
@Composable
private fun ListBar(count: String, icon: ImageVector, actions: @Composable () -> Unit = {}, onMore: (() -> Unit)? = null) {
    Row(modifier = Modifier.fillMaxWidth().height(52.dp).padding(start = PhonePad, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(ShowsColors.accent.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 7.dp).testTag("list-count"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = Soft, modifier = Modifier.size(16.dp))
            Text(count, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = Words.copy(alpha = 0.78f), maxLines = 1, modifier = Modifier.padding(start = 5.dp))
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
        if (onMore != null) MoreButton("More for the downloads", tag = "downloads-more", tint = Soft, onClick = onMore)
    }
}

/** The bar while several are being chosen: how many and how big, and what can be done with them. */
@Composable
private fun ChoosingBar(count: Int, room: Long, canPause: Boolean, onDone: () -> Unit, onPause: () -> Unit, onDelete: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().height(52.dp).padding(start = 4.dp, end = PhonePad).testTag("downloads-choosing"), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onDone).semantics { contentDescription = "Stop choosing" }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, contentDescription = null, tint = Words, modifier = Modifier.size(22.dp))
        }
        Text(
            if (count == 0) "Choose what to delete" else "$count chosen  ·  ${formatBytes(room)}",
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Words, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 4.dp).testTag("downloads-chosen"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (canPause) WordPill("Pause", "chosen-pause", onClick = onPause)
            if (count > 0) WordPill("Delete", "chosen-delete", danger = true, onClick = onDelete)
        }
    }
}

/** A small pill of words: a hairline in the accent and a breath of it inside (the music's everyday button). */
@Composable
private fun WordPill(text: String, tag: String, danger: Boolean = false, onClick: () -> Unit) {
    val accent = ShowsColors.accent
    Box(
        modifier = Modifier.height(32.dp).clip(MusicShape.button).background(accent.copy(alpha = 0.06f)).border(0.5.dp, (if (danger) RoxyColors.error else accent).copy(alpha = 0.5f), MusicShape.button)
            .tile(onClick).padding(horizontal = 13.dp).semantics { contentDescription = text }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = if (danger) RoxyColors.error else Words.copy(alpha = 0.86f), maxLines = 1) }
}

/** "Delete watched": what has been watched and the room it would give back, as a card to press. */
@Composable
private fun WatchedCard(watched: List<DownloadEntry>, modifier: Modifier = Modifier, tag: String = "delete-watched", onClick: () -> Unit) {
    Row(modifier = modifier.fillMaxWidth().tile(onClick).clip(MusicShape.card).background(Card).padding(horizontal = 12.dp, vertical = 11.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = ShowsColors.accent.copy(alpha = 0.86f), modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
            Text("Delete watched", fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = Words, maxLines = 1)
            Text("${downloadsCounted(watched)} watched  ·  ${formatBytes(roomOf(watched))} to free", fontSize = MusicType.small, lineHeight = 15.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.Delete, contentDescription = null, tint = Soft, modifier = Modifier.size(20.dp))
    }
}

/** The mark of a row while several are chosen: a ring, and the accent with a tick in it once it is one of them. */
@Composable
private fun ChosenMark(on: Boolean, modifier: Modifier = Modifier) {
    val accent = ShowsColors.accent
    Box(
        modifier = modifier.size(24.dp).clip(CircleShape).background(if (on) accent else Color.Black.copy(alpha = 0.45f)).border(1.5.dp, if (on) accent else Color.White.copy(alpha = 0.85f), CircleShape)
            .semantics { contentDescription = if (on) "Chosen" else "Not chosen" }.testTag("chosen-mark"),
        contentAlignment = Alignment.Center,
    ) { if (on) Icon(Icons.Filled.Check, contentDescription = null, tint = ShowsColors.mark, modifier = Modifier.size(16.dp)) }
}

/** A title's poster in the music's rounded frame with a soft shadow (its playlists' rows). */
@Composable
private fun PosterFrame(item: Item, width: Dp, modifier: Modifier = Modifier, overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {}) {
    val app = RoxyApp.get(LocalContext.current)
    Box(modifier = modifier.shadow(5.dp, RoundedCornerShape(12.dp), clip = false).clip(RoundedCornerShape(12.dp)).background(CardHigh).padding(3.dp)) {
        Box(modifier = Modifier.width(width).aspectRatio(2f / 3f).clip(RoundedCornerShape(9.dp)).background(CardHigh)) {
            RoxyImage(app.downloads.image(app.api, item, "poster", widthPx(width) * 2), item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 9)
            overlay()
        }
    }
}

/**
 * A show or a movie on the Downloads page, as the music's playlist rows are: its poster in
 * a frame, its name, what is here and how big, how what is not here yet stands, a ring
 * while it comes in, and its menu. A press opens the show (plays the movie), held down it
 * starts choosing several.
 */
@Composable
private fun TitleRow(t: DownloadedTitle, choosing: Boolean, chosen: Boolean, onClick: () -> Unit, onHold: () -> Unit, onMore: () -> Unit) {
    val state = titleState(t.entries)
    val coming = t.entries.filter { !it.isDone && it.state != DownloadState.Failed }
    val failed = t.entries.any { it.state == DownloadState.Failed }
    Row(
        modifier = Modifier.fillMaxWidth().tile(onClick, onHold).semantics { if (choosing) selected = chosen }.padding(start = PhonePad, end = 4.dp, top = 6.dp, bottom = 6.dp).testTag("download-title"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PosterFrame(t.title, 52.dp, overlay = {
            val film = t.entries.singleOrNull()?.takeIf { t.title.isMovie }
            if (film != null) ProgressBar(film.item.progressFraction, modifier = Modifier.align(Alignment.BottomCenter))
            if (choosing) ChosenMark(chosen, Modifier.align(Alignment.TopStart).padding(3.dp))
        })
        Column(modifier = Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(t.title.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = Words, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(titleHolds(t), fontSize = 12.5.sp, lineHeight = 16.sp, color = Soft, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            if (state != null) Text(
                state, fontSize = 12.5.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (failed && underWay(t.entries).coming == 0) RoxyColors.error else if (underWay(t.entries).coming > 0) ShowsColors.accent else Soft,
                modifier = Modifier.padding(top = 1.dp).testTag("download-title-state"),
            )
        }
        if (coming.isNotEmpty() && coming.any { it.state.isActive }) {
            // How far the whole title is; in the accent while something comes in, quiet while it only waits (for Wi-Fi, for Roxy).
            val total = t.entries.sumOf { it.bytesTotal }.coerceAtLeast(1)
            KeepRing(t.bytes.toFloat() / total, 20.dp, if (underWay(t.entries).coming > 0) ShowsColors.accent else Soft, Modifier.padding(end = 2.dp).testTag("download-title-ring"))
        }
        if (!choosing) MoreButton("More for ${t.title.title}", tag = "title-more", tint = Soft, onClick = onMore)
        else Spacer(Modifier.width(12.dp))
    }
}

/**
 * A downloaded show (or movie): a head with its picture across the top, its poster in a
 * frame and what is on the phone; Play for what comes next (see upNextOf); the bar with
 * how many and what can be done with all of them; then its episodes by season, each a
 * band across the page. [offlineNote]: it stands in for the title's own page while the
 * server is away, and says so. [onOpenFull] opens that page ("Find more episodes"),
 * offered while the server answers.
 */
@Composable
fun PhoneDownloadedTitle(titleId: String, onBack: () -> Unit, offlineNote: Boolean = false, onOpenFull: ((Item) -> Unit)? = null) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val index by app.downloads.index.collectAsStateWithLifecycle()
    val online by app.server.online.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val group = remember(index) { app.downloads.titles().firstOrNull { it.id == titleId } }
    val sheet = LocalSheet.current
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    BackHandler(enabled = chosen != null) { chosen = null }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmEpisode by remember { mutableStateOf<DownloadEntry?>(null) }
    if (group == null) {
        // The last episode was deleted from this page: nothing left to show.
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) { BackCircle(onBack) }
            PageName("Downloads")
        }
        return
    }
    fun play(item: Item) { scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } } }
    val next = remember(group) { upNextOf(group.entries) }
    val isMovie = group.title.isMovie
    val bySeason = remember(group) { group.entries.groupBy { it.seasonNumber ?: 0 }.toSortedMap() }
    val watched = remember(group) { watchedOnThePhone(group.entries) }
    fun askDeleteWatched() {
        ask = Ask("Delete watched episodes?", "${plural(watched.size, "watched episode")} of ${group.title.title} (${formatBytes(roomOf(watched))}) will be removed from this phone.", "Delete") {
            app.downloads.deleteItems(watched.map { it.itemId })
        }
    }
    fun episodeMenu(e: DownloadEntry) {
        val ep = e.item
        sheet.show(
            SheetAsk(
                episodeName(ep), listOfNotNull(group.title.title.takeIf { !isMovie }, ep.episodeCode.takeIf { it.isNotEmpty() }, formatBytes(e.bytesTotal).takeIf { e.bytesTotal > 0 }).joinToString("  ·  "),
                note = when (e.state) {
                    DownloadState.Done -> null
                    DownloadState.Failed -> e.error ?: "The download failed."
                    else -> entryLine(e)
                },
                entries = buildList {
                    if (e.isDone) add(SheetEntry("Play", icon = Icons.Filled.PlayArrow) { play(ep) })
                    if (e.state.isActive) add(SheetEntry("Pause download", icon = Icons.Filled.Pause) { app.downloads.pause(e.itemId) })
                    if (e.state == DownloadState.Paused) add(SheetEntry("Resume download", icon = Icons.Filled.PlayArrow) { app.downloads.resume(e.itemId) })
                    if (e.state == DownloadState.Failed) add(SheetEntry("Try again", icon = Icons.Filled.Refresh) { app.downloads.resume(e.itemId) })
                    if (!isMovie) add(SheetEntry("Choose several", icon = Icons.Filled.Check) { chosen = setOf(e.itemId) })
                    add(SheetEntry(if (e.isDone) "Delete download" else "Cancel download", icon = Icons.Filled.Delete, danger = true) { if (e.isDone) confirmEpisode = e else app.downloads.delete(e.itemId) })
                },
            ),
        )
    }
    fun titleMenu() {
        val active = group.entries.filter { it.state.isActive }
        val stopped = group.entries.filter { it.state == DownloadState.Paused || it.state == DownloadState.Failed }
        sheet.show(
            SheetAsk(
                group.title.title, titleHolds(group),
                entries = buildList {
                    if (active.isNotEmpty()) add(SheetEntry("Pause downloads", icon = Icons.Filled.Pause) { app.downloads.pauseAll(active.map { it.itemId }) })
                    if (stopped.isNotEmpty()) add(SheetEntry("Resume downloads", icon = Icons.Filled.PlayArrow) { app.downloads.resumeAll(stopped.map { it.itemId }) })
                    if (watched.isNotEmpty()) add(SheetEntry("Delete watched", icon = Icons.Outlined.CheckCircle, detail = formatBytes(roomOf(watched))) { askDeleteWatched() })
                    if (!isMovie) add(SheetEntry("Choose several", icon = Icons.Filled.Check) { chosen = emptySet() })
                    add(SheetEntry(if (isMovie) "Delete download" else "Delete downloads", icon = Icons.Filled.Delete, danger = true) { confirmDelete = true })
                },
            ),
        )
    }
    LaunchedEffect(group) { chosen = chosen?.filter { id -> group.entries.any { it.itemId == id } }?.toSet() }

    LazyColumn(modifier = Modifier.fillMaxSize().testTag("downloaded-title"), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "head") {
            TitleHead(group, offlineNote, onBack, onDelete = { confirmDelete = true })
        }
        item(key = "play") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(top = 4.dp, bottom = 4.dp)) {
                if (next != null) {
                    PlayButton(next.label, height = 46.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, modifier = Modifier.fillMaxWidth(), onClick = { play(next.entry.item) })
                    if (!isMovie) Text(next.entry.item.title, fontSize = 13.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
                if (onOpenFull != null && online) {
                    GreyButton(if (isMovie) "Open the movie's page" else "Find more episodes", modifier = Modifier.fillMaxWidth().padding(top = 10.dp), onClick = { onOpenFull(group.title) })
                }
            }
        }
        item(key = "bar") {
            val picked = chosen
            if (picked != null) {
                val of = group.entries.filter { it.itemId in picked }
                ChoosingBar(
                    count = picked.size, room = roomOf(of), canPause = of.any { it.state.isActive }, onDone = { chosen = null },
                    onPause = { app.downloads.pauseAll(of.filter { it.state.isActive }.map { it.itemId }) },
                    onDelete = {
                        ask = Ask("Delete ${plural(of.size, "download")}?", "${downloadsCounted(of)} of ${group.title.title} (${formatBytes(roomOf(of))}) will be removed from this phone.", "Delete") {
                            app.downloads.deleteItems(of.map { it.itemId }); chosen = null
                        }
                    },
                )
            } else {
                val active = group.entries.filter { it.state.isActive }
                val paused = group.entries.filter { it.state == DownloadState.Paused }
                ListBar(
                    count = if (isMovie) "Movie" else plural(group.entries.size, "episode"), icon = if (isMovie) Icons.Outlined.Movie else Icons.Outlined.VideoLibrary,
                    actions = {
                        if (active.isNotEmpty()) WordPill("Pause all", "title-pause-all") { app.downloads.pauseAll(active.map { it.itemId }) }
                        else if (paused.isNotEmpty()) WordPill("Resume all", "title-resume-all") { app.downloads.resumeAll(paused.map { it.itemId }) }
                    },
                    onMore = { titleMenu() },
                )
            }
        }
        // The same card as on the Downloads page: what of this show is watched, and the room it would give back.
        if (watched.isNotEmpty() && !isMovie && chosen == null) item(key = "watched") {
            WatchedCard(watched, Modifier.padding(horizontal = PhonePad).padding(bottom = 4.dp), tag = "title-delete-watched") { askDeleteWatched() }
        }
        for ((season, entries) in bySeason) {
            if (!isMovie) item(key = "season-$season") {
                val name = entries.firstOrNull()?.seasonName?.takeIf { it.isNotBlank() } ?: if (season == 0) "Specials" else "Season $season"
                RowHead(name, Icons.Outlined.VideoLibrary, count = entries.size, modifier = Modifier.padding(top = 10.dp))
            }
            items(entries, key = { it.itemId }) { e ->
                val picked = chosen
                EpisodeBand(
                    e, choosing = picked != null, chosen = picked?.contains(e.itemId) == true,
                    onClick = {
                        when {
                            picked != null -> chosen = if (e.itemId in picked) picked - e.itemId else picked + e.itemId
                            e.isDone -> play(e.item)
                            else -> episodeMenu(e)
                        }
                    },
                    onHold = if (isMovie) null else ({ chosen = (picked ?: emptySet()) + e.itemId }),
                    onMore = { episodeMenu(e) },
                    onPause = { app.downloads.pause(e.itemId) }, onResume = { app.downloads.resume(e.itemId) },
                )
            }
        }
    }
    ask?.let { a -> ConfirmDialog(a.title, a.text, a.confirm, onConfirm = { ask = null; a.then() }, onDismiss = { ask = null }) }
    confirmEpisode?.let { e ->
        ConfirmDialog(
            "Delete download?", "${e.item.displayLabel} (${formatBytes(e.bytesTotal)}) will be removed from this phone.", "Delete",
            onConfirm = { confirmEpisode = null; app.downloads.delete(e.itemId) }, onDismiss = { confirmEpisode = null },
        )
    }
    if (confirmDelete) DeleteTitleDialog(group, onDeleted = { confirmDelete = false; onBack() }, onDismiss = { confirmDelete = false })
}

/** "1. Pilot" (an episode with its number), a movie's name. */
private fun episodeName(ep: Item): String = ((ep.indexAired ?: ep.indexAbsolute)?.let { "$it. " } ?: "") + ep.title

/**
 * A downloaded title's head, as the music's album and playlist pages have it: its picture
 * across the top fading into the page, its poster in a frame over the picture's foot, and
 * beside it its name, what is on the phone and how big, and whether this page stands in
 * for the title's own (offline). Back at the top left, and the whole title's delete at the
 * top right.
 */
@Composable
private fun TitleHead(group: DownloadedTitle, offlineNote: Boolean, onBack: () -> Unit, onDelete: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val wide = LocalConfiguration.current.screenWidthDp.dp
    val backdrop = app.downloads.image(app.api, group.title, "backdrop", widthPx(wide))
    val strip = if (backdrop != null) wide * 9f / 16f * 0.72f else 0.dp
    val poster = (wide * 0.26f).coerceIn(84.dp, 140.dp)
    Box(modifier = Modifier.fillMaxWidth().testTag("downloaded-head")) {
        if (backdrop != null) {
            Box(modifier = Modifier.fillMaxWidth().height(strip)) {
                RoxyImage(backdrop, group.title.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
                Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.35f to Color.Transparent, 1f to RoxyColors.background)))
            }
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BackCircle(onBack)
                Spacer(Modifier.weight(1f))
                // The whole show's downloads go from here too, in one press (and the page closes behind them).
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onDelete).semantics { contentDescription = "Delete ${group.title.title}'s downloads" }.testTag("delete-title"),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Delete, contentDescription = null, tint = Color.White.copy(alpha = 0.86f), modifier = Modifier.size(22.dp)) }
            }
            Spacer(Modifier.height(if (backdrop != null) (strip - 52.dp - poster * 0.75f).coerceAtLeast(0.dp) else 0.dp))
            Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                PosterFrame(group.title, poster)
                Column(modifier = Modifier.weight(1f).padding(start = 14.dp, bottom = 6.dp)) {
                    Text(group.title.title, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, color = Words, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(titleHolds(group), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Soft, modifier = Modifier.padding(top = 3.dp))
                    Row(modifier = Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (offlineNote) Icons.Outlined.CloudOff else Icons.Outlined.DownloadDone, contentDescription = null, tint = if (offlineNote) Soft else ShowsColors.accent, modifier = Modifier.size(16.dp))
                        Text(
                            if (!offlineNote) "Downloaded to this phone" else if (group.title.isMovie) "Offline: playing from this phone" else "Offline: downloaded episodes only",
                            fontSize = 12.5.sp, color = Soft, modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    titleState(group.entries)?.let { Text(it, fontSize = 12.5.sp, color = ShowsColors.accent, modifier = Modifier.padding(top = 3.dp)) }
                }
            }
        }
    }
}

/**
 * An episode (or the movie's file) under a downloaded title, as the music's song rows are:
 * a band across the page, its still filling the band's height (dimmed once watched, with
 * how far it was watched at its foot), its number and name, its length and size and the
 * watched tick, and only what is not done said in words. At its end a ring while it comes
 * in (a press pauses or resumes it), the red mark when it failed, and its menu. Nothing
 * marks an episode that is simply here: everything on this page is (offline audit OV-10).
 */
@Composable
private fun EpisodeBand(
    e: DownloadEntry, choosing: Boolean, chosen: Boolean, onClick: () -> Unit, onHold: (() -> Unit)?, onMore: () -> Unit, onPause: () -> Unit, onResume: () -> Unit,
) {
    val app = RoxyApp.get(LocalContext.current)
    val ep = e.item
    val watched = ep.isWatched
    Row(
        modifier = Modifier.songRow().fillMaxWidth().height(EpisodeBandHeight).tile(onClick, onHold).background(Card).semantics { if (choosing) selected = chosen }.padding(start = 12.dp).testTag("download-episode"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.height(70.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(CardHigh)) {
            val picture = app.downloads.image(app.api, ep, if (ep.isMovie) "backdrop" else "thumb", widthPx(124.dp) * 2)
                ?: app.downloads.image(app.api, ep, "poster", widthPx(124.dp) * 2)
            RoxyImage(picture, ep.episodeCode.ifEmpty { ep.title }, modifier = Modifier.fillMaxSize().alpha(if (watched) 0.6f else 1f), placeholderTextSize = 9)
            ProgressBar(ep.progressFraction, modifier = Modifier.align(Alignment.BottomCenter))
            if (choosing) ChosenMark(chosen, Modifier.align(Alignment.TopStart).padding(4.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
            Text(episodeName(ep), fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = Words, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Text(listOfNotNull(ep.runtimeMinutes?.let { "${it}m" }, formatBytes(e.bytesTotal).takeIf { e.bytesTotal > 0 }).joinToString("  ·  "), fontSize = MusicType.small, lineHeight = 15.sp, color = Soft, maxLines = 1)
                if (watched) { Spacer(Modifier.width(6.dp)); WatchedCheck(size = 13.dp) }
            }
            if (!e.isDone) Text(
                entryLine(e), fontSize = MusicType.small, lineHeight = 15.sp, maxLines = 1,
                color = when (e.state) { DownloadState.Failed -> RoxyColors.error; DownloadState.Downloading, DownloadState.Queued -> ShowsColors.accent; else -> Soft },
                modifier = Modifier.testTag("download-episode-state"),
            )
        }
        when {
            e.state == DownloadState.Failed -> Icon(Icons.Outlined.ErrorOutline, contentDescription = "Download failed", tint = RoxyColors.error, modifier = Modifier.size(22.dp))
            !e.isDone -> {
                val running = e.state.isActive
                Box(
                    modifier = Modifier.size(SongTouch).clip(CircleShape).clickable(role = Role.Button) { if (running) onPause() else onResume() }
                        .semantics { contentDescription = if (running) "Pause download" else "Resume download" }.testTag("download-episode-control"),
                    contentAlignment = Alignment.Center,
                ) {
                    KeepRing(e.fraction, 24.dp, if (running) ShowsColors.accent else Soft)
                    Icon(if (running) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null, tint = if (running) ShowsColors.accent else Soft, modifier = Modifier.size(12.dp))
                }
            }
        }
        if (!choosing) Box(
            modifier = Modifier.fillMaxHeight().width(SongTouch).clickable(role = Role.Button, onClick = onMore).semantics { contentDescription = "More for " + episodeName(ep) }.testTag("episode-more"),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.MoreVert, contentDescription = null, tint = Soft, modifier = Modifier.size(20.dp)) }
        else Spacer(Modifier.width(12.dp))
    }
}

/** An episode's band is the music's song row's height; what is pressed at its end is a thumb's width. */
private val EpisodeBandHeight = 78.dp
private val SongTouch = 44.dp
