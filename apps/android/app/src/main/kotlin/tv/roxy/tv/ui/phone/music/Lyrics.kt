package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.ui.components.RoxyImage
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.CancellationException
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicTrack

/*
 * A song's words, as the web shows them (apps/web/src/music/MusicBar.tsx, "LyricsView").
 * Synced lyrics follow the song: the line being sung is bright and kept in the middle, and
 * a press on a line goes to it. Scrolling by hand is left alone for a few seconds before
 * the view follows the song again.
 */

/** A line lights up this long before it is sung, as the eye reads ahead of the ear. */
const val LYRICS_AHEAD_MS = 250L

/** After a scroll by hand the view stays where it was put for this long before it follows the song again. */
const val LYRICS_HANDS_OFF_MS = 4_000L

/** The line of synced lyrics being sung at [ms]: the last one that has started (-1 before the first). */
fun lyricIndexAt(lines: List<LyricLine>, ms: Long): Int {
    var lo = 0
    var hi = lines.lastIndex
    var at = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].ms <= ms) {
            at = mid
            lo = mid + 1
        } else hi = mid - 1
    }
    return at
}

/** Which line is lit for a song at [positionMs]: none for words that are not timed. */
fun litLine(lyrics: Lyrics, positionMs: Long): Int = if (lyrics.synced) lyricIndexAt(lyrics.lines, positionMs + LYRICS_AHEAD_MS) else -1

/** Whether the view follows the song now, or is left where a hand put it ([handsOffUntil]: until when). */
fun lyricsFollow(now: Long, handsOffUntil: Long): Boolean = now >= handsOffUntil

/** A song's words, as far as they are read. */
sealed interface LyricsState {
    /** The song has none (the library says so; nothing is asked). */
    data object None : LyricsState
    data object Reading : LyricsState
    data object Failed : LyricsState
    data class Ready(val lyrics: Lyrics) : LyricsState
}

