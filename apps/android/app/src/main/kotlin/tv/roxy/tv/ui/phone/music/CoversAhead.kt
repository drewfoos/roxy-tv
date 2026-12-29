package tv.roxy.tv.ui.phone.music

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.PictureAsk

/** A cover as it is about to be drawn: its name, and how wide. */
data class CoverAsk(val art: String, val size: Dp)

/** How long the same rows must be on the screen before the covers past them are fetched: a list flung through asks for none of what it only passes. */
internal const val COVERS_AHEAD_AFTER_MS = 60L

/** Between two covers fetched ahead: those of the rows on the screen, asked for meanwhile, are not behind a whole screen of them. */
internal const val COVERS_AHEAD_GAP_MS = 8L

/** How many covers are remembered as asked for: about what a screen and the ones around it show. (One asked for longer ago may have left the memory again.) */
private const val COVERS_REMEMBERED = 64

/** The picture [ask] draws, address for address and at its size what [Cover] asks for: the copy on the phone, else the server's. */
internal fun pictureOf(app: RoxyApp, ask: CoverAsk, density: Density): PictureAsk? {
    val px = with(density) { ask.size.roundToPx() }
    val address = artFrom(ask.art, px, online = true, kept = { app.keptSongs.extras?.cover(it) }, server = app.api.music::artUrl).address
    return address?.let { PictureAsk(it, px, px) }
}

/** The covers a picture made of several draws ([Collage]). */
internal fun collageCovers(arts: List<String>, size: Dp): List<CoverAsk> = if (arts.size < 4) arts.take(1).map { CoverAsk(it, size) } else arts.take(4).map { CoverAsk(it, size / 2) }

/** The line in use is paid for by the megabyte. */
internal fun paidLine(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

/** Makes [covers] ready to draw, one after another; only over a line that costs nothing (they may never be looked at). */
internal suspend fun coversReady(app: RoxyApp, covers: List<CoverAsk>, density: Density) {
    if (paidLine(app)) return
    for (cover in covers.distinct()) {
        pictureOf(app, cover, density)?.let(app.picturesAhead::toMemory)
        delay(COVERS_AHEAD_GAP_MS)
    }
}

/**
 * The covers a list shows next, made ready to draw before their rows come on the screen, the
 * way the list was last moved. A row was put together with nothing in it otherwise, and its
 * cover came a moment later (on the phone fading in over a fifth of a second), however fast
 * the server was.
 *
 * [of]: what is listed ([count] rows of it). [reach]: how many rows past the ones on the
 * screen. [shows]: the rows on the screen (null: none yet). [covers]: what row i draws.
 */
@Composable
internal fun CoversAhead(of: Any?, count: Int, reach: Int, shows: () -> IntRange?, covers: (Int) -> List<CoverAsk>) {
    val app = RoxyApp.get(LocalContext.current)
    val density = LocalDensity.current
    val asks by rememberUpdatedState(covers)
    val seen by rememberUpdatedState(shows)
    LaunchedEffect(of, count) {
        val asked = LinkedHashSet<PictureAsk>()
        var top = 0
        snapshotFlow { seen() }.filterNotNull().distinctUntilChanged().collectLatest { on ->
            delay(COVERS_AHEAD_AFTER_MS)
            val next = rowsAhead(on, up = on.first < top, count, reach)
            top = on.first
            for (i in next) for (cover in asks(i)) {
                val picture = pictureOf(app, cover, density) ?: continue
                if (!asked.add(picture)) continue
                if (asked.size > COVERS_REMEMBERED) asked.remove(asked.first())
                app.picturesAhead.toMemory(picture)
                delay(COVERS_AHEAD_GAP_MS)
            }
        }
    }
}

/** The rows after those [on] the screen, the nearest first; before them where the list was moved [up]. */
internal fun rowsAhead(on: IntRange, up: Boolean, count: Int, reach: Int): IntProgression =
    if (up) on.first - 1 downTo maxOf(0, on.first - reach) else on.last + 1..minOf(count - 1, on.last + reach)

/** The cover of the song in row [i] of a list of [tracks] (none for a row that is no song: a head before them). */
internal fun songCovers(tracks: List<MusicTrack>, i: Int): List<CoverAsk> = listOfNotNull(tracks.getOrNull(i)?.art?.let { CoverAsk(it, SongRowCover) })

internal val LazyListState.onScreen: IntRange? get() = layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) null else it.first().index..it.last().index }
internal val LazyGridState.onScreen: IntRange? get() = layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) null else it.first().index..it.last().index }
