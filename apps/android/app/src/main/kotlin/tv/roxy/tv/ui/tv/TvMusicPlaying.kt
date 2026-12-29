package tv.roxy.tv.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.NativeKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.Repeat
import tv.roxy.tv.ui.Following
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.phone.music.Cover
import tv.roxy.tv.ui.phone.music.CoverAsk
import tv.roxy.tv.ui.phone.music.CoverLights
import tv.roxy.tv.ui.phone.music.CoversAhead
import tv.roxy.tv.ui.phone.music.LYRICS_GLIDE_MS
import tv.roxy.tv.ui.phone.music.LaunchedWhileStarted
import tv.roxy.tv.ui.phone.music.LocalBackdrop
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.LyricsState
import tv.roxy.tv.ui.phone.music.MusicIcons
import tv.roxy.tv.ui.phone.music.PlayerBackdrop
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SceneLight
import tv.roxy.tv.ui.phone.music.ShapesRead
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.backdropWorn
import tv.roxy.tv.ui.phone.music.barsPlayed
import tv.roxy.tv.ui.phone.music.clock
import tv.roxy.tv.ui.phone.music.lineOffset
import tv.roxy.tv.ui.phone.music.lineStrength
import tv.roxy.tv.ui.phone.music.litLine
import tv.roxy.tv.ui.phone.music.lyricsMoveMs
import tv.roxy.tv.ui.phone.music.offMiddle
import tv.roxy.tv.ui.phone.music.onScreen
import tv.roxy.tv.ui.phone.music.oneLine
import tv.roxy.tv.ui.phone.music.panelColours
import tv.roxy.tv.ui.phone.music.played
import tv.roxy.tv.ui.phone.music.queueEntries
import tv.roxy.tv.ui.phone.music.queueSays
import tv.roxy.tv.ui.phone.music.rememberShade
import tv.roxy.tv.ui.phone.music.repeatSays
import tv.roxy.tv.ui.phone.music.waveBars
import tv.roxy.tv.ui.phone.music.wordsOf

/*
 * What plays, on the TV: what the phone's open player has, laid out as the web's is for a
 * wide screen (alone in the middle, on the phone's panel, it left half of the screen empty).
 * The background over the whole screen, one even shade on it; the song at the left, large,
 * with its line and one row of buttons; and at the right, lying straight on the background,
 * the song's words or the queue. Put away, the song has the screen to itself, and stays so.
 */

/** How far a press of Left or Right on the song's line moves. */
const val TV_SEEK_STEP_MS = 10_000L

/** How long after the last press the song goes there: several presses are one move. */
const val TV_SEEK_AFTER_MS = 350L

/** A held key stops this far before the song's end: past it the next song would begin. */
private const val SEEK_STOPS_SHORT_MS = 2_000L

/** How far each repeat of a held key moves: a song of any length is gone through in about five seconds. */
fun heldStep(durationMs: Long): Long = (durationMs / 90).coerceIn(1_000L, TV_SEEK_STEP_MS)

/** Where a step from [position] lands in a song of [duration] ms (0: not known). */
fun steppedTo(position: Long, duration: Long, forward: Boolean, step: Long = TV_SEEK_STEP_MS): Long {
    val to = position + if (forward) step else -step
    return if (duration > 0) to.coerceIn(0, duration) else to.coerceAtLeast(0)
}

/** What stands beside the player: nothing, the queue, the song's words. [key]: as it is kept on the device (Prefs.musicTvBeside). */
enum class PlayerSide(val key: String) {
    None("none"), Queue("queue"), Lyrics(tv.roxy.tv.data.TV_BESIDE_AT_FIRST);

    companion object {
        fun of(key: String): PlayerSide = entries.firstOrNull { it.key == key } ?: Lyrics
    }
}

/** The player's column and what stands beside it. The line, its times and the buttons are as wide as each other: three quarters of the screen, so one look takes all of it in on a large TV. */
private val CoverSize = 260.dp
private val LineWidth = 720.dp
private val LineWidthBeside = 440.dp
private val SideWidth = 412.dp
/** From the screen's edges: the song at the left, what stands beside it at the right. */
private val BesideEdge = 40.dp

/** The Play button's disc, a little larger than the buttons beside it; and the room between the line and the row of them, the line lit or not. */
private val PlayDisc = 54.dp
private val UnderTheLine = 12.dp

