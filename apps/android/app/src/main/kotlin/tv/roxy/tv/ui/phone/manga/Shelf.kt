package tv.roxy.tv.ui.phone.manga

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.toBitmap
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.manga.Back
import tv.roxy.tv.manga.Part
import tv.roxy.tv.manga.Run
import tv.roxy.tv.manga.backsOf
import tv.roxy.tv.manga.boards
import tv.roxy.tv.manga.fullName
import tv.roxy.tv.manga.number
import tv.roxy.tv.manga.thickness
import tv.roxy.tv.manga.volumeFacts
import tv.roxy.tv.manga.volumeFraction
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Books on boards, their backs to the room: as thick as they have pages, each back a slice
 * of its cover. A tap brings a book out and turns its cover, the next opens it; a press
 * anywhere else puts it back. The backs of a series come on one picture (a sheet), and a
 * book is flat until it is reached for: hundreds of pictures would be slow to come and to
 * draw. The web's Shelf.tsx, drawn by hand here: one canvas a book.
 */

private const val GAP = 2
private const val BETWEEN = 26
private const val BOOK = 176
private const val BOOK_LARGE = 240
/** How far a book turns when it comes out: nearly to its cover. */
private const val TURN = 76f

/** What of a shelf is remembered: the book that is out, and whose press this is. */
@Stable
internal class ShelfState {
    var out by mutableStateOf<String?>(null)
    /** The book under the finger: the press that puts a book back is one that is not on it. */
    var under: String? = null
}

@Composable
internal fun rememberShelf(): ShelfState = remember { ShelfState() }

/** A press anywhere on the page but on the book that is out puts it back. */
internal fun Modifier.putsBooksBack(state: ShelfState): Modifier = pointerInput(state) {
    awaitEachGesture {
        // (After the books have seen it: they say whose it is.)
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        if (state.under != state.out) state.out = null
        state.under = null
    }
}

/** How the boards of a page are cut: once for a width, for a page's list to show them one by one. */
@Stable
internal class Boards(val rows: List<List<Part>>, val high: Int, val backs: Map<String, Map<String, Back>>)

@Composable
internal fun rememberBoards(runs: List<Run>, room: Dp): Boards {
    val words = plateWords()
    return remember(runs, room, words) {
        val high = if (room < 560.dp) BOOK else BOOK_LARGE
        Boards(boards(runs, room.value.toInt() - 2 * EDGE, high, coverWidth(high), GAP, BETWEEN, words), high, runs.associate { it.key to backsOf(it) })
    }
}

/** How much larger than usual the plates' words are: they follow the phone's text size as far as a board's edge has room. */
@Composable
private fun plateWords(): Float = LocalDensity.current.fontScale.coerceIn(1f, 1.25f)

private fun coverWidth(high: Int) = (high * 0.68f).roundToInt()

/** The books stand this far in from a board's ends. */
private const val EDGE = 6

/** The boards as a list's items. [key]: tells this shelf's boards from another's on the page. */
internal fun LazyListScope.boardItems(key: String, boards: Boards, state: ShelfState, hands: ShelfHands, modifier: Modifier = Modifier) {
    items(boards.rows.size, key = { "$key-$it" }, contentType = { "board" }) { Board(boards.rows[it], boards, state, hands, modifier) }
}

internal class ShelfHands(
    val open: (MangaVolume) -> Unit,
    /** The press of a series' plate; null: there are none. */
    val series: ((String) -> Unit)? = null,
    /** Who the books are of, where they have no plate. */
    val label: String? = null,
    /** What a long press on a book offers; null: nothing. */
    val menu: (@Composable (MangaVolume, close: () -> Unit) -> Unit)? = null,
)

