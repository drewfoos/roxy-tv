package tv.roxy.tv.ui.phone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadedTitle
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.formatBytes
import tv.roxy.tv.data.downloads.upNextOf
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor

/*
 * Downloads, Netflix-style: a download control on every episode row, "Download Season N"
 * under the season dropdown, a Download button on movies. The Downloads pages themselves
 * (what is on the phone, a show's downloads) are in DownloadsPages.kt.
 */

/**
 * Hands back a function that queues items for download, asking for the notification
 * permission first on Android 13+ (the progress notification is the only visible sign a
 * download is running once you leave the page; the download runs either way).
 */
@Composable
fun rememberDownloadStarter(): (items: List<Item>, title: Item, seasonName: String?) -> Unit {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var short by remember { mutableStateOf<Pair<Long, Long>?>(null) } // (needed, free) when there is not enough room
    short?.let { (needed, free) ->
        ClosedForPip { short = null }
        AlertDialog(
            onDismissRequest = { short = null },
            containerColor = RoxyColors.surfaceHigh, titleContentColor = RoxyColors.onBackground, textContentColor = RoxyColors.onBackground,
            title = { Text("Not enough space") },
            text = { TellsWhenUnfocused(); Text("This needs ${formatBytes(needed)} but only ${formatBytes(free)} is free on this phone. Delete some downloads or free up storage, then try again.") },
            confirmButton = { TextButton(onClick = { short = null }) { Text("OK", color = Color.White) } },
        )
    }
    // Why a download did not start, said instead of nothing (error rule 1).
    var notStarted by remember { mutableStateOf<String?>(null) }
    notStarted?.let { why ->
        ClosedForPip { notStarted = null }
        AlertDialog(
            onDismissRequest = { notStarted = null },
            containerColor = RoxyColors.surfaceHigh, titleContentColor = RoxyColors.onBackground, textContentColor = RoxyColors.onBackground,
            title = { Text("Download not started") },
            text = { TellsWhenUnfocused(); Text(why) },
            confirmButton = { TextButton(onClick = { notStarted = null }) { Text("OK", color = Color.White) } },
        )
    }
    val scope = rememberCoroutineScope()
    return remember {
        { all, title, seasonName ->
            scope.launch {
                // Episodes already here (or on their way) are skipped, so they don't count toward the space check.
                val wanted = all.filter { app.downloads.entry(it.id).let { e -> e == null || e.state == DownloadState.Failed } }
                // An item handed in without its file (a list's row knows its episode, not the file: the episode
                // page's Next Episode row) is read in full first. Without a file it was skipped by the queue while
                // the log said "queued 1" (offline audit OV-3, 2026-12-20).
                val items = try {
                    wanted.map { if (it.primarySource == null) app.api.item(it.id) else it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.i("download: could not read %d item(s) in full (%s)", wanted.size, e.message)
                    notStarted = "Roxy could not be asked for the file to download. Check the connection and try again."
                    return@launch
                }
                val withFile = items.filter { it.primarySource != null }
                if (withFile.isEmpty() && items.isNotEmpty()) {
                    notStarted = if (items.size == 1) "There is no file to download for this one on the server." else "There are no files to download for these on the server."
                    return@launch
                }
                // Room for the whole batch plus a margin, before anything is queued; a season
                // that would stop two-thirds through is worse than one that never starts.
                val needed = withFile.sumOf { it.primarySource?.size ?: 0L }
                val free = app.downloads.freeBytes()
                if (needed > 0 && free < needed + (200L shl 20)) {
                    short = needed to free
                } else {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    app.downloads.enqueue(withFile, title, seasonName)
                    Timber.i("queued %d download(s) for %s (%s, %s free)", withFile.size, title.title, formatBytes(needed), formatBytes(free))
                }
            }
            Unit
        }
    }
}

/**
 * Crunchyroll's download glyph: a thin arrow down onto a line (Material's are a filled
 * arrow, or an arrow in a circle).
 */
val DownloadArrow: ImageVector by lazy {
    ImageVector.Builder(name = "DownloadArrow", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(12f, 3.5f); lineTo(12f, 15.5f) // the shaft
            moveTo(6.5f, 10f); lineTo(12f, 15.5f); lineTo(17.5f, 10f) // the head
            moveTo(5f, 20f); lineTo(19f, 20f) // the line it lands on
        }
    }.build()
}