/** How many bars the song's line has, for its width with nothing beside the player and with something: about as close in both. */
private const val TV_WAVE_BARS = 150
private const val TV_WAVE_BARS_BESIDE = 110

@Composable
fun TvNowPlaying(
    now: NowPlaying, queue: PlayQueue, note: String?, hands: TvMusicHands, lyrics: suspend (id: String) -> Lyrics,
    /** What the player adds to its song's menu: how it plays, the queue's own. */
    playback: List<SheetEntry> = emptyList(),
    /** What was chosen to stand beside the player, and what a press on its buttons chooses: kept by whoever shows this page. A song without words has the queue there where the words were chosen. */
    side: PlayerSide = PlayerSide.None, onSide: (PlayerSide) -> Unit = {},
    /** The song's shape, from the server; without it its line stays flat. */
    wave: (suspend (id: String) -> List<Int>)? = null,
) {
    val track = now.track
    if (track == null) {
        TvMusicPage { TvMusicSays("Nothing is playing.", modifier = Modifier.padding(start = 48.dp, top = 40.dp)) }
        return
    }
    TvMusicColors { PlayingBody(track, now, queue, note, hands, lyrics, playback, side, onSide, wave) }
}

@Composable
private fun PlayingBody(
    track: MusicTrack, now: NowPlaying, queue: PlayQueue, note: String?, hands: TvMusicHands, lyrics: suspend (id: String) -> Lyrics,
    playback: List<SheetEntry>, side: PlayerSide, onSide: (PlayerSide) -> Unit, wave: (suspend (id: String) -> List<Int>)?,
) {
    val look = LocalMusicLook.current
    val memory = rememberFocusMemory()
    // Where the song is, read only by what shows it (its line in the drawing, the time, the words): a look
    // twice a second composed this whole page again, 146 scopes a look with its queue (MusicTickTest).
    val position = remember(track.id) { mutableLongStateOf(hands.player.position()) }
    var duration by remember(track.id) { mutableLongStateOf(track.measuredMs ?: track.durationMs) }
    // Looked at while the page is on screen (a delay goes on with the app in the background; six-area audit L8).
    LaunchedWhileStarted(track.id) {
        while (true) {
            position.longValue = hands.player.position()
            hands.player.duration().takeIf { it > 0 }?.let { duration = it }
            delay(500)
        }
    }
    // The remote is always on something of the page: on Play when it opens, on what it was on when it is come back to, and
    // on Play again when what it was on went (a row taken out of the queue, the words of a song that is over).
    var has by remember { mutableStateOf(false) }
    LaunchedEffect(has) { if (!has) retryEachFrame("music: what plays") { memory.restore("toggle") } }
    val focused = remember { mutableStateOf("toggle") }
    val within = focused.value == IN_QUEUE || focused.value == IN_WORDS
    // With the remote in the queue it stays, though the song that began meanwhile has words: it would go from under the hand.
    val suits = if (side == PlayerSide.Lyrics && track.lyrics == null) PlayerSide.Queue else side
    val stood = remember { arrayOf(suits) }
    if (!(within && stood[0] == PlayerSide.Queue && side == PlayerSide.Lyrics)) stood[0] = suits
    val open = stood[0]
    // The press that opens the queue puts the remote in it; a page come back to with its queue open does not.
    val enters = remember { booleanArrayOf(false) }
    fun show(which: PlayerSide) {
        val next = if (open == which) PlayerSide.None else which
        enters[0] = next == PlayerSide.Queue
        onSide(next)
    }
    // Out of the queue or the words to their button; from the buttons Back leaves the player, whatever stands beside it.
    BackHandler(enabled = within) { memory.tryFocus(if (open == PlayerSide.Queue) "queue" else "lyrics") }
    val sideTarget = remember { SideTarget() }
    val lastButton = remember { arrayOf("toggle") }

    Box(modifier = Modifier.fillMaxSize().background(look.page).onFocusChanged { has = it.hasFocus }.testTag("music-now")) {
        PlayerGround(track, held = { hands.sheet.ask != null })
        val alone = open == PlayerSide.None
        Column(modifier = Modifier.fillMaxHeight().then(if (alone) Modifier.fillMaxWidth() else Modifier.padding(start = BesideEdge).width(LineWidthBeside)), horizontalAlignment = Alignment.CenterHorizontally) {
            Cover(track.art, track.title, CoverSize, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 28.dp).shadow(20.dp, RoundedCornerShape(12.dp), clip = false))
            Column(modifier = Modifier.width(if (alone) LineWidth else LineWidthBeside), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(track.title, color = look.text, fontSize = TvMusicType.playing, lineHeight = 31.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp).oneLine(31.sp))
                val by = listOfNotNull(track.artist, track.album).filter { it.isNotEmpty() }.joinToString("  \u2022  ")
                Text(by, color = look.soft, fontSize = TvMusicType.by, lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(22.sp))
                // What the player has to say of itself (the server is away, a song was passed over). Its place is kept while there is nothing to say.
                Text(note.orEmpty(), color = look.accent, fontSize = TvMusicType.second, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(20.dp))
                SongSeek(
                    track, position, duration, hands.player, wave, bars = if (alone) TV_WAVE_BARS else TV_WAVE_BARS_BESIDE,
                    modifier = Modifier.focusKey(memory, "line").onFocusChanged { if (it.isFocused) focused.value = "line" }.focusProperties {
                        up = FocusRequester.Cancel; left = FocusRequester.Cancel; right = FocusRequester.Cancel
                        down = memory.requester(lastButton[0])
                    },
                )
                Buttons(track, now, open, hands, playback, ::show) { name, first, last ->
                    Modifier.focusKey(memory, name).onFocusChanged { if (it.isFocused) { focused.value = name; lastButton[0] = name } }.focusProperties {
                        up = memory.requester("line")
                        down = FocusRequester.Cancel
                        if (first) left = FocusRequester.Cancel
                        if (last) right = sideTarget.into()?.let(memory::requester) ?: FocusRequester.Cancel
                    }
                }
                // What the button the remote is on does: the pictures alone are read from across a room by who knows them.
                Text(captionOf(focused.value, now, track, open, liked(track, hands)), color = look.soft, fontSize = TvMusicType.second, lineHeight = 18.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp).testTag("now-caption"))
            }
        }
        when (open) {
            PlayerSide.None -> Unit
            PlayerSide.Queue -> Beside(Modifier.onFocusChanged { if (it.hasFocus) focused.value = IN_QUEUE }) { QueueSide(queue, now, hands, memory, sideTarget, enter = { enters[0].also { enters[0] = false } }) }
            PlayerSide.Lyrics -> Beside(Modifier.onFocusChanged { if (it.hasFocus) focused.value = IN_WORDS }) { LyricsSide(track, position, lyrics, hands.player, memory, sideTarget) }
        }
    }
}

