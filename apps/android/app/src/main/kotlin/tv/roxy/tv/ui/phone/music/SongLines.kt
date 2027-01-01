package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.titleWide

/*
 * Songs beside each other on a tablet. A song's row is a band across the page; across a
 * tablet it was a hand and a half long, its heart and its menu a screen away from its name
 * (the owner: "look a little long"). There a line has two or three of them, each about as
 * wide as on a phone, read from left to right. On a phone, and on a fold that is open, a
 * line is one song, as it was.
 */

/** The narrowest a song's row gets beside another: its name keeps the room it has on most phones. */
private const val SONG_LEAST = 340

/** How many songs (or playlists, or genres) lie beside each other on a page [width] dp wide. */
internal fun songsAcross(width: Int): Int = (width / SONG_LEAST).coerceAtLeast(1)

@Composable
internal fun songsAcross(): Int = if (titleWide()) songsAcross(LocalConfiguration.current.screenWidthDp) else 1

/** What the key of a song in a page's list begins with; its place in the page's songs is the number at the end ([rememberSongList]). */
internal const val SONG_KEY = "song:"

/** The songs of a page before they are read: [lines] of them. */
@Composable
internal fun SongsWaiting(lines: Int, modifier: Modifier = Modifier, gap: Dp = SongRowGap) {
    val across = songsAcross()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        repeat(lines) { Row(horizontalArrangement = Arrangement.spacedBy(SongRowGap)) { repeat(across) { Bone(Modifier.weight(1f).height(SongRowHeight), shape = RectangleShape) } } }
    }
}

/** [count] rows, [across] to a line and [gap] apart; [row] draws the one at a place. One to a line, each is an item of the list with its own [key], as ever. */
internal fun LazyListScope.lines(count: Int, across: Int, gap: Dp, key: (Int) -> String, contentType: String, modifier: Modifier = Modifier, row: @Composable (i: Int, modifier: Modifier) -> Unit) {
    if (across <= 1) {
        items(count, key = key, contentType = { contentType }) { i -> row(i, modifier) }
        return
    }
    items((count + across - 1) / across, key = { key(it * across) }, contentType = { contentType + across }) { line ->
        Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (i in line * across until (line + 1) * across) {
                if (i < count) key(key(i)) { row(i, Modifier.weight(1f)) } else Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Songs as lines of a list ([lines]), a song's gap between them. */
internal fun LazyListScope.songLines(count: Int, across: Int, key: (Int) -> String, contentType: String = "song", row: @Composable (i: Int, modifier: Modifier) -> Unit) =
    lines(count, across, SongRowGap, key, contentType, Modifier.songRow(), row)

/** The songs in these [lines] of a list that has nothing but songs. */
internal fun songsOn(lines: IntRange, across: Int): IntRange = lines.first * across..lines.last * across + across - 1

/** The line song [n] stands in, counted from a list's first song, when its songs are in runs that each begin a line of their own (an album's discs, a history's days) at [starts]. */
internal fun lineOf(n: Int, across: Int, starts: List<Int>): Int {
    val run = starts.indexOfLast { it <= n }.coerceAtLeast(0)
    return (1..run).sumOf { (starts[it] - starts[it - 1] + across - 1) / across } + (n - starts.getOrElse(run) { 0 }) / across
}

/**
 * The list of a page with songs, [across] to a line: turned, it stays at the song it was
 * at. (A list keeps its place by the line's number, and a line then holds more or fewer.)
 * [starts]: see [lineOf]. [place]: which song a line's key names, if it is a song's.
 */
@Composable
internal fun rememberSongList(across: Int, starts: List<Int> = ONE_RUN, place: (key: String) -> Int? = ::placeOf): LazyListState {
    val list = rememberLazyListState()
    val was = remember { intArrayOf(across) }
    // The line it was turned to, and the song that was for: turned back it is that song again, not its line's first.
    val went = remember { intArrayOf(-1, 0) }
    SideEffect {
        val before = was[0]
        if (before == across) return@SideEffect
        was[0] = across
        val top = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex } ?: return@SideEffect
        val first = (top.key as? String)?.let(place) ?: return@SideEffect // a head stands at the top: it stays there by itself
        val n = if (top.index == went[0]) went[1] else first
        went[0] = top.index - lineOf(first, before, starts) + lineOf(n, across, starts)
        went[1] = n
        list.requestScrollToItem(went[0])
    }
    return list
}

private val ONE_RUN = listOf(0)

internal fun placeOf(key: String): Int? = if (key.startsWith(SONG_KEY)) key.substringAfterLast(':').toIntOrNull() else null
