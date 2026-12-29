package tv.roxy.tv.ui.phone.manga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MangaChange
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.api.MangaVolumePage
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.manga.ReadMode
import tv.roxy.tv.manga.chapterAt
import tv.roxy.tv.manga.fullName
import tv.roxy.tv.manga.volumeFacts
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.Chip
import tv.roxy.tv.ui.phone.PlayButton
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** Which of the reader's panels is open. */
internal enum class Panel { Chapters, Settings }

/**
 * A panel that rises over the page from the screen's foot; a press beside it or Back puts
 * it away. (Drawn in the page and not in a window of its own: a window brings the system's
 * bars back over the page.)
 */
@Composable
internal fun ReaderPanel(open: Boolean, title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(MutableInteractionSource(), indication = null, onClickLabel = "close", onClick = onClose))
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val most = maxHeight * 0.82f
        AnimatedVisibility(open, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            BackHandler(onBack = onClose)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = most).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(RoxyColors.surface)
                    .clickable(MutableInteractionSource(), indication = null) {}.navigationBarsPadding().testTag("manga-panel"),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = RoxyColors.muted, modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClose).padding(11.dp))
                }
                content()
            }
        }
    }
}

/** Where each chapter begins, the one being read marked, and the volumes before and after. */
@Composable
internal fun Chapters(volume: MangaVolumePage, page: Int, onGo: (Int) -> Unit, onVolume: (String) -> Unit) {
    val here = chapterAt(volume.chapters, page)
    val at = volume.chapters.indexOf(here)
    val list = rememberLazyListState(maxOf(0, at - 2))
    LazyColumn(state = list, contentPadding = PaddingValues(bottom = 12.dp), modifier = Modifier.testTag("manga-chapters")) {
        if (volume.chapters.isEmpty()) item { Text("This volume doesn't say where its chapters begin. It has ${volume.volume.pages} pages.", fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        itemsIndexed(volume.chapters) { i, c ->
            val on = i == at
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).background(if (on) ShowsColors.accent.copy(alpha = 0.14f) else Color.Transparent).clickable(role = Role.Button) { onGo(c.page) }.semantics { selected = on }.padding(horizontal = 20.dp, vertical = 8.dp).testTag("manga-chapter-$i"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) ShowsColors.accent else RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!c.title.isNullOrBlank()) Text(c.title, fontSize = 13.sp, lineHeight = 17.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("${c.page + 1}", fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 12.dp))
            }
        }
        for ((words, v) in listOf("Previous" to volume.previous, "Next" to volume.next)) if (v != null) item {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onVolume(v.id) }.padding(horizontal = 20.dp, vertical = 8.dp).testTag("manga-" + words.lowercase()), verticalAlignment = Alignment.CenterVertically) {
                Text(words, fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.widthIn(min = 72.dp))
                Text(fullName(v), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** How the series is read (kept on the server, for this profile) and how pages look on this phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderSettings(model: ReaderModel, look: MangaLook, wideWindow: Boolean, onChoose: (MangaChange) -> Unit, onLook: (MangaLook) -> Unit) {
    @Composable
    fun <T> Choice(title: String, all: List<Pair<T, String>>, now: T, tag: String, note: String? = null, pick: (T) -> Unit) {
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(bottom = 7.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((what, words) in all) Box(Modifier.testTag("$tag-$what")) { Chip(words, selected = what == now) { if (what != now) pick(what) } }
            }
            if (note != null) Text(note, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 7.dp))
        }
    }
    val mode = model.choices.mode.ifEmpty { if (model.volume.volume.strip) "strip" else "double" }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
        Choice(
            "Layout", listOf("single" to "One page", "double" to "Two pages", "strip" to "Long strip"), mode, "manga-mode",
            note = if (mode == "double" && !wideWindow) "One page at a time while the phone is upright, two when it lies on its side." else null,
        ) { onChoose(MangaChange(mode = it)) }
        if (model.mode != ReadMode.Strip) Choice("Direction", listOf("rtl" to "Right to left", "ltr" to "Left to right"), if (model.rtl) "rtl" else "ltr", "manga-direction") { onChoose(MangaChange(direction = it)) }
        if (model.mode == ReadMode.Double) Row(
            Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Switch) { onChoose(MangaChange(shifted = !model.choices.shifted)) }.heightIn(min = 48.dp).testTag("manga-shift"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Shift pages by one", fontSize = 15.sp, lineHeight = 20.sp, color = RoxyColors.onBackground)
                Text("When the wrong pages lie side by side", fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted)
            }
            Switch(model.choices.shifted, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = ShowsColors.mark, checkedTrackColor = ShowsColors.accent, uncheckedThumbColor = RoxyColors.muted, uncheckedTrackColor = RoxyColors.surfaceHigh))
        }
        if (model.mode != ReadMode.Strip || wideWindow) Choice("Size", if (model.mode == ReadMode.Strip) listOf(true to "Narrow", false to "Fill the width") else listOf(true to "Whole page", false to "Fill the width"), look.whole, "manga-whole") { onLook(look.copy(whole = it)) }
        Choice("Background", listOf("black" to "Black", "grey" to "Grey", "white" to "White"), look.back, "manga-back") { onLook(look.copy(back = it)) }
        if (model.mode != ReadMode.Strip) Choice("Page turn", listOf(true to "Slide", false to "None"), look.slides, "manga-slides") { onLook(look.copy(slides = it)) }
    }
}

/** After the last page: what was read, and the next volume. */
@Composable
internal fun EndCard(volume: MangaVolumePage, onNext: (MangaVolume) -> Unit, onSeries: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val next = volume.next
    BoxWithConstraints(Modifier.fillMaxSize().background(RoxyColors.background).testTag("manga-end"), contentAlignment = Alignment.Center) {
        val low = maxHeight < 480.dp
        val cover: @Composable () -> Unit = {
            if (next != null) RoxyImage((next.cover ?: volume.series.cover)?.let { app.api.manga.artUrl(it, widthPx(150.dp)) }, fullName(next), Modifier.width(if (low) 130.dp else 150.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).clickable { onNext(next) })
        }
        val words: @Composable (TextAlign) -> Unit = { align ->
            Text("${volume.volume.name} read", fontSize = 14.sp, lineHeight = 19.sp, color = RoxyColors.muted, textAlign = align)
            if (next != null) {
                Text("Up next", fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent, modifier = Modifier.padding(top = 10.dp))
                Text(fullName(next), fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, textAlign = align, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                Text(volumeFacts(next), fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 2.dp))
                PlayButton("Read ${next.name}", Modifier.padding(top = 16.dp).widthIn(min = 210.dp).testTag("manga-next-read"), icon = Icons.AutoMirrored.Filled.MenuBook, height = 46.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent) { onNext(next) }
            } else {
                Text("You're up to date", fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, textAlign = align, modifier = Modifier.padding(top = 8.dp))
                Text("That was the last one here.", fontSize = 14.sp, lineHeight = 19.sp, color = RoxyColors.muted, textAlign = align, modifier = Modifier.padding(top = 2.dp))
            }
            Text(
                "Back to ${volume.series.title}", fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, textAlign = align, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onSeries).padding(horizontal = 12.dp, vertical = 12.dp).testTag("manga-back-to-series"),
            )
        }
        if (low) Row(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            cover()
            Column(Modifier.padding(start = if (next != null) 28.dp else 0.dp).widthIn(max = 420.dp)) { words(TextAlign.Start) }
        } else Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            cover()
            Spacer(Modifier.height(20.dp))
            words(TextAlign.Center)
        }
    }
}