/** Under everything: the background the player wears, and over all of it one shade, as strong as its words need anywhere on the screen, with a breath of the song's colour (Backdrop.kt). */
@Composable
private fun PlayerGround(track: MusicTrack, held: () -> Boolean) {
    val look = LocalMusicLook.current
    val backdrop = LocalBackdrop.current
    val worn = backdropWorn(backdrop.kind)
    val scene = remember { SceneLight() }
    val shade = rememberShade(backdrop.kind, track.art, look, backdrop.light ?: track.art?.let { CoverLights.of(it) }?.across(), scene)
    PlayerBackdrop(backdrop.kind, track.art, look, shade, backdrop.moves, picture = backdrop.picture, scene = scene, topShade = 0.dp, held = held)
    Box(modifier = Modifier.fillMaxSize().drawBehind { drawRect(Brush.verticalGradient(panelColours(look, worn, shade().panel))) })
}

@Composable
private fun liked(track: MusicTrack, hands: TvMusicHands): Boolean {
    val hearts = hands.hearts ?: return false
    val version by hearts.version.collectAsStateWithLifecycle()
    return remember(version, track.id, track.favorite) { hearts.isOn("track", track.id, track.favorite) }
}

/** What the remote is on, for the words under the buttons, while it is in the queue or among the song's words. */
private const val IN_QUEUE = "in the queue"
private const val IN_WORDS = "in the words"

/** The words under the buttons, for the one the remote is on. */
internal fun captionOf(name: String, now: NowPlaying, track: MusicTrack, side: PlayerSide, liked: Boolean): String = when (name) {
    "line" -> "Left and Right move through the song"
    "heart" -> if (liked) "In your liked songs" else "Like"
    "more" -> "More"
    "shuffle" -> if (now.shuffled) "Shuffle is on" else "Shuffle"
    "previous" -> "Previous"
    "toggle" -> if (now.playing || now.loading) "Pause" else "Play"
    "next" -> "Next"
    "repeat" -> repeatSays(now.repeat)
    "lyrics" -> if (track.lyrics == null) "No lyrics for this song" else if (side == PlayerSide.Lyrics) "Hide the lyrics" else "Lyrics"
    "queue" -> if (side == PlayerSide.Queue) "Hide the queue" else "Queue: ${now.index + 1} of ${now.count}"
    IN_QUEUE -> "OK plays it, hold OK for its menu"
    IN_WORDS -> "OK goes to that line"
    else -> ""
}

