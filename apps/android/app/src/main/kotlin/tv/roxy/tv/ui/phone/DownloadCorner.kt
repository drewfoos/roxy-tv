package tv.roxy.tv.ui.phone

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * A card's download state in its corner, live: a progress ring while the episode or movie
 * downloads (or waits), the music's "on this phone" check (no disc) once it is on the phone,
 * a red mark if it failed. A show's card wears the check with how many of its episodes are
 * on the phone (offline audit OV-10: away from the Downloads pages nothing said what was on
 * the phone). Nothing when nothing of it is downloaded.
 */
@Composable
fun DownloadCorner(item: Item, modifier: Modifier = Modifier) {
    if (item.isSeries) return ShowDownloadCorner(item, modifier)
    // This item's entry alone: a card is not redrawn by another download's progress.
    val downloads = RoxyApp.get(LocalContext.current).downloads
    val live by remember(downloads, item.id) { downloads.entryFlow(item.id) }.collectAsStateWithLifecycle(downloads.entry(item.id))
    val entry = live ?: return
    // On the phone: the music side's mark for a song kept on the phone, on its own (Drew 2026-12-16: "I prefer only a check").
    if (entry.state == DownloadState.Done) {
        ShadowedMark(Icons.Filled.DownloadDone, "Downloaded", ShowsColors.accent, 22.dp, modifier.size(26.dp).testTag("download-done"))
        return
    }
    Box(modifier = modifier.size(26.dp).clip(CircleShape).background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        when (entry.state) {
            DownloadState.Done -> Unit
            DownloadState.Failed -> Icon(Icons.Outlined.ErrorOutline, contentDescription = "Download failed", tint = RoxyColors.error, modifier = Modifier.size(20.dp))
            else -> {
                val f = entry.fraction
                // Said for a screen reader: under way, or waiting its turn (the queue, a pause, Wi-Fi).
                val says = if (entry.state == DownloadState.Downloading) "Downloading" else "Waiting to download"
                val ring = Modifier.size(18.dp).semantics { contentDescription = says }
                if (f <= 0f) CircularProgressIndicator(modifier = ring, color = ShowsColors.accent, trackColor = Color(0x55FFFFFF), strokeWidth = 2.5.dp)
                else CircularProgressIndicator(progress = { f }, modifier = ring, color = ShowsColors.accent, trackColor = Color(0x55FFFFFF), strokeWidth = 2.5.dp)
            }
        }
    }
}

/** A show's corner: the check and how many of its episodes are on the phone; nothing while none is. */
@Composable
private fun ShowDownloadCorner(item: Item, modifier: Modifier) {
    val downloads = RoxyApp.get(LocalContext.current).downloads
    // The index without its progress ticks: a card is not redrawn while a download runs, only when one is done or goes.
    val count by remember(downloads, item.id) { downloads.settled.map { idx -> idx.entries.values.count { it.titleId == item.id && it.isDone } }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(downloads.settled.value.entries.values.count { it.titleId == item.id && it.isDone })
    if (count == 0) return
    val says = if (count == 1) "1 episode downloaded" else "$count episodes downloaded"
    Row(modifier = modifier.height(26.dp).semantics(mergeDescendants = true) { contentDescription = says }.testTag("download-done-count"), verticalAlignment = Alignment.CenterVertically) {
        Text(
            count.toString(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White,
            style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(1.5f, 1.5f), 3f)),
            modifier = Modifier.padding(end = 1.dp),
        )
        ShadowedMark(Icons.Filled.DownloadDone, null, ShowsColors.accent, 22.dp, Modifier.size(26.dp))
    }
}

/**
 * A mark laid straight on a picture, with no disc under it: [icon] in [tint], a soft dark
 * copy a little below and right of it so it reads on a light poster as on a dark one.
 */
@Composable
internal fun ShadowedMark(icon: androidx.compose.ui.graphics.vector.ImageVector, says: String?, tint: Color, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.Black.copy(alpha = 0.6f), modifier = Modifier.size(size).offset(1.dp, 1.dp))
        Icon(icon, contentDescription = says, tint = tint, modifier = Modifier.size(size))
    }
}