/** A song's words as they are read: none to ask for, being read, read, or failed. Asked for once a song, when they are first looked at. */
@Composable
private fun wordsOf(track: MusicTrack, read: suspend (id: String) -> Lyrics): LyricsState {
    var state by remember(track.id) { mutableStateOf<LyricsState>(if (track.lyrics == null) LyricsState.None else WordsRead.of(track.id)?.let { LyricsState.Ready(it) } ?: LyricsState.Reading) }
    LaunchedEffect(track.id) {
        // Read before (they were looked at, put away and looked at again): they are there, and the server is not asked twice.
        if (track.lyrics == null || state is LyricsState.Ready) return@LaunchedEffect
        state = try {
            LyricsState.Ready(read(track.id).also { WordsRead.keep(track.id, it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LyricsState.Failed
        }
    }
    return state
}

/**
 * The words that were read, by song, while the app runs: the last few songs' only. What a
 * page remembers goes when the page does (the words are put away and looked at again),
 * and the same song's words would be asked of the server each time. A reading that failed
 * is not kept: it is asked again.
 */
internal object WordsRead {
    const val MOST = 24
    private val known = object : LinkedHashMap<String, Lyrics>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lyrics>?): Boolean = size > MOST
    }

    @Synchronized fun of(id: String): Lyrics? = known[id]
    @Synchronized fun keep(id: String, words: Lyrics) { known[id] = words }
    @Synchronized fun forget() = known.clear()
}

/** Where the song is, asked four times a second while its words are on screen. */
@Composable
private fun placeOf(track: MusicTrack, hands: PlayerHands): Long {
    var position by remember(track.id) { mutableLongStateOf(hands.position()) }
    LaunchedWhileStarted(track.id) {
        while (true) {
            position = hands.position()
            kotlinx.coroutines.delay(250)
        }
    }
    return position
}

/** The lyrics of the song in the player, as a page of their own. [read] asks the server for a song's words. */
@Composable
fun LyricsPage(track: MusicTrack, hands: PlayerHands, read: suspend (id: String) -> Lyrics, onClose: () -> Unit) {
    LyricsBody(track, wordsOf(track, read), placeOf(track, hands), onSeek = hands.seekTo, onClose = onClose)
}

/**
 * The song's words in the cover's place on the player, as the reference shows them: the
 * cover itself, blurred and washed, with the lines over it and the one being sung on its
 * rounded fill. The rest of the player stays as it is around them.
 */
@Composable
fun LyricsInPlace(track: MusicTrack, positionMs: Long, onSeek: (Long) -> Unit, read: suspend (id: String) -> Lyrics, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    val state = wordsOf(track, read)
    val cover = RoxyApp.get(LocalContext.current).api.music.artUrl(track.art, BLURRED_COVER_PX)
    Box(modifier = modifier.clip(RoundedCornerShape(16.dp)).background(look.page).testTag("music-lyrics")) {
        if (cover != null) RoxyImage(cover, track.title, modifier = Modifier.fillMaxSize().blur(24.dp), placeholderTextSize = 0)
        Box(modifier = Modifier.fillMaxSize().background(look.page.copy(alpha = if (cover != null) 0.55f else 1f)))
        when (state) {
            LyricsState.None -> Said("No lyrics for this song", "A file named like the song, ending in .lrc or .txt, beside it in the music folder gives it some.")
            LyricsState.Reading -> Box(modifier = Modifier.fillMaxSize().testTag("lyrics-reading"))
            LyricsState.Failed -> Said("The lyrics could not be read.", null)
            is LyricsState.Ready -> if (state.lyrics.lines.isEmpty()) Said("No lyrics for this song.", null) else Lines(track.id, state.lyrics, positionMs, System::currentTimeMillis, onSeek, small = true)
        }
    }
}

@Composable
internal fun LyricsBody(track: MusicTrack, state: LyricsState, positionMs: Long, now: () -> Long = System::currentTimeMillis, onSeek: (Long) -> Unit = {}, onClose: () -> Unit = {}) {
    val look = LocalMusicLook.current
    // The reference's way: the words lie over the song's own cover, blurred and washed with the page's colour.
    val cover = RoxyApp.get(LocalContext.current).api.music.artUrl(track.art, BLURRED_COVER_PX)
    Box(modifier = Modifier.fillMaxSize().background(look.page)) {
        if (cover != null) RoxyImage(cover, track.title, modifier = Modifier.fillMaxSize().blur(28.dp), placeholderTextSize = 0)
        Box(modifier = Modifier.fillMaxSize().background(look.page.copy(alpha = if (cover != null) 0.62f else 1f)))
    }
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().testTag("music-lyrics")) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Back to the player" }.testTag("lyrics-close"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = look.text, modifier = Modifier.size(26.dp)) }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(track.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, fontSize = 12.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        when (state) {
            LyricsState.None -> Said("No lyrics for this song", "A file named like the song, ending in .lrc or .txt, beside it in the music folder gives it some.")
            LyricsState.Reading -> Box(modifier = Modifier.fillMaxSize().testTag("lyrics-reading"))
            LyricsState.Failed -> Said("The lyrics could not be read.", null)
            is LyricsState.Ready -> if (state.lyrics.lines.isEmpty()) Said("No lyrics for this song.", null) else Lines(track.id, state.lyrics, positionMs, now, onSeek)
        }
    }
}