/** The player's one row of buttons: the song's own at the left, the player's in the middle, what can stand beside it at the right. [place]: what a button's modifier is, by its name and whether it is at an end. */
@Composable
private fun Buttons(track: MusicTrack, now: NowPlaying, open: PlayerSide, hands: TvMusicHands, playback: List<SheetEntry>, show: (PlayerSide) -> Unit, place: (name: String, first: Boolean, last: Boolean) -> Modifier) {
    val p = hands.player
    val pauses = now.playing || now.loading
    val look = LocalMusicLook.current
    val small = 44.dp
    val gap = if (open == PlayerSide.None) 10.dp else 3.dp
    Row(modifier = Modifier.fillMaxWidth().padding(top = UnderTheLine), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (hands.hearts != null) {
                val on = liked(track, hands)
                TvMusicButton(if (on) MusicIcons.HeartFull else MusicIcons.Heart, if (on) "Liked" else "Like", { hands.hearts.toggle("track", track.id, track.favorite) }, on = on, dot = false, size = small, modifier = place("heart", true, false))
            }
            hands.menus?.let { m -> TvMusicButton(MusicIcons.More, "More", { hands.sheet.show(m.song(track, playback)) }, size = small, modifier = place("more", hands.hearts == null, false)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            TvMusicButton(MusicIcons.Shuffle, if (now.shuffled) "Shuffle is on" else "Shuffle", { p.setShuffle(!now.shuffled) }, on = now.shuffled, size = small, modifier = place("shuffle", hands.hearts == null && hands.menus == null, false))
            TvMusicButton(MusicIcons.Previous, "Previous", p.previous, size = small, modifier = place("previous", false, false))
            Box(modifier = Modifier.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                TvMusicButton(if (pauses) MusicIcons.Pause else MusicIcons.Play, if (pauses) "Pause" else "Play", p.toggle, disc = true, size = PlayDisc, modifier = place("toggle", false, false))
                // Still being fetched: it can be paused all the same, with a circle going round it.
                if (now.loading) LoadingCircle(size = PlayDisc, stroke = 2.dp, color = look.onFill, tag = "now-loading")
            }
            TvMusicButton(MusicIcons.Next, "Next", p.next, size = small, modifier = place("next", false, false))
            TvMusicButton(if (now.repeat == Repeat.One) MusicIcons.RepeatOne else MusicIcons.Repeat, repeatSays(now.repeat), p.cycleRepeat, on = now.repeat != Repeat.Off, size = small, modifier = place("repeat", false, false))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            TvMusicButton(MusicIcons.Lyrics, if (track.lyrics != null) "Lyrics" else "Lyrics: this song has none", { show(PlayerSide.Lyrics) }, on = open == PlayerSide.Lyrics, size = small, modifier = place("lyrics", false, false))
            TvMusicButton(MusicIcons.Queue, "Queue", { show(PlayerSide.Queue) }, on = open == PlayerSide.Queue, size = small, modifier = place("queue", false, true))
        }
    }
}

/**
 * The song's line, with where it is and how long it is at its ends. With the remote on it
 * Left and Right go ten seconds back and on, faster while they are held; the line and the
 * time show where that is at once, and the song goes there a moment after the last press.
 * OK is the player's own Pause and Play.
 */
@Composable
private fun SongSeek(track: MusicTrack, position: MutableLongState, duration: Long, player: PlayerHands, wave: (suspend (id: String) -> List<Int>)?, bars: Int, modifier: Modifier) {
    val look = LocalMusicLook.current
    var levels by remember(track.id, track.size) { mutableStateOf(ShapesRead.of(track).orEmpty()) }
    LaunchedEffect(track.id, track.size, wave != null) { if (levels.isEmpty() && wave != null) levels = ShapesRead.ahead(track, wave) }
    val shape = remember(levels, bars) { waveBars(levels, bars) }
    // Where the presses have brought it; null while the song is just playing.
    val sought = remember(track.id) { mutableStateOf<Long?>(null) }
    val soughtNow by sought
    LaunchedEffect(soughtNow) {
        val to = soughtNow ?: return@LaunchedEffect
        delay(TV_SEEK_AFTER_MS)
        player.seekTo(to)
        position.longValue = to
        sought.value = null
    }
    val length by rememberUpdatedState(duration)
    val focused = remember { mutableStateOf(false) }
    // The times' room: as much as this song's need, the same for as long as it plays.
    val times = if (duration >= 3_600_000) 66.dp else if (duration >= 600_000) 52.dp else 43.dp
    Row(modifier = Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Following({ clock(sought.value ?: position.longValue) }) { time -> Text(time, color = look.soft, fontSize = TvMusicType.second, maxLines = 1, modifier = Modifier.width(times).testTag("now-position")) }
        Box(
            modifier = modifier.weight(1f).height(48.dp).testTag("now-seek")
                .semantics { contentDescription = "Where the song is" }
                .onFocusChanged { focused.value = it.isFocused }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown || (e.key != Key.DirectionLeft && e.key != Key.DirectionRight) || length <= 0) return@onPreviewKeyEvent false
                    val held = (e.nativeKeyEvent as NativeKeyEvent).repeatCount > 0
                    val end = (length - SEEK_STOPS_SHORT_MS).coerceAtLeast(0)
                    val forward = e.key == Key.DirectionRight
                    val from = sought.value ?: position.longValue
                    val to = steppedTo(from, length, forward, step = if (held) heldStep(length) else TV_SEEK_STEP_MS).coerceAtMost(end)
                    // At an end of the line there is nowhere further: a key held there sent the song to the same place again and again.
                    if (if (forward) to > from else to < from) sought.value = to
                    true
                }
                .okPress(true, player.toggle, null)
                .focusable()
                .drawBehind {
                    val on = focused.value
                    val room = 10.dp.toPx()
                    if (on) drawRoundRect(look.accent.copy(alpha = 0.16f), cornerRadius = CornerRadius(16.dp.toPx()))
                    val wide = size.width - 2 * room
                    val at = played(sought.value ?: position.longValue, length)
                    val slot = wide / shape.size
                    val bar = slot * 0.54f
                    val done = barsPlayed(at, shape.size)
                    val least = 3.dp.toPx()
                    val high = size.height - 12.dp.toPx()
                    val heard = look.accent.copy(alpha = 0.92f)
                    val rest = look.text.copy(alpha = 0.22f)
                    for (i in shape.indices) {
                        val tall = maxOf(least, shape[i] * high)
                        drawRoundRect(if (i < done) heard else rest, topLeft = Offset(room + i * slot + (slot - bar) / 2, (size.height - tall) / 2), size = Size(bar, tall), cornerRadius = CornerRadius(bar / 2))
                    }
                    // The place itself, while the remote is on the line: what Left and Right move.
                    if (on) drawRoundRect(Color.White, topLeft = Offset(room + wide * at - 1.5.dp.toPx(), 3.dp.toPx()), size = Size(3.dp.toPx(), size.height - 6.dp.toPx()), cornerRadius = CornerRadius(1.5.dp.toPx()))
                },
        )
        Text(clock(duration), color = look.soft, fontSize = TvMusicType.second, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(times))
    }
}