@Composable
private fun Board(parts: List<Part>, boards: Boards, state: ShelfState, hands: ShelfHands, modifier: Modifier) {
    val high = boards.high
    val measure = rememberTextMeasurer(64)
    val bodies = parts.flatMap { it.books }
    val isOut = bodies.any { it.id == state.out }
    // (The board with the book that is out lies over its neighbours: the tip stands over the board above.)
    Box(modifier = modifier.fillMaxWidth().zIndex(if (isOut) 1f else 0f).padding(top = 26.dp).drawBehind { board() }.testTag("manga-board")) {
        Row(modifier = Modifier.padding(horizontal = EDGE.dp), horizontalArrangement = Arrangement.spacedBy(BETWEEN.dp), verticalAlignment = Alignment.Bottom) {
            for (part in parts) {
                val sheets = remember(part) { part.books.mapNotNull { boards.backs[part.run.key]?.get(it.id)?.sheet }.distinct() }
                val pictures = sheets.associateWith { rememberSheet(it) }
                Column(modifier = Modifier.width(IntrinsicMin(part.wide.dp))) {
                    Row(horizontalArrangement = Arrangement.spacedBy(GAP.dp)) {
                        for (v in part.books) {
                            val back = boards.backs[part.run.key]?.get(v.id)
                            Book(v, part.run.title ?: hands.label, thickness(v.pages, high), high, back, pictures[back?.sheet], state, hands, measure)
                        }
                    }
                    Plate(part, hands)
                }
            }
        }
        if (isOut) Tip(parts, high, state)
    }
}

/** At least [width], and as wide as its books when one of them is out. */
private data class IntrinsicMin(val width: Dp)
private fun Modifier.width(least: IntrinsicMin): Modifier = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    layout(maxOf(p.width, least.width.roundToPx()), p.height) { p.place(0, 0) }
}

/** The board: its top seen from a little above, and its edge. */
private fun DrawScope.board() {
    val edge = 20.dp.toPx()
    val top = 16.dp.toPx()
    val y = size.height - edge
    val inset = 10.dp.toPx()
    drawPath(
        Path().apply { moveTo(inset, y - top); lineTo(size.width - inset, y - top); lineTo(size.width, y); lineTo(0f, y); close() },
        Brush.verticalGradient(listOf(Color(0xFF15151B), Color(0xFF24242D)), y - top, y),
    )
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF34343F), Color(0xFF22222A), Color(0xFF1A1A21)), y, size.height), Offset(0f, y), Size(size.width, edge), CornerRadius(3.dp.toPx()))
    drawRect(Color.White.copy(alpha = 0.10f), Offset(0f, y), Size(size.width, 1.dp.toPx()))
}

/** The series' name on the board's edge. The press reaches up to the books' feet: the plate alone is too low for a finger. */
@Composable
private fun Plate(part: Part, hands: ShelfHands) {
    val title = part.run.title
    val go = hands.series
    Box(
        modifier = Modifier.height(27.dp).then(if (title != null && go != null) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) { go(part.run.key) }.semantics { contentDescription = title }.testTag("manga-plate-" + part.run.key) else Modifier),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (title != null) Text(
            title, fontSize = artText(11f * plateWords()), lineHeight = artText(16f), fontWeight = FontWeight.Bold, color = Color(0xFFCFCFD6), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 2.dp).widthInPart(part.wide.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.07f)).padding(horizontal = 8.dp),
        )
    }
}

private fun Modifier.widthInPart(most: Dp) = layout { m, _ ->
    val p = m.measure(Constraints(maxWidth = most.roundToPx()))
    layout(p.width, p.height) { p.place(0, 0) }
}

/** Words that are part of a drawing: their size is the drawing's, whatever text size the phone is set to (the label says them aloud). */
@Composable
private fun artText(dp: Float) = (dp / LocalDensity.current.fontScale).sp

/** The name of the book that is out, over it, kept on the board from end to end. */
@Composable
private fun Tip(parts: List<Part>, high: Int, state: ShelfState) {
    var at = EDGE.toFloat()
    var middle = 0f
    var volume: MangaVolume? = null
    for (p in parts) {
        var x = at
        for (v in p.books) {
            if (v.id == state.out) { volume = v; middle = x + openWidth(thickness(v.pages, high).toFloat(), high) / 2 }
            x += thickness(v.pages, high) + GAP
        }
        at += p.wide + BETWEEN
    }
    val v = volume ?: return
    Box(modifier = Modifier.layout { m, c ->
        val p = m.measure(Constraints(maxWidth = c.maxWidth))
        layout(c.maxWidth, 0) { p.place((middle.dp.roundToPx() - p.width / 2).coerceIn(0, maxOf(0, c.maxWidth - p.width)), -p.height - 8.dp.roundToPx()) }
    }) {
        Column(modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF2C2C36)).padding(horizontal = 11.dp, vertical = 6.dp).testTag("manga-tip"), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(fullName(v), fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (v.progress?.finished == true) "Read" else volumeFacts(v), fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted, maxLines = 1)
        }
    }
}

