package tv.roxy.tv.ui.phone

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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

/**
 * A card's download state in its corner, live: a progress ring while the episode or movie
 * downloads (or waits), the music's "on this phone" check (no disc) once it is on the phone,
 * a red mark if it failed.
 * Nothing when it isn't downloaded. Shows have no corner (their episodes carry it).
 */
@Composable
fun DownloadCorner(item: Item, modifier: Modifier = Modifier) {
    if (item.isSeries) return
    // This item's entry alone: a card is not redrawn by another download's progress.
    val downloads = RoxyApp.get(LocalContext.current).downloads
    val live by remember(downloads, item.id) { downloads.entryFlow(item.id) }.collectAsStateWithLifecycle(downloads.entry(item.id))
    val entry = live ?: return
    // On the phone: the music side's mark for a song kept on the phone, on its own (Drew 2026-12-16: "I prefer only a check").
    if (entry.state == DownloadState.Done) {
        ShadowedMark(Icons.Filled.DownloadDone, "Downloaded", RoxyColors.accent, 22.dp, modifier.size(26.dp).testTag("download-done"))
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
                if (f <= 0f) CircularProgressIndicator(modifier = ring, color = RoxyColors.accent, trackColor = Color(0x55FFFFFF), strokeWidth = 2.5.dp)
                else CircularProgressIndicator(progress = { f }, modifier = ring, color = RoxyColors.accent, trackColor = Color(0x55FFFFFF), strokeWidth = 2.5.dp)
            }
        }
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