/** What stands beside the player says where the remote goes in: the last thing it was on there, while that is on screen. */
private class SideTarget {
    var into: () -> String? = { null }
}

/** The place at the right where the queue and the words stand, straight on the background. */
@Composable
private fun BoxScope.Beside(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.align(Alignment.CenterEnd).padding(top = 20.dp, bottom = 20.dp, end = BesideEdge).width(SideWidth).fillMaxHeight().testTag("now-beside")) { content() }
}

/** A list that goes on fades away at that end: itself, whatever moves behind it. */
private fun Modifier.fadesWhereItGoesOn(list: ScrollableState, over: Dp): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val h = over.toPx()
    if (list.canScrollBackward) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = h), size = Size(size.width, h), blendMode = BlendMode.DstIn)
    if (list.canScrollForward) drawRect(
        Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - h, endY = size.height), topLeft = Offset(0f, size.height - h), size = Size(size.width, h), blendMode = BlendMode.DstIn,
    )
}

/** The queue: the song that plays marked in it. OK on another plays it, on the one that plays goes back to the player's buttons; held, a row's menu. */
@Composable
private fun QueueSide(queue: PlayQueue, now: NowPlaying, hands: TvMusicHands, memory: FocusMemory, target: SideTarget, enter: () -> Boolean) {
    val look = LocalMusicLook.current
    val latestQueue by rememberUpdatedState(queue)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (now.index - 2).coerceAtLeast(0))
    val last = remember { arrayOfNulls<String>(1) }
    /** The row the remote is on: its entry and its place. */
    val on = remember { arrayOfNulls<Pair<Long, Int>>(1) }
    val plays = queue.entries.getOrNull(now.index)?.key
    fun keyOf(entry: Long) = "queue/$entry"
    target.into = { rowTarget(list, last[0], plays?.let(::keyOf)) }
    LaunchedEffect(Unit) { if (enter()) retryEachFrame("music: the queue") { target.into()?.let(memory::tryFocus) == true } }
    // The queue follows the song while the remote is not in it.
    LaunchedEffect(now.index) { if (on[0] == null && now.index >= 0) list.animateScrollToItem((now.index - 1).coerceAtLeast(0)) }
    // The queue is drawn a frame behind, as a grid's tiles are (TvTileGrid): a row taken out with the remote on it hands the
    // focus to the one in its place FIRST. One that simply went left it to the system, which put it on the first row.
    var shown by remember { mutableStateOf(queue.entries to now.index) }
    LaunchedEffect(queue.entries, now.index) {
        val gone = on[0]?.takeIf { (key, _) -> queue.entries.none { it.key == key } }
        val next = gone?.let { (key, _) ->
            val before = shown.first.takeWhile { it.key != key }.count { b -> queue.entries.any { it.key == b.key } }
            queue.entries.getOrNull(before.coerceAtMost(queue.entries.lastIndex))?.let { keyOf(it.key) }
        }
        val handed = next == null || memory.tryFocus(next)
        shown = queue.entries to now.index
        if (!handed) retryEachFrame("music: a row taken out") { memory.tryFocus(next!!) }
    }
    val (rows, playsAt) = shown
    val hearts = hands.hearts?.version?.collectAsStateWithLifecycle()
    Column {
        TvMusicHead("Queue", null, count = queueSays(queue), modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp))
        CoversAhead(rows, rows.size, reach = linesOnScreen(TileForm.Row), shows = { list.onScreen }) { i -> listOfNotNull(rows.getOrNull(i)?.track?.art?.let { CoverAsk(it, songCover(TvSongRowHeight)) }) }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().fadesWhereItGoesOn(list, 26.dp).testTag("now-queue"), contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp)) {
            itemsIndexed(rows, key = { _, e -> keyOf(e.key) }) { i, e ->
                val liked = hands.hearts != null && remember(hearts?.value, e.track) { hands.hearts.isOn("track", e.track.id, e.track.favorite) }
                TvSongRow(
                    e.track, playing = i == playsAt, mark = (i + 1).toString(), liked = liked,
                    // By the entry, in the queue as it is when it is pressed or chosen (as the phone's queue does): a
                    // menu left open while the queue changed went by the queue it was drawn with and acted on another song.
                    // The song that plays: back to the player's buttons, on Play/Pause (as the phone's queue goes back to its player); another: it plays.
                    onClick = { latestQueue.let { q -> q.entries.indexOfFirst { it.key == e.key }.takeIf { it >= 0 }?.let { at -> if (at == q.index) memory.tryFocus("toggle") else hands.player.jump(at) } } },
                    onLongClick = { hands.menus?.let { m -> hands.sheet.show(m.song(e.track, extra = queueEntries(e.key, { latestQueue }, hands.player))) } },
                    modifier = Modifier.padding(bottom = 2.dp).fillMaxWidth().focusKey(memory, keyOf(e.key))
                        .onFocusChanged { if (it.isFocused) { last[0] = keyOf(e.key); on[0] = e.key to i } else if (it.hasFocus.not() && on[0]?.first == e.key && latestQueue.entries.any { q -> q.key == e.key }) on[0] = null }
                        .focusProperties {
                            left = memory.requester("queue")
                            right = FocusRequester.Cancel
                            if (i == 0) up = FocusRequester.Cancel
                            if (i == rows.lastIndex) down = FocusRequester.Cancel
                        },
                )
            }
        }
    }
}