private fun openWidth(t: Float, high: Int) = coverWidth(high) * sin(rad(TURN)) + t * cos(rad(TURN))
private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()

@Composable
private fun Book(v: MangaVolume, series: String?, t: Int, high: Int, back: Back?, sheet: ImageBitmap?, state: ShelfState, hands: ShelfHands, measure: TextMeasurer) {
    val out = state.out == v.id
    var menu by remember { mutableStateOf(false) }
    val turn = animateFloatAsState(if (out || menu) TURN else 0f, tween(340, easing = FastOutSlowInEasing), label = "book")
    // Its cover is fetched, and it has sides, from when it first comes out.
    var box by remember { mutableStateOf(false) }
    if (out && !box) box = true
    val w = coverWidth(high)
    val read = v.progress?.finished == true
    val label = (if (series != null) "$series, " else "") + fullName(v) + ", " + (if (read) "Read" else volumeFacts(v))
    Box(
        modifier = Modifier
            .zIndex(if (out) 1f else 0f)
            .layout { m, _ ->
                val deg = turn.value
                val width = ((w * sin(rad(deg)) + t * cos(rad(deg))).dp).roundToPx()
                val p = m.measure(Constraints.fixed(width, high.dp.roundToPx()))
                layout(width, p.height) { p.place(0, 0) }
            }
            .pointerInput(v.id) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); state.under = v.id } }
            .combinedClickable(
                remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                onClickLabel = if (out) "open it" else "have a look",
                onLongClick = if (hands.menu != null) ({ menu = true }) else null,
                onLongClickLabel = if (hands.menu != null) "what can be done with it" else null,
            ) { if (state.out == v.id) hands.open(v) else state.out = v.id }
            .semantics { contentDescription = label }
            .testTag("manga-book-" + v.id),
    ) {
        if (box) Box(
            // Bound at the right, as manga is: the cover lies along the back's left edge.
            modifier = Modifier.offsetBy { (w * sin(rad(turn.value)) - w).dp.roundToPx() }.requiredWidth(w.dp).requiredHeight(high.dp)
                .graphicsLayer { transformOrigin = TransformOrigin(1f, 0.5f); rotationY = -(90f - turn.value); cameraDistance = 14f; alpha = if (turn.value > 1f) 1f else 0f }
                .clip(RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp)),
        ) {
            val app = RoxyApp.get(LocalContext.current)
            RoxyImage(v.cover?.let { app.api.manga.artUrl(it, widthPx(w.dp)) }, fullName(v), Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Transparent, 0.92f to Color.Transparent, 0.97f to Color.Black.copy(alpha = 0.22f), 1f to Color.White.copy(alpha = 0.2f))))
        }
        val accent = ShowsColors.accent
        val onAccent = ShowsColors.onAccent
        Box(
            modifier = Modifier.offsetBy { (w * sin(rad(turn.value))).dp.roundToPx() }.requiredWidth(t.dp).requiredHeight(high.dp)
                .graphicsLayer { transformOrigin = TransformOrigin(0f, 0.5f); rotationY = turn.value; cameraDistance = 14f }
                .bookBack(if (v.number == null) (v.title ?: v.name) else series.orEmpty(), v.number?.let(::number) ?: "•", read, volumeFraction(v), back, sheet, high, measure, accent, onAccent),
        )
        val m = hands.menu
        if (m != null && menu) tv.roxy.tv.ui.phone.PageMenu(expanded = true, onDismissRequest = { menu = false }) { m(v) { menu = false } }
    }
}

private fun Modifier.offsetBy(x: Density.() -> Int): Modifier = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
    layout(p.width, p.height) { p.placeWithLayer(x(), 0) }
}