/**
 * The per-item download control (episode rows, movie page, Downloads page): an arrow to
 * start, a ring while it runs (tap for Pause / Delete), a pin when done (tap for Delete),
 * a warning when it failed (tap for Retry / Delete).
 */
@Composable
fun DownloadButton(item: Item, onDownload: () -> Unit, modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.downloads.index.collectAsStateWithLifecycle()
    val entry = index.entries[item.id]
    var open by remember { mutableStateOf(false) }

    Box(modifier = modifier.size(size + 12.dp).clickable(enabled = item.isPlayable || entry != null) { if (entry == null) onDownload() else open = true }, contentAlignment = Alignment.Center) {
        when (entry?.state) {
            null -> Icon(DownloadArrow, contentDescription = "Download", tint = if (item.isPlayable) RoxyColors.onBackground.copy(alpha = 0.85f) else RoxyColors.muted, modifier = Modifier.size(size))
            DownloadState.Done -> Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = ShowsColors.accent, modifier = Modifier.size(size))
            DownloadState.Failed -> Icon(Icons.Outlined.ErrorOutline, contentDescription = "Download failed", tint = RoxyColors.error, modifier = Modifier.size(size))
            DownloadState.Queued, DownloadState.Downloading, DownloadState.Paused, DownloadState.WaitingForWifi -> {
                val running = entry.state == DownloadState.Downloading
                val fraction = entry.fraction
                if (entry.state == DownloadState.Queued && fraction == 0f) {
                    CircularProgressIndicator(modifier = Modifier.size(size), color = ShowsColors.accent, trackColor = ChipGrey, strokeWidth = 2.5.dp)
                } else {
                    CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(size), color = ShowsColors.accent, trackColor = ChipGrey, strokeWidth = 2.5.dp)
                }
                val glyph = when (entry.state) {
                    DownloadState.Paused -> Icons.Filled.PlayArrow
                    DownloadState.WaitingForWifi -> Icons.Filled.Wifi
                    else -> Icons.Filled.Stop
                }
                Icon(glyph, contentDescription = null, tint = if (running || entry.state == DownloadState.Queued) ShowsColors.accent else RoxyColors.muted, modifier = Modifier.size(size * 0.5f))
            }
        }
        DownloadChoices(item, entry, open) { open = false }
    }
}

