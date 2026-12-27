package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue

/** How many bars the song's shape is drawn as. */
const val WAVE_BARS = 80

/**
 * The song's shape as [n] bars, each from 0 to 1: the loudest of the server's levels in
 * the bar's stretch of the song, against the loudest of the whole song (so a quiet song
 * has a shape too). No levels (not read yet, a song that has none): flat.
 */
fun waveBars(levels: List<Int>, n: Int = WAVE_BARS): List<Float> {
    if (levels.isEmpty() || n <= 0) return List(n.coerceAtLeast(0)) { 0f }
    val top = levels.max().coerceAtLeast(1)
    return List(n) { i ->
        val from = i * levels.size / n
        val to = maxOf(from + 1, (i + 1) * levels.size / n).coerceAtMost(levels.size)
        levels.subList(from.coerceAtMost(levels.size - 1), to).max().coerceAtLeast(0).toFloat() / top
    }
}

/**
 * The songs' shapes that were read, by song, while the app runs: the last ones only. The
 * shape of the song that plays, and of the one after it, is read when the song begins
 * ([ahead], PhoneRoot), not when the player is opened, so the line is drawn as the song from
 * the player's first frame. A reading that failed is not kept: it is asked again.
 */
internal object ShapesRead {
    const val MOST = 64
    private val known = object : LinkedHashMap<String, List<Int>>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Int>>?): Boolean = size > MOST
    }

    /** Named by its file's size too: a song whose file was replaced has another shape. */
    private fun name(t: MusicTrack) = t.id + ":" + t.size

    @Synchronized fun of(t: MusicTrack): List<Int>? = known[name(t)]
    @Synchronized fun keep(t: MusicTrack, levels: List<Int>) { known[name(t)] = levels }
    @Synchronized fun forget() = known.clear()

    /** The shape of [t]: as it was read before, or by [read]. Empty when it could not be read. */
    suspend fun ahead(t: MusicTrack, read: suspend (id: String) -> List<Int>): List<Int> = of(t) ?: try {
        read(t.id).also { keep(t, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
}

/** Reads the shape of the song that plays and of the one Next goes to, whenever either is another. Never returns. */
internal suspend fun readShapesAhead(now: Flow<NowPlaying>, queue: Flow<PlayQueue>, read: suspend (id: String) -> List<Int>) =
    combine(now, queue) { n, q -> listOfNotNull(n.track, q.nextIndex(n.repeat, auto = false)?.let { q.entries.getOrNull(it)?.track }) }
        .distinctUntilChangedBy { songs -> songs.map { it.id to it.size } }
        .collectLatest { songs -> for (t in songs) ShapesRead.ahead(t, read) }

/** How many of [n] bars are played when the song stands at [at] (0 to 1): a bar counts once the song has passed its middle. */
fun barsPlayed(at: Float, n: Int = WAVE_BARS): Int = (at.coerceIn(0f, 1f) * n + 0.5f).toInt().coerceIn(0, n)

/**
 * Where the song is, drawn as the song: upright bars with round ends about a middle
 * line, the played ones in the look's pale tone and the rest faint, as the reference
 * draws its player. A press or a drag along it moves the song ([onDrag] while the finger
 * is down, [onLetGo] when it lifts). The bars stand as they are from the moment the shape is
 * there: they used to rise from flat, 0.6 s at every song and every opening of the player
 * (the owner, 2026-12-27: "the seek expanding is honestly annoying").
 */
@Composable
fun WaveSeek(bars: List<Float>, at: Float, enabled: Boolean, onDrag: (Float) -> Unit, onLetGo: () -> Unit, modifier: Modifier = Modifier, mirrored: MirroredBars? = null) {
    val look = LocalMusicLook.current
    val drag by rememberUpdatedState(onDrag)
    val letGo by rememberUpdatedState(onLetGo)
    val played = look.accent.copy(alpha = 0.92f)
    val rest = look.text.copy(alpha = 0.20f)
    Canvas(
        modifier = modifier
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                if (enabled) setProgress { v -> drag(v.coerceIn(0f, 1f)); letGo(); true }
            }
            .pointerInput(enabled) { if (enabled) detectTapGestures { o -> drag((o.x / size.width).coerceIn(0f, 1f)); letGo() } }
            .pointerInput(enabled) {
                if (enabled) detectHorizontalDragGestures(onDragStart = { o -> drag((o.x / size.width).coerceIn(0f, 1f)) }, onDragEnd = { letGo() }, onDragCancel = { letGo() }) { change, _ ->
                    drag((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) {
        val n = bars.size
        if (n == 0) return@Canvas
        val slot = size.width / n
        val wide = slot * 0.54f
        val least = 3.dp.toPx()
        val done = barsPlayed(at, n)
        mirrored?.frame()
        for (i in 0 until n) {
            val tall = maxOf(least, bars[i] * size.height)
            // Behind the bar, the visualiser's: the same bar reaching out above and below with the music.
            mirrored?.let { m ->
                val reach = m.reach(i, n, (tall / 2 - wide / 2) / density) * density
                drawRoundRect(m.colour(i, n), topLeft = Offset(i * slot + (slot - wide) / 2, size.height / 2 - reach - wide / 2), size = Size(wide, 2 * reach + wide), cornerRadius = CornerRadius(wide / 2))
            }
            drawRoundRect(if (i < done) played else rest, topLeft = Offset(i * slot + (slot - wide) / 2, (size.height - tall) / 2), size = Size(wide, tall), cornerRadius = CornerRadius(wide / 2))
        }
    }
}