/** The song's words beside it: the line being sung lit and kept in the middle while the remote is not among them. OK on a line goes to it. */
@Composable
private fun LyricsSide(track: MusicTrack, position: State<Long>, read: suspend (id: String) -> Lyrics, player: PlayerHands, memory: FocusMemory, target: SideTarget) {
    target.into = { null }
    when (val s = wordsOf(track, read)) {
        LyricsState.None -> Middle("No lyrics for this song.")
        LyricsState.Reading -> Box(modifier = Modifier.fillMaxSize().testTag("lyrics-reading"))
        LyricsState.Failed -> Middle("The lyrics could not be read.")
        is LyricsState.Ready -> if (s.lyrics.lines.isEmpty()) Middle("No lyrics for this song.") else key(track.id) { Lines(s.lyrics, position, player, memory, target) }
    }
}

@Composable
private fun Middle(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(text, color = LocalMusicLook.current.soft, fontSize = TvMusicType.head, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp)) }
}

@Composable
private fun Lines(words: Lyrics, position: State<Long>, player: PlayerHands, memory: FocusMemory, target: SideTarget) {
    val look = LocalMusicLook.current
    val list = rememberLazyListState()
    // (The line, not the place: the place changes twice a second and the line every few.)
    val lit by remember(words) { derivedStateOf { litLine(words, position.value) } }
    var within by remember { mutableStateOf(false) }
    target.into = {
        val seen = list.layoutInfo.visibleItemsInfo.map { it.index }.filter { it < words.lines.size }
        (if (lit in seen) lit else seen.firstOrNull())?.let { "words/$it" }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val middle = if (words.synced) maxHeight / 2 else 20.dp
        val guess = with(LocalDensity.current) { 60.dp.toPx() }.toInt()
        // As the phone's words move (LyricsInPlace): the line sung in the middle of the card, one glide to the next.
        LaunchedEffect(lit, within) {
            if (lit < 0 || within) return@LaunchedEffect
            fun seen() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == lit }
            if (seen() == null) list.scrollToItem(lit, scrollOffset = lineOffset(guess))
            val line = seen() ?: return@LaunchedEffect
            val info = list.layoutInfo
            val by = offMiddle(line.offset, line.size, info.viewportStartOffset, info.viewportEndOffset)
            val ms = lyricsMoveMs(by, info.viewportEndOffset - info.viewportStartOffset)
            if (by != 0) list.animateScrollBy(by.toFloat(), tween(ms, easing = if (ms <= LYRICS_GLIDE_MS) LinearOutSlowInEasing else FastOutSlowInEasing))
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().onFocusChanged { within = it.hasFocus }.fadesWhereItGoesOn(list, 56.dp).testTag("now-lyrics"), contentPadding = PaddingValues(top = middle, bottom = middle)) {
            items(words.lines.size, key = { it }, contentType = { "line" }) { i ->
                val line = words.lines[i]
                val on = i == lit
                TvFocusable(
                    onClick = { if (words.synced) player.seekTo(line.ms) }, focusedBackground = look.accent, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp).focusKey(memory, "words/$i").semantics { selected = on }.focusProperties {
                        left = memory.requester("lyrics")
                        right = FocusRequester.Cancel
                        if (i == 0) up = FocusRequester.Cancel
                        if (i == words.lines.lastIndex) down = FocusRequester.Cancel
                    },
                ) { focused ->
                    Text(
                        line.text.ifEmpty { if (words.synced) "♪" else " " }, textAlign = TextAlign.Center, fontWeight = if (words.synced) FontWeight.Bold else FontWeight.SemiBold,
                        fontSize = if (words.synced) 22.sp else 19.sp, lineHeight = if (words.synced) 29.sp else 27.sp,
                        // (A line too long for one is broken in its middle, not before its last word.)
                        style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading),
                        color = when { focused -> look.onAccent; words.synced -> Color.White.copy(alpha = lineStrength(i, lit)); else -> look.text },
                        modifier = Modifier.fillMaxWidth().padding(vertical = if (words.synced) 8.dp else 2.dp, horizontal = 8.dp),
                    )
                }
            }
            if (words.cut) item(key = "cut") { TvMusicSays("The lyrics go on: only the start is shown.") }
            // Not the song's own: said, with where they are from.
            if (words.source == "online") item(key = "from") { TvMusicSays("Lyrics from lrclib.net") }
        }
    }
}