/** What a press on a download begun offers (Pause, Resume, Retry, Delete), and the question before a finished one is deleted. */
@Composable
private fun DownloadChoices(item: Item, entry: DownloadEntry?, open: Boolean, onClose: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    var confirmDelete by remember { mutableStateOf(false) }
    PageMenu(expanded = open, onDismissRequest = onClose) {
        when (entry?.state) {
            DownloadState.Done -> {
                DropdownMenuItem(text = { Text(entry.sizeLine(), color = RoxyColors.muted, fontSize = 12.sp) }, onClick = onClose, enabled = false)
                DropdownMenuItem(text = { Text("Delete download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { onClose(); confirmDelete = true })
            }
            DownloadState.Failed -> {
                DropdownMenuItem(text = { Text(entry.error ?: "Download failed", color = RoxyColors.error, fontSize = 12.sp) }, onClick = onClose, enabled = false)
                DropdownMenuItem(text = { Text("Retry", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Refresh, null, tint = Color.White) }, onClick = { onClose(); app.downloads.resume(item.id) })
                DropdownMenuItem(text = { Text("Delete", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { onClose(); app.downloads.delete(item.id) })
            }
            DownloadState.Paused -> {
                DropdownMenuItem(text = { Text("Resume download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null, tint = Color.White) }, onClick = { onClose(); app.downloads.resume(item.id) })
                DropdownMenuItem(text = { Text("Delete", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { onClose(); app.downloads.delete(item.id) })
            }
            null -> {}
            else -> {
                if (entry.state == DownloadState.WaitingForWifi) DropdownMenuItem(text = { Text("Waiting for Wi-Fi", color = RoxyColors.muted, fontSize = 12.sp) }, onClick = onClose, enabled = false)
                DropdownMenuItem(text = { Text("Pause download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Pause, null, tint = Color.White) }, onClick = { onClose(); app.downloads.pause(item.id) })
                DropdownMenuItem(text = { Text("Cancel download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { onClose(); app.downloads.delete(item.id) })
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete download?",
            text = "${item.displayLabel} will be removed from this device.",
            confirm = "Delete",
            onConfirm = { confirmDelete = false; app.downloads.delete(item.id) },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** A film's Download across its page, as large as its Play: what it says is where the download stands, and a line along its foot how far it is. */
@Composable
internal fun DownloadWideButton(item: Item, onDownload: () -> Unit, modifier: Modifier = Modifier, corner: Dp = FilmButtonCorner) {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.downloads.index.collectAsStateWithLifecycle()
    val entry = index.entries[item.id]
    val accent = ShowsColors.accent
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().height(FilmButtonHeight).clip(RoundedCornerShape(corner)).background(ChipGrey)
                .drawBehind { entry?.takeIf { !it.isDone && it.fraction > 0f }?.let { val line = 3.dp.toPx(); drawRect(accent, topLeft = Offset(0f, size.height - line), size = Size(size.width * it.fraction.coerceAtMost(1f), line)) } }
                .clickable(enabled = item.isPlayable || entry != null) { if (entry == null) onDownload() else open = true }
                .alpha(if (item.isPlayable || entry != null) 1f else 0.5f).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            val (icon, tint) = when (entry?.state) {
                null -> Icons.Outlined.Download to Color.White
                DownloadState.Done -> Icons.Filled.DownloadDone to accent
                DownloadState.Failed -> Icons.Outlined.ErrorOutline to RoxyColors.error
                DownloadState.Paused -> Icons.Filled.Pause to Color.White
                DownloadState.WaitingForWifi -> Icons.Filled.Wifi to Color.White
                DownloadState.Queued, DownloadState.Downloading -> Icons.Outlined.Download to accent
            }
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(filmDownloadWords(item, entry), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DownloadChoices(item, entry, open) { open = false }
    }
}

/** "Download  ·  2.1 GB" of a film not on the phone, else where its download stands. */
internal fun filmDownloadWords(film: Item, entry: DownloadEntry?): String = when (entry?.state) {
    null -> listOfNotNull("Download", film.primarySource?.size?.takeIf { it > 0 }?.let { formatBytes(it) }).joinToString("  ·  ")
    DownloadState.Done -> entry.sizeLine()
    DownloadState.Failed -> "Download failed"
    else -> entryLine(entry)
}

private fun DownloadEntry.sizeLine(): String = "Downloaded  ·  ${formatBytes(bytesTotal)}"

/**
 * Netflix's "Download Season N" row under the season dropdown. Shows the size of what is
 * left, progress while the season downloads (tap for Pause all / Cancel), and a pin once
 * every episode is on the device (tap to delete the season's downloads).
 */
@Composable
fun SeasonDownloadRow(episodes: List<Item>, seasonLabel: String, onDownloadAll: (List<Item>) -> Unit, compact: Boolean = false) {
    val app = RoxyApp.get(LocalContext.current)
    val index by app.downloads.index.collectAsStateWithLifecycle()
    val playable = episodes.filter { it.isPlayable && it.primarySource != null }
    if (playable.isEmpty()) return
    val entries = playable.mapNotNull { index.entries[it.id] }
    val active = entries.filter { it.state.isActive }
    val paused = entries.filter { it.state == DownloadState.Paused }
    val done = entries.count { it.isDone }
    val remaining = playable.filter { ep -> index.entries[ep.id].let { it == null || it.state == DownloadState.Failed } }
    val remainingBytes = remaining.sumOf { it.primarySource?.size ?: 0L }
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    // What comes in, or what it only waits for (PV-9: waiting read "Downloading").
    val under = tv.roxy.tv.data.downloads.underWay(active)
    val (icon, label, tint) = when {
        active.isNotEmpty() && under.coming > 0 -> {
            val bytesDone = entries.sumOf { if (it.isDone) it.bytesTotal else it.bytesDone }
            val bytesAll = entries.sumOf { it.bytesTotal }
            val pct = if (bytesAll > 0) (bytesDone * 100 / bytesAll).toInt() else 0
            Triple(Icons.Outlined.Download, "Downloading $seasonLabel  ·  $done of ${playable.size}  ·  $pct%", ShowsColors.accent)
        }
        active.isNotEmpty() -> Triple(if (under.wifi > 0) Icons.Filled.Wifi else Icons.Outlined.CloudOff, "${under.short}  ·  $seasonLabel  ·  $done of ${playable.size}", RoxyColors.muted)
        paused.isNotEmpty() && remaining.isEmpty() -> Triple(Icons.Filled.Pause, "Season download paused  ·  $done of ${playable.size}", RoxyColors.muted)
        remaining.isEmpty() -> Triple(Icons.Filled.DownloadDone, "$seasonLabel downloaded  ·  ${formatBytes(entries.sumOf { it.bytesTotal })}", ShowsColors.accent)
        done > 0 || paused.isNotEmpty() -> Triple(Icons.Outlined.Download, "Download ${remaining.size} remaining  ·  ${formatBytes(remainingBytes)}", RoxyColors.onBackground)
        else -> Triple(Icons.Outlined.Download, "Download $seasonLabel  ·  ${formatBytes(remainingBytes)}", RoxyColors.onBackground)
    }

    val onTap = {
        when {
            active.isNotEmpty() || (paused.isNotEmpty() && remaining.isEmpty()) -> open = true
            remaining.isEmpty() -> open = true
            else -> onDownloadAll(remaining)
        }
    }
    Box {
        if (compact) {
            // The end of the season row, Crunchyroll's way: the icon with a short white
            // word beside it ("Download all" to start, the state otherwise). The 36 dp box
            // and 24 dp glyph match DownloadButton, so the icons line up with the rows below.
            val short = when {
                active.isNotEmpty() -> under.short
                paused.isNotEmpty() && remaining.isEmpty() -> "Paused"
                remaining.isEmpty() -> "Downloaded"
                done > 0 || paused.isNotEmpty() -> "Download ${remaining.size} more"
                else -> "Download all"
            }
            Row(
                modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = onTap).padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(short, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (tint == RoxyColors.onBackground) Color.White else tint, maxLines = 1, softWrap = false)
                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(36.dp).padding(6.dp))
            }
        } else Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onTap).padding(horizontal = PhonePad, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = tint, modifier = Modifier.padding(start = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            if (active.isNotEmpty()) {
                DropdownMenuItem(text = { Text("Pause season download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Pause, null, tint = Color.White) }, onClick = { open = false; app.downloads.pauseAll(active.map { it.itemId }) })
                DropdownMenuItem(text = { Text("Cancel remaining", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { open = false; active.forEach { app.downloads.delete(it.itemId) } })
            }
            if (paused.isNotEmpty()) {
                DropdownMenuItem(text = { Text("Resume season download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null, tint = Color.White) }, onClick = { open = false; paused.forEach { app.downloads.resume(it.itemId) } })
            }
            if (done > 0) {
                DropdownMenuItem(text = { Text("Delete season downloads", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { open = false; confirm = true })
            }
        }
    }
    if (confirm) {
        ConfirmDialog(
            title = "Delete $seasonLabel downloads?",
            text = "$done episode${if (done == 1) "" else "s"} will be removed from this device.",
            confirm = "Delete",
            onConfirm = { confirm = false; entries.forEach { app.downloads.delete(it.itemId) } },
            onDismiss = { confirm = false },
        )
    }
}

/**
 * Asks before a whole show's downloads go (or a movie's): what goes, and how much room it
 * gives back. [onDeleted] after the index has let them go (the files follow in the background).
 */
@Composable
internal fun DeleteTitleDialog(group: DownloadedTitle, onDeleted: () -> Unit, onDismiss: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val episodes = group.entries.size
    val what = if (group.title.isMovie) group.title.title else "${group.title.title}: $episodes episode${if (episodes == 1) "" else "s"}"
    val running = group.entries.count { !it.isDone }
    ConfirmDialog(
        title = "Delete ${group.title.title}?",
        text = "$what (${formatBytes(group.bytes)}) will be removed from this phone." + if (running > 0) " Downloads under way stop." else "",
        confirm = "Delete",
        onConfirm = { app.downloads.deleteTitle(group.id); onDeleted() },
        onDismiss = onDismiss,
    )
}

@Composable
internal fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ClosedForPip(onClose = onDismiss)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RoxyColors.surfaceHigh,
        titleContentColor = RoxyColors.onBackground,
        textContentColor = RoxyColors.onBackground,
        title = { Text(title) },
        text = { TellsWhenUnfocused(); Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = RoxyColors.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Color.White) } },
    )
}
