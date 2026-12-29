package tv.roxy.tv.ui.phone.manga

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ContinueReading
import tv.roxy.tv.api.MangaSeries
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.manga.fullName
import tv.roxy.tv.manga.seriesFacts
import tv.roxy.tv.manga.volumeFacts
import tv.roxy.tv.manga.volumeFraction
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.PageMenu
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** Books standing on a shelf: the icon of the switch (Material has none). */
internal val ShelfIcon: ImageVector by lazy {
    ImageVector.Builder("Shelf", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(3f, 4f); horizontalLineTo(7f); verticalLineTo(18f); horizontalLineTo(3f); close()
            moveTo(8.5f, 4f); horizontalLineTo(12.5f); verticalLineTo(18f); horizontalLineTo(8.5f); close()
            moveTo(13.6f, 5.2f); lineTo(17.4f, 4.2f); lineTo(21f, 17.2f); lineTo(17.2f, 18.2f); close()
            moveTo(2f, 19.6f); horizontalLineTo(22f); verticalLineTo(21.4f); horizontalLineTo(2f); close()
        }
    }.build()
}

/** A cover of [width] with what is on it, and the two lines under it; all of it is one press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(cover: String?, title: String, name: String, sub: String, width: Dp, tag: String, modifier: Modifier = Modifier, menu: (@Composable (close: () -> Unit) -> Unit)? = null, marks: @Composable BoxScope.() -> Unit = {}, onClick: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .combinedClickable(role = Role.Button, onLongClick = if (menu != null) ({ open = true }) else null, onLongClickLabel = if (menu != null) "what can be done with it" else null, onClick = onClick)
                .semantics(mergeDescendants = true) { contentDescription = title }.testTag(tag),
        ) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))) {
                RoxyImage(cover?.let { app.api.manga.artUrl(it, widthPx(width)) }, title, Modifier.fillMaxSize())
                marks()
            }
            Text(name, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp, start = 1.dp, end = 1.dp))
            Text(sub, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 2.dp, start = 1.dp, end = 1.dp))
        }
        if (menu != null && open) PageMenu(expanded = true, onDismissRequest = { open = false }) { menu { open = false } }
    }
}

@Composable
private fun BoxScope.Tick() {
    Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).clip(CircleShape).background(ShowsColors.accent), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = ShowsColors.onAccent, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun BoxScope.Bar(part: Float?) { ProgressBar(part, Modifier.align(Alignment.BottomStart)) }

@Composable
internal fun SeriesTile(series: MangaSeries, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Tile(
        series.cover, series.title, series.title, seriesFacts(series), width, "manga-series-" + series.id, modifier,
        marks = {
            if (series.volumes > 0 && series.read >= series.volumes) Tick()
            if (series.favorite) Icon(Icons.Filled.Bookmark, contentDescription = "Saved", tint = ShowsColors.accent, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape).background(Color(0xB3000000)).padding(4.dp))
        },
        onClick = onClick,
    )
}

/** Where one is in a volume to go on with, in words. */
internal fun continueFacts(e: ContinueReading): String = if (e.next) "${e.volume.name} · Next up" else "${e.volume.name} · ${(e.volume.progress?.page ?: 0) + 1} / ${e.volume.pages}"

/** A volume to go on with: its cover, how far into it, and where. */
@Composable
internal fun ContinueTile(e: ContinueReading, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Tile(
        if (e.volume.strip) e.series.cover ?: e.volume.cover else e.volume.cover ?: e.series.cover, "${e.series.title}, ${e.volume.name}", e.series.title, continueFacts(e), width, "manga-continue-" + e.series.id, modifier,
        marks = { if (!e.next && e.volume.pages > 0) Bar(((e.volume.progress?.page ?: 0) + 1f) / e.volume.pages) },
        onClick = onClick,
    )
}

/** What a press marks: [upTo]: the volume and all before it, else it alone. */
internal typealias Mark = (volume: MangaVolume, upTo: Boolean, read: Boolean) -> Unit

@Composable
internal fun VolumeTile(volume: MangaVolume, width: Dp, modifier: Modifier = Modifier, onMark: Mark, onClick: () -> Unit) {
    val read = volume.progress?.finished == true
    val title = fullName(volume)
    Tile(
        volume.cover, title, title, if (read) "Read" else volumeFacts(volume), width, "manga-volume-" + volume.id, modifier,
        menu = { close -> VolumeMenu(volume, onMark, close) },
        marks = { Bar(volumeFraction(volume)); if (read) Tick() },
        onClick = onClick,
    )
}

/** What can be done with a volume, on its cover and on its book. */
@Composable
internal fun VolumeMenu(volume: MangaVolume, onMark: Mark, close: () -> Unit) {
    val read = volume.progress?.finished == true
    MenuLine(if (read) "Mark as not read" else "Mark as read") { close(); onMark(volume, false, !read) }
    if (!read && volume.progress != null) MenuLine("Forget my place") { close(); onMark(volume, false, false) }
    MenuLine("Mark all up to here as read") { close(); onMark(volume, true, true) }
}

@Composable
internal fun MenuLine(text: String, on: Boolean = false, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = RoxyColors.onBackground) },
        trailingIcon = if (on) ({ Icon(Icons.Filled.Check, contentDescription = "Chosen", tint = ShowsColors.accent, modifier = Modifier.size(20.dp)) }) else null,
        onClick = onClick,
    )
}

/** Books on a shelf, or covers: how volumes are looked at on this phone. */
@Composable
internal fun ShelfSwitch(shelf: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.clip(CircleShape).background(RoxyColors.surfaceHigh).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((on, icon, words) in listOf(Triple(true, ShelfIcon, "Books on a shelf"), Triple(false, Icons.Outlined.GridView, "Covers"))) {
            val here = on == shelf
            Box(
                Modifier.size(width = 42.dp, height = 34.dp).clip(CircleShape).background(if (here) ShowsColors.accent else Color.Transparent).clickable(role = Role.Tab) { onChange(on) }
                    .semantics { contentDescription = words; selected = here }.testTag(if (on) "manga-as-shelf" else "manga-as-covers"),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = null, tint = if (here) ShowsColors.onAccent else RoxyColors.muted, modifier = Modifier.size(20.dp)) }
        }
    }
}

/** A row of a cover grid, for a page's list; what is missing at its end keeps its room. */
@Composable
internal fun <T> GridRow(row: List<T>, columns: Int, modifier: Modifier = Modifier, tile: @Composable (T, Modifier) -> Unit) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GRID_GAP)) {
        for (one in row) tile(one, Modifier.weight(1f))
        repeat(columns - row.size) { Spacer(Modifier.weight(1f).height(1.dp)) }
    }
}

internal val GRID_GAP = 10.dp

/** How many covers stand side by side in [room], and how wide each is. */
internal fun gridOf(room: Dp): Pair<Int, Dp> {
    val columns = maxOf(3, (room / 132.dp).toInt())
    return columns to (room - GRID_GAP * (columns - 1)) / columns
}
