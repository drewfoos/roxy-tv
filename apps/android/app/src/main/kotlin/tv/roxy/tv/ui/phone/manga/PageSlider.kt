package tv.roxy.tv.ui.phone.manga

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import tv.roxy.tv.manga.chapterAt
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.theme.ShowsColors
import kotlin.math.roundToInt

private val PREVIEW = 110.dp

/** The page a finger at [x] of a slider [width] wide is on; [rtl]: its start is at the right. */
internal fun pageAt(x: Float, width: Float, pages: Int, rtl: Boolean): Int {
    if (width <= 0 || pages <= 1) return 0
    val part = (x / width).coerceIn(0f, 1f)
    return ((if (rtl) 1 - part else part) * (pages - 1)).roundToInt()
}

/**
 * Where one is in the volume, running the way it is read, with a tick where each chapter
 * begins. Under a finger it shows the page it would go to, small, and goes there when the
 * finger lets go. [picture]: the address of a page's small copy.
 */
@Composable
internal fun PageSlider(model: ReaderModel, picture: (Int) -> String, onGo: (Int) -> Unit, modifier: Modifier = Modifier) {
    val pages = model.pages
    val rtl = model.rtl
    var at by remember { mutableStateOf<Int?>(null) }
    val now = at ?: minOf(model.opening.lastOrNull() ?: (pages - 1), pages - 1)
    val go by rememberUpdatedState(onGo)
    val accent = ShowsColors.accent
    Box(modifier.fillMaxWidth()) {
        Canvas(
            Modifier.fillMaxWidth().height(40.dp)
                .pointerInput(pages, rtl) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        at = pageAt(down.position.x, size.width.toFloat(), pages, rtl)
                        while (true) {
                            val c = awaitPointerEvent().changes.first()
                            c.consume()
                            at = pageAt(c.position.x, size.width.toFloat(), pages, rtl)
                            if (!c.pressed) break
                        }
                        at?.let { go(it) }
                        at = null
                    }
                }
                .semantics {
                    contentDescription = "Page"
                    stateDescription = "${now + 1} of $pages"
                    progressBarRangeInfo = ProgressBarRangeInfo(now.toFloat(), 0f..maxOf(1, pages - 1).toFloat(), maxOf(0, pages - 2))
                    setProgress { go(it.roundToInt().coerceIn(0, pages - 1)); true }
                }
                .testTag("manga-slider"),
        ) {
            val y = size.height / 2
            val thick = 4.dp.toPx()
            fun x(page: Int): Float { val part = if (pages > 1) page.toFloat() / (pages - 1) else 0f; return size.width * if (rtl) 1 - part else part }
            val round = CornerRadius(thick / 2)
            drawRoundRect(Color.White.copy(alpha = 0.26f), Offset(0f, y - thick / 2), Size(size.width, thick), round)
            val to = x(now)
            drawRoundRect(accent, Offset(if (rtl) to else 0f, y - thick / 2), Size(if (rtl) size.width - to else to, thick), round)
            for (c in model.volume.chapters) if (c.page in 1 until pages) drawRoundRect(Color.White.copy(alpha = 0.8f), Offset(x(c.page) - 1.dp.toPx(), y - 5.dp.toPx()), Size(2.dp.toPx(), 10.dp.toPx()), CornerRadius(1.dp.toPx()))
            drawCircle(accent, (if (at != null) 10.dp else 7.dp).toPx(), Offset(to, y))
        }
        at?.let { p -> Preview(model, p, pages, rtl, picture) }
    }
}

@Composable
private fun Preview(model: ReaderModel, page: Int, pages: Int, rtl: Boolean, picture: (Int) -> String) {
    // (A finger that runs over sixty pages asks for the one it rests on.)
    var rests by remember { mutableIntStateOf(page) }
    LaunchedEffect(page) { delay(60); rests = page }
    val chapter = chapterAt(model.volume.chapters, page)
    Box(Modifier.layout { m, c ->
        val p = m.measure(Constraints(maxWidth = c.maxWidth))
        val part = if (pages > 1) page.toFloat() / (pages - 1) else 0f
        val x = (c.maxWidth * (if (rtl) 1 - part else part)).toInt()
        layout(c.maxWidth, 0) { p.place((x - p.width / 2).coerceIn(0, maxOf(0, c.maxWidth - p.width)), -p.height - 10.dp.roundToPx()) }
    }) {
        Column(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xF2202028)).padding(6.dp).testTag("manga-preview"), horizontalAlignment = Alignment.CenterHorizontally) {
            val s = model.sizeOf(rests)
            // (A piece of a strip is shown by its top.)
            Box(Modifier.width(PREVIEW).aspectRatio(if (s != null) (s.w.toFloat() / s.h).coerceIn(0.6f, 1.6f) else 0.7f).clip(RoundedCornerShape(6.dp))) {
                RoxyImage(picture(rests), "Page ${rests + 1}", Modifier.fillMaxSize(), placeholderTextSize = 0)
            }
            Text("${page + 1} / $pages", fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 5.dp))
            if (chapter != null) Text(chapter.name, fontSize = 11.sp, lineHeight = 14.sp, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = PREVIEW))
        }
    }
}
