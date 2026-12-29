package tv.roxy.tv.ui.phone.manga

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import timber.log.Timber
import tv.roxy.tv.manga.Drawn
import tv.roxy.tv.manga.PageDamaged
import tv.roxy.tv.manga.PageDecoder
import tv.roxy.tv.manga.PageFiles
import tv.roxy.tv.manga.PageState
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.phone.GreyButton
import java.io.IOException
import kotlin.math.roundToInt

/** What a page's picture is drawn on until it has come. */
private val Blank = Color(0xFF16161B)

/**
 * A piece of a page ([slice] of [of]; most are one), drawn [drawn] large: a quiet sheet
 * until it has come, a circle when that takes a while, and its own words when it does not.
 * [close]: it is looked at from near, so its file's own pixels are opened (fetched, if a
 * smaller copy was); what was drawn stays until they are there.
 */
@Composable
internal fun PageLeaf(model: ReaderModel, files: PageFiles, page: Int, drawn: Drawn, modifier: Modifier = Modifier, slice: Int = 0, of: Int = 1, close: Boolean = false) {
    val width = drawn.w.roundToInt()
    val url = remember(model, page) { model.url(page, drawn.w) }
    val state = model.lane.state(url)
    var picture by remember(model, page, slice, of) { mutableStateOf<ImageBitmap?>(null) }
    var broken by remember(model, page) { mutableStateOf(false) }
    var tries by remember(model, page) { mutableIntStateOf(0) }
    LaunchedEffect(model, url, state, width, slice, of, tries) {
        if (state != PageState.Here) return@LaunchedEffect
        try {
            // (Asked for once more when the system emptied the cache meanwhile.)
            val file = files.file(url)
            if (model.sizeOf(page) == null) PageDecoder.measure(file)?.let { model.measured(page, it) }
            picture = PageDecoder.open(file, width, slice, of).asImageBitmap()
            broken = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.i("manga: page %d could not be opened: %s", page, e.message)
            if (e !is PageDamaged) files.forget(url)
            broken = true
        }
    }
    val retry = { broken = false; files.forget(url); tries++; model.lane.again(url) }
    LaunchedEffect(model.returns) { if (broken) retry() }
    var own by remember(model, page, slice, of) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model, page, close, picture != null) {
        if (!close || of > 1) { own = null; return@LaunchedEffect }
        val has = model.sizeOf(page)?.w ?: return@LaunchedEffect
        val shown = picture ?: return@LaunchedEffect
        if (shown.width >= has) return@LaunchedEffect
        delay(120) // (the fingers are still at it)
        own = try { PageDecoder.open(files.file(model.whole(page)), has).asImageBitmap() } catch (e: CancellationException) { throw e } catch (e: IOException) { Timber.i("manga: page %d stays as it is: %s", page, e.message); null }
    }
    val failed = broken || state == PageState.Failed
    Box(modifier.background(if (picture == null) Blank else Color.Transparent).testTag("page-$page-$slice"), contentAlignment = Alignment.Center) {
        val p = own ?: picture
        if (p != null) Image(p, contentDescription = "Page ${page + 1}", contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
        else if (failed) Failed(page, retry)
        else {
            var late by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(500); late = true }
            if (late) LoadingCircle(34.dp, tag = "page-waiting")
        }
    }
}

@Composable
private fun Failed(page: Int, onRetry: () -> Unit) {
    Column(Modifier.padding(20.dp).testTag("page-failed-$page"), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Page ${page + 1} couldn't be loaded", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
        Text("It may be damaged, or Roxy didn't answer.", fontSize = 13.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        GreyButton("Try again", Modifier.padding(top = 12.dp), icon = Icons.Filled.Refresh, onClick = onRetry)
    }
}

/** [Drawn] as a size to lay out. */
@Composable
internal fun Modifier.drawnAt(d: Drawn): Modifier = with(LocalDensity.current) { this@drawnAt.size(d.w.toDp(), d.h.toDp()) }