@Composable
private fun Said(title: String, more: String?) {
    val look = LocalMusicLook.current
    Column(modifier = Modifier.fillMaxSize().padding(36.dp).testTag("lyrics-none"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = look.text, textAlign = TextAlign.Center)
        if (more != null) Text(more, fontSize = 13.sp, lineHeight = 18.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Lines(songId: String, lyrics: Lyrics, positionMs: Long, now: () -> Long, onSeek: (Long) -> Unit, small: Boolean = false) {
    val look = LocalMusicLook.current
    val list = rememberLazyListState()
    val lit = litLine(lyrics, positionMs)
    // Left alone for a while after a scroll by hand.
    var handsOffUntil by remember(songId) { mutableLongStateOf(0L) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) handsOffUntil = now() + LYRICS_HANDS_OFF_MS }
    }
    // The line being sung is kept in the MIDDLE of the box, whatever the box's height and the line's own (a line
    // that wraps is taller). The list has half the box as its room above the first line and under the last, so the
    // first line and the last can stand in the middle too; then a line is in the middle when its top is half its own
    // height above it. (It was parked by a figure made for the old whole-page words: in the cover's place the line
    // stood off the middle, and the first lines of a song stayed at the top.)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val middle = maxHeight / 2
    val guess = with(LocalDensity.current) { (if (small) 39.dp else 45.dp).toPx() }.toInt()
    LaunchedEffect(lit) {
        if (lit < 0 || !lyricsFollow(now(), handsOffUntil)) return@LaunchedEffect
        fun seen() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == lit }
        // Not on screen (the song was moved far, or the list was): it is put there at once, by a guess of its height.
        if (seen() == null) list.scrollToItem(lit, scrollOffset = lineOffset(guess))
        // On screen, as the next line nearly always is: one move to the middle, quick at first and slowing in, as the
        // reference's lines glide (lyricsMoveMs). (The list's own "animate to an item" starts towards a place past a
        // near line and then corrects itself, and a move that starts slowly reads as late.)
        val line = seen() ?: return@LaunchedEffect
        val info = list.layoutInfo
        val by = offMiddle(line.offset, line.size, info.viewportStartOffset, info.viewportEndOffset)
        val ms = lyricsMoveMs(by, info.viewportEndOffset - info.viewportStartOffset)
        if (by != 0) list.animateScrollBy(by.toFloat(), tween(ms, easing = if (ms <= LYRICS_GLIDE_MS) LinearOutSlowInEasing else FastOutSlowInEasing))
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("lyrics-lines"), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = middle, bottom = middle)) {
        items(lyrics.lines.size, key = { it }, contentType = { "line" }) { i ->
            val line = lyrics.lines[i]
            val on = i == lit
            // One size for every line, in the middle of the page; the line being sung lies on a
            // rounded fill of the colour, and the others step back the further they are from it.
            if (lyrics.synced) Text(
                line.text.ifEmpty { "♪" }, fontSize = if (small) 15.sp else 20.sp, lineHeight = if (small) 21.sp else 27.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = lineStrength(i, lit)),
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(8.dp))
                    .then(if (on) Modifier.background(look.fill.copy(alpha = 0.55f).compositeOver(look.page).copy(alpha = 0.6f)) else Modifier)
                    .clickable(role = Role.Button) { onSeek(line.ms) }.semantics { selected = on }.padding(vertical = 7.dp, horizontal = 8.dp).testTag("lyrics-line"),
            ) else Text(
                line.text.ifEmpty { " " }, fontSize = if (small) 14.sp else 17.sp, lineHeight = if (small) 20.sp else 25.sp, color = look.text, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp, horizontal = 4.dp).testTag("lyrics-line"),
            )
        }
        if (lyrics.cut) item(key = "cut") { From("The lyrics go on: only the start is shown.") }
        // Not the song's own: said, with where they are from.
        if (lyrics.source == "online") item(key = "from") { From("Lyrics from lrclib.net") }
    }
    }
}

/** How long the next line takes to come to the middle, and the longest a line far off takes (the reference's figures: 300 and 620 ms). */
const val LYRICS_GLIDE_MS = 300
const val LYRICS_TRAVEL_MS = 620

/**
 * How long the list takes to bring a line to the middle: the next line glides (anything
 * nearer than a quarter of what is seen), a line further off (the song was moved) travels
 * longer the further it is.
 */
fun lyricsMoveMs(distancePx: Int, viewPx: Int): Int {
    val far = if (viewPx <= 0) 0f else (kotlin.math.abs(distancePx).toFloat() / viewPx).coerceIn(0f, 1f)
    return if (far < 0.25f) LYRICS_GLIDE_MS else Math.round(LYRICS_GLIDE_MS + (LYRICS_TRAVEL_MS - LYRICS_GLIDE_MS) * far)
}

/**
 * How far the list is to move for a line to stand in the middle of what is seen: the
 * line's middle less the view's ([lineTop] and the view's two ends are counted from the
 * same place, as the list counts them).
 */
fun offMiddle(lineTop: Int, lineSize: Int, viewStart: Int, viewEnd: Int): Int = lineTop + lineSize / 2 - (viewStart + viewEnd) / 2

/** How far past a line's top the list is scrolled for the line to stand in the middle, when the list's room above its first line is half the box: half the line's own height. */
fun lineOffset(linePx: Int): Int = linePx / 2

/** How strongly a line is written: the one being sung fully, its neighbours less the further they are from it; with no line sung yet, all alike. */
fun lineStrength(line: Int, lit: Int): Float = when {
    lit < 0 -> 0.82f
    line == lit -> 0.95f
    kotlin.math.abs(line - lit) == 1 -> 0.5f
    kotlin.math.abs(line - lit) == 2 -> 0.4f
    else -> 0.25f
}

@Composable
private fun From(text: String) {
    Text(text, fontSize = 12.sp, color = LocalMusicLook.current.soft, modifier = Modifier.fillMaxWidth().padding(top = 18.dp, start = 4.dp).testTag("lyrics-from"))
}