/** A book's back: its slice of the sheet, the series' name down it, its number, a tick when it is read and a ribbon when it is begun. */
private fun Modifier.bookBack(name: String, no: String, read: Boolean, part: Float?, back: Back?, sheet: ImageBitmap?, high: Int, measure: TextMeasurer, accent: Color, onAccent: Color): Modifier = drawWithCache {
    val words = { dp: Float, weight: FontWeight -> TextStyle(color = Color.White, fontSize = (dp / fontScale).sp, fontWeight = weight) }
    val num = measure.measure(no, words(14f, FontWeight.ExtraBold), maxLines = 1, softWrap = false)
    val foot = size.height - 9.dp.toPx() - (if (read) 21.dp.toPx() else 0f)
    val numTop = foot - num.size.height
    val titleTop = 14.dp.toPx()
    val pad = 7.dp.toPx()
    // (A thin book's name is as large as its back is wide.)
    val title = measure.measure(name, words(minOf(12f, size.width / density * 0.62f), FontWeight.ExtraBold), overflow = TextOverflow.Ellipsis, maxLines = 1, softWrap = false, constraints = Constraints(maxWidth = maxOf(0f, numTop - titleTop - 2 * pad - 6.dp.toPx()).toInt()))
    val sides = Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.5f), 0.22f to Color.White.copy(alpha = 0.1f), 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.45f))
    val dusk = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.5f), 0.6f to Color.Black.copy(alpha = 0.3f), 1f to Color.Black.copy(alpha = 0.72f))
    onDrawBehind {
        // Its pages, a line above it.
        val lip = 4.dp.toPx()
        drawPath(Path().apply { moveTo(3.dp.toPx(), -lip); lineTo(size.width - 3.dp.toPx(), -lip); lineTo(size.width - 1.dp.toPx(), 0f); lineTo(1.dp.toPx(), 0f); close() }, Color(0xFFBDB7A8))
        val shape = CornerRadius(2.dp.toPx())
        drawRoundRect(Color(0xFF2A2A33), cornerRadius = shape)
        if (back != null && sheet != null) {
            val cell = 64f * sheet.height / 240f
            val slice = minOf(cell, size.width * sheet.height / size.height)
            drawImage(sheet, IntOffset((back.cell * cell + (cell - slice) / 2).roundToInt(), 0), IntSize(slice.toInt(), sheet.height), IntOffset.Zero, IntSize(size.width.roundToInt(), size.height.roundToInt()))
        }
        drawRoundRect(sides, cornerRadius = shape)
        drawRoundRect(dusk, cornerRadius = shape)
        val tw = title.size.width + 2 * pad
        val th = title.size.height + 1.dp.toPx()
        drawRoundRect(Color(0x9E08080C), Offset((size.width - th) / 2, titleTop), Size(th, tw), shape)
        translate((size.width + title.size.height) / 2, titleTop + pad) { rotate(90f, Offset.Zero) { drawText(title) } }
        drawText(num, topLeft = Offset((size.width - num.size.width) / 2, numTop))
        if (read) {
            val r = 8.dp.toPx()
            val c = Offset(size.width / 2, size.height - 8.dp.toPx() - r)
            drawCircle(accent, r, c)
            drawPath(Path().apply { moveTo(c.x - r * 0.45f, c.y); lineTo(c.x - r * 0.1f, c.y + r * 0.36f); lineTo(c.x + r * 0.48f, c.y - r * 0.36f) }, onAccent, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (part != null) {
            val rw = 6.dp.toPx()
            val h = (20 + 60 * part).dp.toPx()
            val x = size.width - 2.dp.toPx() - rw
            val y = size.height + 8.dp.toPx() - h
            drawPath(Path().apply { moveTo(x, y); lineTo(x + rw, y); lineTo(x + rw, y + h); lineTo(x + rw / 2, y + h - 5.dp.toPx()); lineTo(x, y + h); close() }, accent)
        }
    }
}

/** A sheet of backs, small in memory (it is dimmed and covered with words) and drawable at any width. */
@Composable
private fun rememberSheet(name: String): ImageBitmap? {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val sharp = LocalDensity.current.density > 1.5f
    var picture by remember(name) { mutableStateOf<ImageBitmap?>(null) }
    var tries by remember(name) { mutableStateOf(0) }
    tv.roxy.tv.ui.components.OnServerBack { if (picture == null) tries++ }
    LaunchedEffect(name, sharp, tries) {
        val ask = ImageRequest.Builder(context).data(app.api.manga.backsUrl(name, sharp)).size(coil3.size.Size.ORIGINAL).allowHardware(false).bitmapConfig(android.graphics.Bitmap.Config.RGB_565).build()
        picture = (SingletonImageLoader.get(context).execute(ask) as? SuccessResult)?.image?.toBitmap()?.asImageBitmap()
    }
    return picture
}
