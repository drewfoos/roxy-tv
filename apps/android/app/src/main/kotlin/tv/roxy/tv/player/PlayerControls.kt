package tv.roxy.tv.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.roxy.tv.api.MediaSegment
import tv.roxy.tv.ui.components.showsItScrolls
import tv.roxy.tv.ui.components.tapClick
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * Where the playhead is: the one part of the controls that moves by itself, kept apart from
 * [PlayerUiState] so that its ticks (twice a second while playing, at every press of a scrub)
 * reach only what shows it: the times (when their second changes) and the seek bar (drawn
 * again, not composed again). Measured on the TV (0.8.20, controls up): with the position
 * in [PlayerUiState] every tick composed the whole layer again, 5-16 ms of the main thread's
 * 10-26 ms a frame on its 32-bit cores, and drew all of it again.
 */
@androidx.compose.runtime.Immutable
data class PlayerPosition(
    val positionSec: Double = 0.0,
    val bufferedSec: Double = 0.0,
    /** Where a D-pad scrub will seek to (the seek bar previews it), or null. */
    val scrubSec: Double? = null,
)

/** Snapshot of what the controls show; refreshed by the activity a few times a second. Where the playhead is lives in [PlayerPosition]. */
data class PlayerUiState(
    val title: String = "",
    val subtitle: String = "",            // series + SxxEyy, or the year for movies
    val durationSec: Double = 0.0,
    val paused: Boolean = false,
    /** Waiting on the network, a seek or a (re)load while meant to be playing: the spinner. */
    val buffering: Boolean = false,
    val muted: Boolean = false,
    val speed: Double = 1.0,
    val subtitleTracks: List<MpvPlayer.Track> = emptyList(),
    val audioTracks: List<MpvPlayer.Track> = emptyList(),
    val currentSid: Int = 0,
    val currentAid: Int = 0,
    val quality: String = "",             // "1080p HEVC · hardware"
    /** The Quality menu: Original plus the transcode presets this source can use. */
    val qualityOptions: List<QualityOption> = listOf(QualityOption.Original),
    val qualityKey: String = QualityOption.Original.key,
    /** Why only Original is offered (a download plays from the phone), or null. */
    val qualityNote: String? = null,
    /** "Play on another device" can work: false for a download playing with the server out of reach. */
    val castAvailable: Boolean = true,
    val fillScreen: Boolean = false,      // crop to fill (fullscreen button) vs letterbox
    val pipSupported: Boolean = false,
    val hasNext: Boolean = false,
    /** The next-episode card is up: the Skip button yields its corner to it. */
    val nextCardShown: Boolean = false,
    val segments: List<MediaSegment> = emptyList(),
    /** The file's chapters (see [Chapters]); empty when it has none. */
    val chapters: List<ChapterMark> = emptyList(),
    val autoSkip: Boolean = false,
    /** The next episode plays at the end (settings; switched in the player's settings too). */
    val autoplay: Boolean = true,
    /** Seconds the Skip button stays after a segment starts (0 = until it ends). */
    val skipWindowSec: Int = 20,
    /** Where the segment begins whose Skip button was put away (Back on the TV); null for none. */
    val skipPutAway: Double? = null,
    /** Hosted on a page: false = in its 16:9 box, true = filling the screen; null = the player owns the screen. */
    val fullscreen: Boolean? = null,
    /** The age rating card flashed at the start of a title (null = not showing). */
    val advisory: Advisory? = null,
    /** The viewer's sound offset for this output, ms (positive: the sound later), and what it is kept for. */
    val audioDelayMs: Int = 0,
    val audioDelayFor: String = "",
    /** The viewer's offset of the subtitles showing, ms (positive: later), kept for the title and track. */
    val subtitleDelayMs: Int = 0,
) {
    /** The skippable segment the playhead at [positionSec] is inside, if any. */
    fun activeSegment(positionSec: Double): MediaSegment? = segments.firstOrNull { positionSec >= it.startSec && positionSec < it.endSec - 1.0 }

    /** [activeSegment] while the Skip button stands there by itself: a short while after it starts, and not once it was put away. */
    fun offeredSegment(positionSec: Double): MediaSegment? = activeSegment(positionSec)?.takeIf { it.startSec != skipPutAway && (skipWindowSec <= 0 || positionSec < it.startSec + skipWindowSec) }

    /**
     * What the Skip button would skip now. By itself it goes after a while; with the
     * [controls] up it is there for as long as there is something to skip: gone for good, a
     * viewer who looked for it a moment later could only wind through the opening by hand.
     */
    fun skippableSegment(positionSec: Double, controls: Boolean): MediaSegment? = if (controls) activeSegment(positionSec) else offeredSegment(positionSec)
}

/** What the controls ask the activity to do. */
interface PlayerActions {
    fun setQuality(key: String) {}
    fun togglePause()
    fun seekTo(seconds: Double)
    fun seekBy(seconds: Int)
    /** D-pad scrub: move the preview one step (bigger while the key is held), over the video standing still. */
    fun scrub(direction: Int, repeat: Int) { seekBy(direction * 10) }
    /** Seek to the scrubbed position now (OK on the bar); false when not scrubbing. */
    fun commitScrub(): Boolean = false
    /** Left or Right with the controls away: they come up with the remote on the bar. */
    fun showBar() {}
    fun selectSubtitle(id: Int)
    fun selectAudio(id: Int)
    fun setSpeed(speed: Double)
    fun toggleMute()
    fun toggleCaptions()
    fun toggleAutoSkip()
    fun toggleFill()
    fun enterPip()
    fun toggleFullscreen()
    fun next()
    fun back()
    fun cast() {}
    /** The title box's "Go to Details" (TV): the show's (or the film's) page. */
    fun openDetails() {}
    fun toggleAutoplay() {}
    /** The sound [byMs] later (earlier when negative) than the picture, for this sound output (see Offsets). */
    fun stepAudioDelay(byMs: Int) {}
    fun resetAudioDelay() {}
    /** The subtitles [byMs] later (earlier when negative), for this title and track. */
    fun stepSubtitleDelay(byMs: Int) {}
    fun resetSubtitleDelay() {}
}

enum class Sheet { None, Settings, Chapters, Subtitles, Audio, Quality, Speed, AudioSync, SubtitleSync }

/** The list Back goes up to from [sheet]: a timing list to its own list, the others to Settings. */
internal fun sheetAbove(sheet: Sheet): Sheet = when (sheet) {
    Sheet.AudioSync -> Sheet.Audio
    Sheet.SubtitleSync -> Sheet.Subtitles
    else -> Sheet.Settings
}

/**
 * The rows of the sound's timing list: later and earlier by a step (Kodi's 25 ms), and back
 * to 0, each with what it does. The list keeps its rows and its title while the value
 * changes, so a remote's focus stays on the row pressed.
 */
internal fun audioSyncRows(ms: Int): List<MenuRow> = listOf(
    MenuRow("later", "Sound later", "+${Offsets.AUDIO_STEP_MS} ms"),
    MenuRow("earlier", "Sound earlier", "\u2212${Offsets.AUDIO_STEP_MS} ms"),
    MenuRow("reset", "Back to 0", "now ${Offsets.label(ms)}"),
)

/** The rows of the subtitles' timing list: a tenth of a second and a whole one each way, and back to 0. */
internal fun subtitleSyncRows(ms: Int): List<MenuRow> = listOf(
    MenuRow("later", "Subtitles later", "+0.1 s"),
    MenuRow("earlier", "Subtitles earlier", "\u22120.1 s"),
    MenuRow("later1", "Subtitles later", "+1 s"),
    MenuRow("earlier1", "Subtitles earlier", "\u22121 s"),
    MenuRow("reset", "Back to 0", "now ${Offsets.label(ms)}"),
)

/** What a press on a row of [subtitleSyncRows] moves the subtitles by, ms; null for "back to 0". */
internal fun subtitleStep(key: String): Int? = when (key) {
    "later" -> Offsets.SUB_STEP_MS
    "earlier" -> -Offsets.SUB_STEP_MS
    "later1" -> Offsets.SUB_BIG_STEP_MS
    "earlier1" -> -Offsets.SUB_BIG_STEP_MS
    else -> null
}

private val Panel = Color(0xF21C1C22)
/** The seek bar, its thumb and the captions underline: Roxy's blue everywhere now. */
private val Bar = RoxyColors.accent
private val Muted = Color(0xFFB0B4BA)

/**
 * YouTube-style transport layer. Top: back + title. Centre (TV convenience): -10 s,
 * play/pause, +10 s. Bottom: red seek bar with a round thumb and scrubbing preview, then
 * a row with play/pause, next, volume, "elapsed / total" on the left and captions,
 * settings, picture-in-picture, fullscreen on the right. Settings opens a YouTube-style
 * popup above the gear; tapping anywhere else closes it. A "Skip intro/outro" button
 * appears over the video while inside a segment (even with the controls hidden).
 */
@Composable
fun PlayerControls(
    state: PlayerUiState,
    /**
     * Where the playhead is, read only where it shows (see [PlayerPosition]): the session
     * hands its own state's getter, so a tick does not compose this function again.
     */
    position: () -> PlayerPosition,
    visible: Boolean,
    sheet: Sheet,
    onSheet: (Sheet) -> Unit,
    onInteraction: () -> Unit,
    actions: PlayerActions,
    trickplay: TrickplayPreview? = null,
    /** The app is being left with the settings page open (see [SheetHost]): everything of the player's goes. */
    onLeaving: () -> Unit = { onSheet(Sheet.None) },
    /** The video waits (the network, a seek, a load) past the spinner's grace: on the page it turns where Pause is. */
    spinning: Boolean = false,
    /** The remote goes to the seek bar though Skip or the next episode's card is there (see PlayerSession.showBar). */
    onBar: Boolean = false,
    /** A finger looks for a place on the phone's bar: what stands over the bar makes way for the preview. */
    sliding: androidx.compose.runtime.MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    // In the page's 16:9 box everything is scaled down: smaller discs and icons, no clock,
    // tighter popups that stay inside the box.
    val compact = state.fullscreen == false
    val length = lengthOf(state)
    // Where the top bar (back arrow) ends on screen: the upright settings page starts there.
    var barBottom by remember { mutableStateOf<Float?>(null) }
    // Keeps the card's text while it fades out (the state drops it at once).
    val lastAdvisory = remember { mutableStateOf<Advisory?>(null) }
    // Hosted on a page (the phone): Crunchyroll's layout. Back at the top-left; next,
    // settings and fullscreen at the top-right; bare -10 / pause / +10 in the middle;
    // the times over an edge-to-edge seek bar at the bottom and nothing else. The
    // full-screen host (TV, movies) keeps the YouTube layout with its button row.
    val cr = state.fullscreen != null
    // The age rating card (Netflix / Crunchyroll): top-left for a few seconds as a title
    // starts, under the controls' layer so it steps aside while they are up.
    AnimatedVisibility(
        visible = state.advisory != null && !visible, enter = fadeIn(tween(400)), exit = fadeOut(tween(600)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            (state.advisory ?: lastAdvisory.value)?.let { a ->
                lastAdvisory.value = a
                AdvisoryCard(a, compact = compact, modifier = Modifier.align(Alignment.TopStart).padding(start = if (compact) 10.dp else 32.dp, top = if (compact) 10.dp else 28.dp))
            }
        }
    }
    // Skip button lives outside the auto-hidden layer so it is there when you need it. On
    // the TV it stands in the corner, and slides up over the bar's end while the bar is
    // there; it takes focus when it appears so OK skips.
    val tv = !cr && !compact
    val skipFocus = remember { FocusRequester() }
    // The segment under the playhead changes a few times an episode, the playhead twice a
    // second: this composes again only when the segment does.
    val playhead = androidx.compose.runtime.rememberUpdatedState(position)
    val segmentNow by remember(state.segments, state.skipWindowSec, state.skipPutAway, visible) {
        androidx.compose.runtime.derivedStateOf { state.skippableSegment(playhead.value().positionSec, controls = visible) }
    }
    // Whether it stands there by itself, and so has the remote: brought back by the controls it leaves the remote where it is.
    val offered by remember(state.segments, state.skipWindowSec, state.skipPutAway) {
        androidx.compose.runtime.derivedStateOf { state.offeredSegment(playhead.value().positionSec)?.startSec }
    }
    // The chapter under the playhead, the same way: read by what shows it (its name beside the time, the menus).
    val chapterNow = remember(state.chapters) { androidx.compose.runtime.derivedStateOf { Chapters.at(state.chapters, playhead.value().positionSec) } }
    val skipSeg = segmentNow?.takeIf { !state.autoSkip && !state.nextCardShown }
    // The remote looks for a place on the bar: only the bar and its preview are up (YouTube's
    // way on a TV). What is away then is not drawn, but keeps its place and its focus rules.
    val scrubbing by remember { androidx.compose.runtime.derivedStateOf { playhead.value().scrubSec != null } }
    val skipHasRemote = tv && skipSeg != null && offered != null
    // When it appears, when a list over it closes, and when the controls go and leave it standing.
    LaunchedEffect(skipHasRemote, offered, sheet) { if (skipHasRemote && sheet == Sheet.None) { withFrameNanos { }; runCatching { skipFocus.requestFocus() } } }
    LaunchedEffect(visible) { if (!visible && skipHasRemote && sheet == Sheet.None) { withFrameNanos { }; runCatching { skipFocus.requestFocus() } } }
    // Skip going away with the focus on it (pressed, or the intro ended) took the focus with
    // it. Noted here, while composing, before the button is gone; see the effect below.
    val tvSkipUp = tv && skipSeg != null
    val skipFocused = remember { booleanArrayOf(false) }
    val skipLeftFocused = remember { booleanArrayOf(false) }
    if (!tvSkipUp && skipFocused[0]) { skipFocused[0] = false; skipLeftFocused[0] = true }
    // What it said last, for while it fades out.
    val lastSkip = remember { mutableStateOf<MediaSegment?>(null) }
    if (skipSeg != null) lastSkip.value = skipSeg
    val skipAt = if (tv) animateDpAsState(if (visible) TvOverBar else TvCorner, tween(180), label = "skip") else phoneCornerUp(compact, controls = visible)
    AnimatedVisibility(
        visible = skipSeg != null, enter = fadeIn(tween(250)), exit = fadeOut(tween(200)),
        // Over the controls' shade, which is drawn after it (it came out grey, as if behind
        // the bar); under an open menu.
        modifier = Modifier.fillMaxSize().zIndex(if (sheet == Sheet.None) 1f else 0f),
    ) {
        lastSkip.value?.let { seg ->
            // The video goes on after the opening and nothing else: the controls came up
            // over its first seconds with every skip.
            val skip = { actions.seekTo(seg.endSec); if (visible) onInteraction() }
            if (tv) SkipButton(
                seg.label, onClick = skip, large = true, focusRequester = skipFocus, tag = "tv-skip", endOfRow = true, onFocusChange = { skipFocused[0] = it },
                going = skipSeg == null,
                modifier = Modifier.fillMaxSize().awayIf(scrubbing).padding(end = TvCorner).padding(bottom = skipAt.value)
                    // Skip has the remote from the moment it is there: with nothing else up, Left and
                    // Right are the bar's all the same.
                    .onPreviewKeyEvent { ev -> (!visible && (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight)).also { if (it && ev.type == KeyEventType.KeyDown) actions.showBar() } },
            ) else SkipButton(
                seg.label, onClick = skip, compact = compact, tag = "skip", going = skipSeg == null,
                modifier = Modifier.fillMaxSize().awayIf(sliding.value).padding(end = phoneCorner(compact), bottom = skipAt.value),
            )
        }
    }
    // The episode moved on with its chapters listed: an empty list, with nothing on it to press.
    LaunchedEffect(sheet, state.chapters.isEmpty()) { if (sheet == Sheet.Chapters && state.chapters.isEmpty()) onSheet(Sheet.None) }
    if (!visible) return
    // The next episode's card has the TV's screen to itself: under the controls it lay on the
    // bar, and over them the remote belonged to both. A list that is open stays, the card beside
    // it. That the video stands still is said all the same.
    if (tv && state.nextCardShown && sheet == Sheet.None && !scrubbing) {
        if (state.paused) Box(Modifier.fillMaxSize()) { PausedMark(Modifier.align(Alignment.Center)) }
        return
    }
    val playFocus = remember { FocusRequester() }
    // The TV opens on the seek bar (YouTube / Netflix): Left/Right scrub the timeline, Down
    // reaches the buttons. A phone (touch, or a keyboard) starts on play/pause.
    val seekFocus = remember { FocusRequester() }
    LaunchedEffect(visible, sheet) { if (sheet == Sheet.None && !skipHasRemote) runCatching { (if (tv) seekFocus else playFocus).requestFocus() } }
    LaunchedEffect(onBar, scrubbing) { if (tv && (onBar || scrubbing) && sheet == Sheet.None) { withFrameNanos { }; runCatching { seekFocus.requestFocus() } } }
    // The seek bar takes the focus Skip left with (OK did nothing until the controls hid, or
    // acted on whatever the system picked). Not when the next-episode card replaced Skip: the
    // card takes it. Focus that was elsewhere stays where it was.
    LaunchedEffect(tvSkipUp) {
        if (tvSkipUp || !skipLeftFocused[0]) return@LaunchedEffect
        skipLeftFocused[0] = false
        if (sheet == Sheet.None && !state.nextCardShown) { withFrameNanos { }; runCatching { seekFocus.requestFocus() } }
    }
    // And the one Next left with (pressed, with the last episode after it).
    val nextFocused = remember { booleanArrayOf(false) }
    val nextLeftFocused = remember { booleanArrayOf(false) }
    if (!state.hasNext && nextFocused[0]) { nextFocused[0] = false; nextLeftFocused[0] = true }
    LaunchedEffect(state.hasNext) {
        if (state.hasNext || !nextLeftFocused[0]) return@LaunchedEffect
        nextLeftFocused[0] = false
        if (sheet == Sheet.None && !skipHasRemote) { withFrameNanos { }; runCatching { seekFocus.requestFocus() } }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().height(if (compact) 70.dp else if (tv) 190.dp else 140.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(0f to Color(0xB3000000), 1f to Color.Transparent)))
        Box(modifier = Modifier.fillMaxWidth().height(if (compact) 100.dp else if (tv) 260.dp else 200.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0xE6000000))))

        // The TV (Crunchyroll's TV app): the title box at the top-left (focusable: OK opens the
        // show's page), settings and next episode at the top-right, nothing else up there.
        // While its settings panel is open the TV shows the panel alone (Crunchyroll's).
        if (tv && sheet == Sheet.None) TvTopBar(state, onDetails = { onInteraction(); actions.openDetails() }, onSettings = { onSheet(if (sheet == Sheet.None) Sheet.Settings else Sheet.None) }, onNext = { actions.next() }, onNextFocus = { nextFocused[0] = it }, onFocus = onInteraction, modifier = Modifier.align(Alignment.TopStart).awayIf(scrubbing))
        // Title row, with the clock and "Ends at" top-right (local time zone).
        else if (!tv) Row(modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().onGloballyPositioned { c -> c.boundsInWindow().bottom.let { if (it != barBottom) barBottom = it } }.padding(start = if (compact) 8.dp else if (cr) PhoneBarSide else TvBarSide - 8.dp, end = if (compact) 8.dp else if (cr) PhoneBarSide - 8.dp else TvBarSide, top = if (compact) 4.dp else if (cr) 10.dp else 22.dp, bottom = if (compact) 4.dp else if (cr) 10.dp else 20.dp), verticalAlignment = Alignment.CenterVertically) {
            // No arrow in the page's fullscreen: the system back gesture drops to the mini player.
            if (state.fullscreen != true) {
                IconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = actions::back, onFocus = onInteraction, compact = compact, large = tv)
                Spacer(Modifier.width(if (compact) 6.dp else 12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                when {
                    // The mini player carries no title: the page spells it out right under the video.
                    compact -> {}
                    // Crunchyroll's: the series on top, "S1 E3 — Title" under it, readable at arm's length.
                    cr -> {
                        val (series, code) = splitSubtitle(state.subtitle)
                        if (series.isNotEmpty()) Text(series, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(code, state.title.takeIf { it.isNotEmpty() }).joinToString(" — "), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // The TV: the series over "S1 E3 - Title", on at most 60 % of the width so the clock keeps its room.
                    else -> {
                        val (series, code) = splitSubtitle(state.subtitle)
                        if (series.isNotEmpty()) Text(series, color = Muted, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.5f))
                        Text(listOfNotNull(code, state.title.takeIf { it.isNotEmpty() }).joinToString(" \u2014 "), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.5f))
                    }
                }
            }
            if (cr) {
                // Next, Cast (a placeholder until casting exists), settings (everything lives in
                // there: subtitles, audio, speed, skip), fullscreen.
                if (state.hasNext) IconButton(Icons.Filled.SkipNext, "Next episode", onClick = { actions.next() }, onFocus = onInteraction, compact = compact)
                if (state.castAvailable) IconButton(Icons.Filled.Cast, "Play on another device", onClick = { onInteraction(); actions.cast() }, onFocus = onInteraction, compact = compact)
                IconButton(Icons.Filled.Settings, "Settings", onClick = { onSheet(if (sheet == Sheet.None) Sheet.Settings else Sheet.None) }, onFocus = onInteraction, compact = compact)
                if (state.fullscreen == true) IconButton(Icons.Filled.CloseFullscreen, "Exit fullscreen", onClick = { actions.toggleFullscreen() }, onFocus = onInteraction, compact = compact)
                else IconButton(Icons.Filled.OpenInFull, "Fullscreen", onClick = { actions.toggleFullscreen() }, onFocus = onInteraction, compact = compact)
            }
        }

        // Centre transport: the phone page's bare -10 / pause / +10. The TV has none
        // (Crunchyroll's player keeps everything in the bottom row). While a finger slides on
        // the bar they step aside for the preview, which stands where they are.
        if (sheet == Sheet.None && cr) {
            Row(modifier = Modifier.align(Alignment.Center).graphicsLayer { alpha = if (sliding.value) 0f else 1f }.testTag("transport"), horizontalArrangement = Arrangement.spacedBy(if (compact) 36.dp else 48.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.Filled.Replay10, "Back 10 seconds", size = if (compact) 48.dp else 60.dp, iconSize = if (compact) 32.dp else if (cr) 36.dp else 30.dp, disc = !cr, onClick = { actions.seekBy(-10); onInteraction() }, onFocus = onInteraction)
                // While the video waits, the spinner stands where Pause is (YouTube's), never
                // both at once: the two were drawn over each other while a video loaded.
                if (spinning) Box(modifier = Modifier.size(if (compact) 64.dp else 76.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(color = Color.White, strokeWidth = if (compact) 3.dp else 4.dp, modifier = Modifier.size(if (compact) 36.dp else 56.dp).testTag("buffering"))
                }
                else RoundButton(if (state.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (state.paused) "Play" else "Pause", size = if (compact) 64.dp else 76.dp, iconSize = if (compact) 50.dp else if (cr) 56.dp else 42.dp, disc = !cr, onClick = { actions.togglePause(); onInteraction() }, onFocus = onInteraction, focusRequester = playFocus)
                RoundButton(Icons.Filled.Forward10, "Forward 10 seconds", size = if (compact) 48.dp else 60.dp, iconSize = if (compact) 32.dp else if (cr) 36.dp else 30.dp, disc = !cr, onClick = { actions.seekBy(10); onInteraction() }, onFocus = onInteraction)
            }
        }

        // Bottom. On the page: the elapsed and total times, then the seek bar. In full screen it
        // stands in from the sides and well above the phone's bottom edge (YouTube's place for
        // it): at the edge a thumb hardly reaches it, and the system takes a slide there for its
        // own (from one app to another). Elsewhere: seek bar, then the YouTube button row, sharing an inset.
        // The times and the bar are a layer of their own: what a tick changes is drawn again
        // there, and the rest of the controls keeps what it drew.
        if (cr) Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = if (compact) 0.dp else PhoneBarBottom).graphicsLayer()) {
            Row(modifier = Modifier.fillMaxWidth().height(PhoneTimes).padding(horizontal = if (compact) 10.dp else PhoneBarSide), verticalAlignment = Alignment.CenterVertically) {
                ClockText({ position().positionSec }, fontSize = if (compact) 11.sp else 13.sp)
                // YouTube's: the chapter that plays after the time; a press opens the list.
                if (state.chapters.isEmpty()) Spacer(Modifier.weight(1f))
                else ChapterName(state.chapters, chapterNow, fontSize = if (compact) 11.sp else 13.sp, modifier = Modifier.weight(1f), onClick = { onInteraction(); onSheet(Sheet.Chapters) })
                Text(if (length > 0) fmtTime(length) else NO_TIME, color = Color.White, fontSize = if (compact) 11.sp else 13.sp)
            }
            SeekBar(
                state, length, position, trickplay, modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 0.dp else PhoneBarSide - SeekDotBig),
                onSeek = { actions.seekTo(it); onInteraction() }, actions = actions, onFocus = onInteraction, color = RoxyColors.accent,
                height = phoneBarHeight(compact), inset = SeekDotBig, previewWidth = if (compact) 176.dp else 240.dp, previewLift = PhoneTimes, onSliding = { sliding.value = it },
            )
        }
        // The TV: elapsed time, the bar, the time left, and nothing else (Crunchyroll's TV
        // app). Everything else (subtitles, audio, speed, quality, auto-skip) is under the
        // gear. Focus starts on the bar: Left/Right scrub (OK goes there), OK plays and pauses.
        else if (sheet == Sheet.None) {
            if (state.paused && !scrubbing) PausedMark(Modifier.align(Alignment.Center))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = TvCorner, end = TvCorner, bottom = TvBarBottom).graphicsLayer()) {
                ClockText({ position().positionSec }, fontSize = 17.sp)
                SeekBar(state, length, position, trickplay, modifier = Modifier.weight(1f).padding(horizontal = 20.dp), onSeek = { actions.seekTo(it); onInteraction() }, actions = actions, onFocus = onInteraction, focusRequester = seekFocus, large = true)
                if (length > 0) ClockText({ (length - position().positionSec).coerceAtLeast(0.0) }, fontSize = 17.sp)
                else Text(NO_TIME, color = Color.White, fontSize = 17.sp)
            }
        }

        // Settings popup (YouTube-style): anchored bottom-right above the button row; a
        // transparent scrim behind it closes it on tap.
        if (sheet != Sheet.None) {
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSheet(Sheet.None) } })
            // The phone's Back closes the settings, from a list too (the arrow on the page goes
            // up a level). Sideways the page is in the player's window: caught here, before
            // the episode page's "Back leaves full screen".
            if (cr && !compact) androidx.activity.compose.BackHandler { onSheet(Sheet.None) }
            // The small player of a phone held upright: the page covers the whole screen at full
            // size (Crunchyroll's), not squeezed into the video. Sideways: under the title bar.
            SheetHost(
                page = compact,
                top = barBottom, // right under the back arrow, the gap the sideways page has
                modifier = if (cr) Modifier.fillMaxSize().padding(top = PhoneTitleGap) else Modifier.align(Alignment.TopEnd).fillMaxHeight().fillMaxWidth(TvPanelShare),
                onBack = { onSheet(Sheet.None) },
                onLeaving = if (state.paused) null else onLeaving,
            ) {
                CompositionLocalProvider(LocalCompactMenu provides false, LocalTvPanel provides tv, LocalPhonePanel provides cr, LocalCloseSheet provides { onSheet(Sheet.None) }) { when (sheet) {
                    Sheet.Settings -> MenuPopup(
                        title = null,
                        // Audio, Subtitles, Quality, Playback speed, the switches last (Autoplay at the bottom).
                        rows = (if (state.chapters.isEmpty()) emptyList() else listOf(MenuRow("chapters", "Chapters", state.chapters.getOrNull(chapterNow.value)?.name, submenu = true))) + listOf(
                            MenuRow("audio", "Audio", state.audioTracks.firstOrNull { it.id == state.currentAid }?.let { shortTrackName(it) } ?: "—", submenu = true),
                            MenuRow("subtitles", "Subtitles", state.subtitleTracks.firstOrNull { it.id == state.currentSid }?.let { shortTrackName(it) } ?: "Off", submenu = true),
                            MenuRow("quality", "Quality", chosenQuality(state.qualityOptions, state.qualityKey), submenu = true),
                            MenuRow("speed", "Playback speed", if (state.speed == 1.0) "Normal" else "${state.speed}×", submenu = true),
                            MenuRow("autoskip", "Auto-skip intro & outro", if (state.autoSkip) "On" else "Off", checked = state.autoSkip, toggle = true),
                            MenuRow("autoplay", "Autoplay", if (state.autoplay) "On" else "Off", checked = state.autoplay, toggle = true),
                        ),
                        onPick = { key ->
                            when (key) {
                                "chapters" -> onSheet(Sheet.Chapters)
                                "quality" -> onSheet(Sheet.Quality)
                                "speed" -> onSheet(Sheet.Speed)
                                "audio" -> onSheet(Sheet.Audio)
                                "subtitles" -> onSheet(Sheet.Subtitles)
                                "autoskip" -> { actions.toggleAutoSkip(); onInteraction() }
                                "autoplay" -> { actions.toggleAutoplay(); onInteraction() }
                            }
                        },
                        onInteraction = onInteraction,
                    )
                    // Each with where it starts; opens at the one that plays.
                    Sheet.Chapters -> MenuPopup(
                        title = "Chapters",
                        rows = state.chapters.mapIndexed { i, c -> MenuRow(i.toString(), c.name, fmtTime(c.startSec), checked = i == chapterNow.value) },
                        onPick = { key -> state.chapters.getOrNull(key.toInt())?.let { actions.seekTo(it.startSec) }; onSheet(Sheet.None) }, onBack = { onSheet(Sheet.Settings) }, onInteraction = onInteraction,
                    )
                    Sheet.Subtitles -> MenuPopup(
                        title = "Subtitles",
                        // The timing of the subtitles showing, last (only while some show).
                        rows = listOf(MenuRow("0", "Off", checked = state.currentSid == 0)) + state.subtitleTracks.map { t -> MenuRow(t.id.toString(), trackLabel(t), checked = t.id == state.currentSid) } +
                            (if (state.currentSid > 0) listOf(MenuRow("sync", "Subtitle timing", Offsets.label(state.subtitleDelayMs), submenu = true)) else emptyList()),
                        onPick = { if (it == "sync") onSheet(Sheet.SubtitleSync) else { actions.selectSubtitle(it.toInt()); onSheet(Sheet.None) } }, onBack = { onSheet(Sheet.Settings) }, onInteraction = onInteraction,
                    )
                    Sheet.Audio -> MenuPopup(
                        title = "Audio",
                        rows = state.audioTracks.map { t -> MenuRow(t.id.toString(), trackLabel(t), checked = t.id == state.currentAid) } +
                            MenuRow("sync", "Audio sync", Offsets.label(state.audioDelayMs), submenu = true),
                        onPick = { if (it == "sync") onSheet(Sheet.AudioSync) else { actions.selectAudio(it.toInt()); onSheet(Sheet.None) } }, onBack = { onSheet(Sheet.Settings) }, onInteraction = onInteraction,
                    )
                    // Each press moves it and the list stays open, its rows where they are.
                    Sheet.AudioSync -> MenuPopup(
                        title = "Audio sync",
                        rows = audioSyncRows(state.audioDelayMs),
                        footer = "Lips move before the sound is heard: sound earlier. ${state.audioDelayFor}".trim(),
                        onPick = { key ->
                            when (key) {
                                "later" -> actions.stepAudioDelay(Offsets.AUDIO_STEP_MS)
                                "earlier" -> actions.stepAudioDelay(-Offsets.AUDIO_STEP_MS)
                                "reset" -> actions.resetAudioDelay()
                            }
                            onInteraction()
                        },
                        onBack = { onSheet(Sheet.Audio) }, onInteraction = onInteraction,
                    )
                    Sheet.SubtitleSync -> MenuPopup(
                        title = "Subtitle timing",
                        rows = subtitleSyncRows(state.subtitleDelayMs),
                        footer = "Kept on this device for this title and this subtitle track.",
                        onPick = { key -> subtitleStep(key)?.let { actions.stepSubtitleDelay(it) } ?: actions.resetSubtitleDelay(); onInteraction() },
                        onBack = { onSheet(Sheet.Subtitles) }, onInteraction = onInteraction,
                    )
                    Sheet.Quality -> MenuPopup(
                        title = "Quality",
                        rows = state.qualityOptions.map { o -> MenuRow(o.key, o.label, o.rate, checked = o.key == state.qualityKey) },
                        footer = state.qualityNote,
                        onPick = { actions.setQuality(it); onSheet(Sheet.None) }, onBack = { onSheet(Sheet.Settings) }, onInteraction = onInteraction,
                    )
                    Sheet.Speed -> MenuPopup(
                        title = "Playback speed",
                        rows = listOf("0.5" to "0.5×", "0.75" to "0.75×", "1.0" to "Normal", "1.25" to "1.25×", "1.5" to "1.5×", "2.0" to "2×").map { (k, l) -> MenuRow(k, l, checked = state.speed.toString() == k) },
                        onPick = { actions.setSpeed(it.toDouble()); onSheet(Sheet.None) }, onBack = { onSheet(Sheet.Settings) }, onInteraction = onInteraction,
                    )
                    Sheet.None -> {}
                } }
            }
        }
    }
}

/** The TV's word for a video that stands still. */
@Composable
private fun PausedMark(modifier: Modifier) = Box(modifier = modifier.size(40.dp).clip(CircleShape).background(Bar), contentAlignment = Alignment.Center) {
    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp).testTag("tv-paused"))
}

/**
 * The TV's top bar: the title box (the series, "E14 - Title", "Go to Details"; outlined in
 * the accent colour when focused, OK opens the show's page) and, at the right, settings
 * and the next episode.
 */
@Composable
private fun TvTopBar(state: PlayerUiState, onDetails: () -> Unit, onSettings: () -> Unit, onNext: () -> Unit, onNextFocus: (Boolean) -> Unit, onFocus: () -> Unit, modifier: Modifier) {
    Row(modifier = modifier.fillMaxWidth().padding(start = TvBarSide - 16.dp, end = TvBarSide - 16.dp, top = 24.dp), verticalAlignment = Alignment.Top) {
        var focused by remember { mutableStateOf(false) }
        val (series, code) = splitSubtitle(state.subtitle)
        Column(
            modifier = Modifier
                .fillMaxWidth(0.5f)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .focusable()
                .onOkPress { onDetails() }
                .border(BorderStroke(2.dp, if (focused) Bar else Color.Transparent), RoundedCornerShape(4.dp))
                .tapClick(onDetails)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (series.isNotEmpty()) Text(series, color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(code, state.title.takeIf { it.isNotEmpty() }).joinToString(" - "), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Always there (hidden until focused, nobody knew the title box could be selected); brighter when it is.
            Text("Go to Details", color = if (focused) Color.White else Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.weight(1f))
        IconButton(Icons.Filled.Settings, "Settings", onClick = onSettings, onFocus = onFocus, large = true)
        if (state.hasNext) IconButton(Icons.Filled.SkipNext, "Next episode", onClick = onNext, onFocus = onFocus, large = true, onFocusChange = onNextFocus)
    }
}

/** "KONOSUBA ...  S01E01" -> ("KONOSUBA ...", "S1 E1"), a special's as "Special 1"; a movie's year stays as the series line. */
internal fun splitSubtitle(sub: String): Pair<String, String?> {
    val m = Regex("""(?:^|\s)(?:S(\d+))?E(\d+)\s*$""").find(sub) ?: return sub to null
    val (season, n) = m.groupValues[1].toIntOrNull() to m.groupValues[2].toInt()
    return sub.substring(0, m.range.first).trim() to when (season) { null -> "E$n"; 0 -> "Special $n"; else -> "S$season E$n" }
}

/** True inside the page's 16:9 box: the popups shrink to fit it. */
private val LocalCompactMenu = compositionLocalOf { false }
/** The TV: menus are a full-height panel down the right side (Crunchyroll's TV app). */
private val LocalTvPanel = compositionLocalOf { false }
/** The phone: menus are a page over the player (Crunchyroll's phone app). */
/**
 * Where the settings go: a window of their own over the whole screen ([page]: the upright
 * phone's small player; system Back closes them), or
 * a box in the player.
 */
@Composable
private fun SheetHost(page: Boolean, top: Float?, modifier: Modifier, onBack: () -> Unit, onLeaving: (() -> Unit)? = null, content: @Composable () -> Unit) {
    if (page) androidx.compose.ui.window.Dialog(onDismissRequest = onBack, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // The video and the title above the page stay as they are: not dimmed.
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(view) { (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setDimAmount(0f) }
        // The Home gesture with the settings open and a video playing: the app is about to
        // shrink into the PiP window, and this window, lying over the video, would be what
        // shrinks. Its losing the focus (after having had it) is the first sign there is;
        // the page's own window gets none, having lost the focus to this one.
        if (onLeaving != null) {
            val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            var hadFocus by remember { mutableStateOf(false) }
            val leave = androidx.compose.runtime.rememberUpdatedState(onLeaving)
            LaunchedEffect(focused) { if (focused) hadFocus = true else if (hadFocus) leave.value() }
        }
        Column(Modifier.fillMaxSize()) {
            if (top != null) {
                // Above the page: the player's top bar as it is; a tap there closes the settings.
                Box(Modifier.fillMaxWidth().height(with(androidx.compose.ui.platform.LocalDensity.current) { top.toDp() }).pointerInput(Unit) { detectTapGestures { onBack() } })
                Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBars)) { content() }
            } else Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)) { content() }
        }
    } else Box(modifier) { content() }
}

/** The phone's settings page starts this far down: the player's top bar (series, episode title) stays in view above it. */
internal val PhoneTitleGap = 64.dp
private val LocalPhonePanel = compositionLocalOf { false }
/** Closes the menu (the phone page's back arrow at its top level). */
private val LocalCloseSheet = compositionLocalOf<() -> Unit> { {} }

/** Netflix/YouTube-style "Skip intro" pill, bottom-right over the video. */
@Composable
private fun SkipButton(label: String, onClick: () -> Unit, modifier: Modifier, compact: Boolean = false, large: Boolean = false, align: Alignment = Alignment.BottomEnd, focusRequester: FocusRequester? = null, tag: String? = null, endOfRow: Boolean = false, onFocusChange: (Boolean) -> Unit = {},
    /** It fades out: a press on it is not one any more. */
    going: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val press = { if (!going) onClick() }
    Box(modifier = modifier, contentAlignment = align) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                // Nothing is to its right: without this, Right found the top bar's Next episode
                // icon far above it, and OK there ended the episode.
                .then(if (endOfRow) Modifier.focusProperties { right = FocusRequester.Cancel; canFocus = !going } else Modifier)
                .onFocusChanged { focused = it.isFocused; onFocusChange(it.isFocused) }
                .focusable()
                .onOkPress { press() }
                .clip(RoundedCornerShape(4.dp))
                .background(if (focused) Color.White else Color(0xE6202020))
                .border(BorderStroke(1.dp, Color(0x99FFFFFF)), RoundedCornerShape(4.dp))
                .tapClick(press)
                .padding(horizontal = if (compact) 12.dp else if (large) 20.dp else 18.dp, vertical = if (compact) 6.dp else if (large) 9.dp else 12.dp),
        ) {
            Text(label, color = if (focused) Color.Black else Color.White, fontSize = if (compact) 12.sp else if (large) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Filled.SkipNext, contentDescription = null, tint = if (focused) Color.Black else Color.White, modifier = Modifier.padding(start = 4.dp).size(if (compact) 16.dp else if (large) 24.dp else 20.dp))
        }
    }
}

/** Where a time stands that is not known yet. */
internal const val NO_TIME = "-:--"

/**
 * How long the video is, in seconds; 0 while that is not known. The player has none for a
 * moment at every reload and reconnect: the last one known of the same video stands then
 * (the bar's dot went to its end, and the time left said 0:00).
 */
@Composable
private fun lengthOf(state: PlayerUiState): Double {
    val known = remember(state.title, state.subtitle) { doubleArrayOf(0.0) }
    if (state.durationSec > 0) known[0] = state.durationSec
    return known[0]
}

/**
 * Seek bar drawn by hand (Material's slider insets the track for its thumb, which left
 * an un-red gap at the start and a bar narrower than the button row). YouTube red,
 * round thumb that grows on focus/drag, buffered range in lighter grey.
 *
 * A finger works it as on YouTube: put on the bar, anywhere, it changes nothing (a tap that
 * was not meant took the video somewhere else); slid, it takes the dot along from where the
 * video is, as far as the finger goes and never to where the finger is. The trickplay tile
 * shows the place meanwhile, letting go seeks there, and slid back to where it began it
 * leaves the video as it was. Left/Right scrub: the
 * thumb and the tile move at once, the step grows while the key is held, and OK goes
 * there (see PlayerSession.scrub; OK on a resting bar is play/pause).
 * [length]: see [lengthOf]; with none known a finger on the bar asks for nothing.
 */
@Composable
private fun SeekBar(state: PlayerUiState, length: Double, position: () -> PlayerPosition, trickplay: TrickplayPreview?, modifier: Modifier, onSeek: (Double) -> Unit, actions: PlayerActions, onFocus: () -> Unit, color: Color = Bar, focusRequester: FocusRequester? = null,
    /** How tall the part of the screen is that a finger can take the bar by (the bar is drawn in its middle). */
    height: androidx.compose.ui.unit.Dp = 32.dp,
    /** How far in the track begins and ends: a dot's radius where the bar runs to the screen's edges, so that the dot is whole there. */
    inset: androidx.compose.ui.unit.Dp = 0.dp,
    previewWidth: androidx.compose.ui.unit.Dp = 240.dp,
    /** How far above the bar the preview stands: over the times, on the phone. */
    previewLift: androidx.compose.ui.unit.Dp = 0.dp,
    /** A finger began to slide, or let go. */
    onSliding: (Boolean) -> Unit = {},
    /** Read from a couch: the preview's words are larger. */
    large: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val dur = length.takeIf { it > 0 } ?: 1.0
    // A finger on the bar outlives a change of the length under it (a lower quality, a
    // reconnect): its gesture is not begun again for one, or its end is never heard and the
    // bar stands where the finger was, holding the controls up. It does not outlive the
    // video: what it let go of was a place in the last one.
    val lengthNow = androidx.compose.runtime.rememberUpdatedState(length)
    val video = state.title to state.subtitle
    var dragFraction by remember(video) { mutableStateOf<Float?>(null) }
    val dragging = dragFraction != null
    // A finger on the bar, slid or not: the dot answers it, and the controls stay while it is there.
    var held by remember(video) { mutableStateOf(false) }
    LaunchedEffect(held) { while (held) { onFocus(); kotlinx.coroutines.delay(1500) } }
    val said = androidx.compose.runtime.rememberUpdatedState(onSliding)
    LaunchedEffect(dragging) { said.value(dragging) }
    // (The bar can go from under the finger: the picture docked, a panel over it.)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { said.value(false) } }

    // The playhead is read where the bar is drawn (a tick draws it again, composes nothing);
    // a scrub's place is read here, for the preview's picture and time.
    val playhead = androidx.compose.runtime.rememberUpdatedState(position)
    val scrubSec by remember { androidx.compose.runtime.derivedStateOf { playhead.value().scrubSec } }
    val previewSec: Double? = dragFraction?.let { it * dur } ?: scrubSec
    val big = focused || held

    BoxWithConstraints(modifier = modifier.height(height)) {
        val barWidth = maxWidth
        // Preview bubble: measured unconstrained and reported as 0x0 so it floats above the bar.
        if (previewSec != null) {
            val m = trickplay?.manifest
            val previewW = previewWidth
            val previewH = if (m != null && m.width > 0) previewW * m.height / m.width else previewW * 9 / 16
            val x = (inset + (barWidth - inset * 2) * (previewSec / dur).toFloat().coerceIn(0f, 1f) - previewW / 2).coerceIn(0.dp, (barWidth - previewW).coerceAtLeast(0.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.layout { measurable, _ ->
                    val p = measurable.measure(Constraints())
                    layout(0, 0) { p.placeRelative(x.roundToPx(), -(p.height + (6.dp + previewLift).roundToPx())) }
                }.width(previewW).testTag("seek-preview"),
            ) {
                if (trickplay != null) {
                    Box(modifier = Modifier.size(previewW, previewH).clip(RoundedCornerShape(6.dp)).background(Color(0xFF202026)).border(BorderStroke(2.dp, Color.White), RoundedCornerShape(6.dp))) {
                        TrickplayTile(trickplay, previewSec, modifier = Modifier.fillMaxSize())
                    }
                }
                state.chapters.getOrNull(Chapters.at(state.chapters, previewSec))?.let { c ->
                    Text(c.name, color = Color.White, fontSize = if (large) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, style = OverPicture, modifier = Modifier.padding(top = 6.dp))
                }
                Text(fmtTime(previewSec), color = Color.White, fontSize = if (large) 20.sp else 15.sp, fontWeight = FontWeight.SemiBold, style = OverPicture, modifier = Modifier.padding(top = 4.dp).testTag("seek-time"))
            }
        }
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .focusable()
                // A drag from the screen's edge is the seek bar's, not Android's Back.
                .systemGestureExclusion()
                .testTag("seek-bar")
                .onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            actions.scrub(if (ev.key == Key.DirectionLeft) -1 else 1, ev.nativeKeyEvent.repeatCount)
                            onFocus()
                            true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            if (ev.nativeKeyEvent.repeatCount == 0) {
                                if (actions.commitScrub()) return@onKeyEvent true // (and the controls with it)
                                actions.togglePause()
                            }
                            onFocus()
                            true
                        }
                        // Nothing else is up while a place is looked for.
                        Key.DirectionUp, Key.DirectionDown -> playhead.value().scrubSec != null
                        else -> false
                    }
                }
                .pointerInput(video, inset) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var from = 0f
                        fun slide(by: Float) {
                            if (lengthNow.value <= 0) return
                            val now = dragFraction ?: playhead.value().let { ((it.scrubSec ?: it.positionSec) / lengthNow.value).toFloat().coerceIn(0f, 1f) }.also { from = it }
                            dragFraction = slidTo(now, by, size.width.toFloat(), inset.toPx())
                        }
                        held = true
                        try {
                            // Sideways only, by how it begins: up or down it is the page's (the
                            // player put away), or nobody's, however it goes on.
                            var upright = false
                            val first = awaitTouchSlopOrCancellation(down.id) { change, over ->
                                if (upright || kotlin.math.abs(over.y) > kotlin.math.abs(over.x)) upright = true
                                else { change.consume(); slide(over.x) }
                            } ?: return@awaitEachGesture
                            val letGo = horizontalDrag(first.id) { change -> slide(change.positionChange().x); change.consume() }
                            val to = dragFraction
                            val all = lengthNow.value
                            if (letGo && to != null && all > 0 && kotlin.math.abs(to - from) * all >= SLID_NOWHERE_S) onSeek(to * all)
                        } finally {
                            dragFraction = null
                            held = false
                        }
                    }
                },
        ) {
            val at = playhead.value()
            val shownFraction = dragFraction ?: ((at.scrubSec ?: at.positionSec) / dur).toFloat().coerceIn(0f, 1f)
            val bufferedFraction = (at.bufferedSec / dur).toFloat().coerceIn(0f, 1f)
            val trackH = (if (big) 5.dp else 3.dp).toPx()
            val y = size.height / 2
            val r = CornerRadius(trackH / 2)
            val x0 = inset.toPx()
            val w = (size.width - 2 * x0).coerceAtLeast(1f)
            drawRoundRect(Color(0x66FFFFFF), topLeft = Offset(x0, y - trackH / 2), size = Size(w, trackH), cornerRadius = r)
            if (length <= 0) return@Canvas // no length: no place on it either
            drawRoundRect(Color(0x99FFFFFF), topLeft = Offset(x0, y - trackH / 2), size = Size(w * bufferedFraction, trackH), cornerRadius = r)
            drawRoundRect(color, topLeft = Offset(x0, y - trackH / 2), size = Size(w * shownFraction, trackH), cornerRadius = r)
            // Segment markers (intro/outro) as slightly brighter ticks on the track.
            for (seg in state.segments) {
                val sx = x0 + (seg.startSec / dur).toFloat().coerceIn(0f, 1f) * w
                val ex = x0 + (seg.endSec / dur).toFloat().coerceIn(0f, 1f) * w
                drawRoundRect(Color(0x55FFFFFF), topLeft = Offset(sx, y - trackH / 2), size = Size((ex - sx).coerceAtLeast(2f), trackH), cornerRadius = r)
            }
            // Where a chapter begins: a gap in the bar (the first one, at 0, is the bar's own beginning).
            for (c in state.chapters) if (c.startSec > 0) {
                val gap = 2.dp.toPx()
                drawRect(Color(0xBF000000), topLeft = Offset(x0 + (c.startSec / dur).toFloat().coerceIn(0f, 1f) * w - gap / 2, y - trackH / 2), size = Size(gap, trackH))
            }
            drawCircle(color, radius = (if (big) SeekDotBig else SeekDot).toPx(), center = Offset(seekDotX(shownFraction, size.width, x0), y))
        }
    }
}

/** The seek bar's dot: its radius at rest, and while a finger or the focus is on the bar. */
private val SeekDot = 6.dp
internal val SeekDotBig = 9.dp

/** The phone's bar in full screen: how far in from the sides it begins and ends (the title above it too), and how far up its grip begins. */
internal val PhoneBarSide = 32.dp
internal val PhoneBarBottom = 24.dp

/** The line of times over the phone's bar. */
private val PhoneTimes = 26.dp

/** How tall the phone's bar is to a finger. In the page's small player there is less room for it. */
private fun phoneBarHeight(compact: Boolean) = if (compact) 32.dp else 48.dp

/** How far up Skip and the next episode's card stand on the phone while its bar is there: just clear of the bar and the times. */
internal fun phoneBarClear(compact: Boolean) = phoneBarHeight(compact) + PhoneTimes + (if (compact) 4.dp else PhoneBarBottom + 6.dp)

/**
 * Without the bar they stand in the corner, this far from the picture's side and foot, as on
 * the TV ([TvCorner]). They stood over the bar's place whether it was there or not, which left
 * them a quarter of the way up the picture over nothing.
 */
internal fun phoneCorner(compact: Boolean) = if (compact) 10.dp else PhoneBarSide

/** How far up they stand now: in the corner, or over the bar while the [controls] are there, going from one to the other with them. */
@Composable
internal fun phoneCornerUp(compact: Boolean, controls: Boolean): androidx.compose.runtime.State<Dp> = animateDpAsState(if (controls) phoneBarClear(compact) else phoneCorner(compact), tween(180), label = "corner")

/** A finger that comes back to within this of where it began has changed its mind. */
private const val SLID_NOWHERE_S = 1.0

/** Where a finger that slides [by] pixels takes the dot of a bar [width] wide from [fraction], its track [inset] in at each end. */
internal fun slidTo(fraction: Float, by: Float, width: Float, inset: Float): Float =
    (fraction + by / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)

/** Where the dot of a bar [width] wide stands at [fraction], its track [inset] in at each end. */
internal fun seekDotX(fraction: Float, width: Float, inset: Float): Float =
    inset + fraction.coerceIn(0f, 1f) * (width - 2 * inset).coerceAtLeast(1f)

/** How long a preview shows the last place's picture while the next one's is fetched. */
private const val TILE_STANDS_MS = 1_000L

/**
 * Draws the trickplay tile for [positionSec]: the tile's own picture, cut from its sheet off
 * the main thread (see [TrickplayPreview.tile]). The tile shown stays until the next one is
 * cut, so a scrub never flashes an empty box; for [TILE_STANDS_MS] at most, then the box is
 * empty: on a slow line the picture of one place stood under the time of another.
 */
@Composable
private fun TrickplayTile(trickplay: TrickplayPreview, positionSec: Double, modifier: Modifier) {
    val tile = trickplay.manifest.tileIndex(positionSec)
    val ready = trickplay.cachedTile(tile)
    var last by remember(trickplay) { mutableStateOf<Pair<Int, ImageBitmap>?>(null) }
    LaunchedEffect(trickplay, tile) { (ready ?: trickplay.tile(tile))?.let { last = tile to it } }
    // (Counted from when the picture is another place's, however the finger goes on.)
    val another = ready == null && last.let { it != null && it.first != tile }
    LaunchedEffect(another) { if (another) { kotlinx.coroutines.delay(TILE_STANDS_MS); last = null } }
    val img = ready ?: last?.second ?: return
    Canvas(modifier = modifier) {
        drawImage(image = img, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

/**
 * A time that follows the playhead ([seconds] reads it): composed again only when the second
 * it shows changes, not at every tick.
 */
@Composable
private fun ClockText(seconds: () -> Double, fontSize: androidx.compose.ui.unit.TextUnit) {
    val read = androidx.compose.runtime.rememberUpdatedState(seconds)
    val text by remember { androidx.compose.runtime.derivedStateOf { fmtTime(read.value()) } }
    Text(text, color = Color.White, fontSize = fontSize)
}

/** The name of the chapter that plays ([now], its index), after the time on the phone: composed again only when the chapter changes. */
@Composable
private fun ChapterName(chapters: List<ChapterMark>, now: androidx.compose.runtime.State<Int>, fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier = modifier) {
        val chapter = chapters.getOrNull(now.value) ?: return@Box
        Text(
            "\u00b7  ${chapter.name}", color = Color.White, fontSize = fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("chapter-name").tapClick(onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** Flat icon button for the bottom row: white icon, white focus ring, optional red underline. */
@Composable
private fun IconButton(icon: ImageVector, label: String, onClick: () -> Unit, onFocus: () -> Unit, underline: Boolean = false, compact: Boolean = false, tint: Color = Color.White, focusRequester: FocusRequester? = null, large: Boolean = false, onFocusChange: (Boolean) -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(if (compact) 42.dp else if (large) 60.dp else 44.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; onFocusChange(it.isFocused); if (it.isFocused) onFocus() }
            .focusable()
            .onOkPress { onClick() }
            .clip(CircleShape)
            .background(if (focused) Color(0x33FFFFFF) else Color.Transparent)
            .tapClick(onClick),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(if (compact) 28.dp else if (large) 36.dp else 26.dp))
            Box(modifier = Modifier.padding(top = 2.dp).width(if (compact) 14.dp else if (large) 24.dp else 18.dp).height(2.dp).background(if (underline) Bar else Color.Transparent))
        }
    }
}

/** Words with no ground of their own, readable over any picture. */
private val OverPicture = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(0f, 1f), blurRadius = 8f))

/** Not drawn while [away], its place kept. */
internal fun Modifier.awayIf(away: Boolean): Modifier = if (away) graphicsLayer { alpha = 0f } else this

/** The TV player's side inset: everything on it begins and ends here, the bar, the title, Skip and the next episode's card. */
private val TvBarSide = 48.dp
/** The TV's bar sits low: 108 dp up, it pushed Skip a third of the way up the picture. */
private val TvBarBottom = 52.dp
/**
 * Skip and the next episode's card stand in the corner, this far from the screen's side and
 * foot. They had one place just above the bar whether the bar was there or not, which left
 * them floating in the picture over nothing for all but a few seconds.
 */
internal val TvCorner = 48.dp
/** Skip while the bar is there: just above its end. */
internal val TvOverBar = 96.dp
/** How much of the screen's width the TV's lists take, at its right. */
internal const val TvPanelShare = 0.375f

/** Big round centre button. */
@Composable
private fun RoundButton(icon: ImageVector, label: String, size: Dp, iconSize: Dp = 30.dp, disc: Boolean = true, onClick: () -> Unit, onFocus: () -> Unit, focusRequester: FocusRequester? = null) {
    var focused by remember { mutableStateOf(false) }
    // Only a remote/keyboard shows focus; on a phone the three discs look identical.
    val showFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .focusable()
            .onOkPress { onClick() }
            .clip(CircleShape)
            // Plain translucent dark discs like YouTube's, no outline; a remote's focus adds a white ring.
            .background(if (showFocus) Color(0x55FFFFFF) else if (disc) Color(0x59000000) else Color.Transparent)
            .then(if (showFocus) Modifier.border(BorderStroke(2.dp, Color.White), CircleShape) else Modifier)
            .tapClick(onClick),
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(iconSize))
    }
}

internal data class MenuRow(val key: String, val label: String, val value: String? = null, val submenu: Boolean = false, val checked: Boolean = false, val toggle: Boolean = false)

/**
 * The row a menu opens on: the choice in force (the ticked track, quality or speed), so a
 * list opens where the viewer is. A switch that is on is not such a choice, nor is a row
 * that leads to another list: Settings opens on its first row, not on Autoplay because
 * Autoplay happens to be on.
 */
internal fun menuFocusKey(rows: List<MenuRow>): String? =
    (rows.firstOrNull { it.checked && !it.submenu && !it.toggle } ?: rows.firstOrNull())?.key

/**
 * YouTube's settings popup: a compact dark panel, rows of "Label · value ›" for
 * submenus, or "✓ Label" for choices. Submenus get a back row at the top.
 */
@Composable
private fun MenuPopup(title: String?, rows: List<MenuRow>, onPick: (String) -> Unit, onInteraction: () -> Unit, onBack: (() -> Unit)? = null, footer: String? = null) {
    if (LocalTvPanel.current) { TvMenuPanel(title ?: "Settings", rows, onPick, onInteraction, footer); return }
    if (LocalPhonePanel.current) { PhoneMenuPanel(title ?: "Playback Settings", rows, onPick, onInteraction, onBack ?: LocalCloseSheet.current, footer); return }
    val first = remember { FocusRequester() }
    LaunchedEffect(title, rows.size) { runCatching { first.requestFocus() } }
    val focusKey = menuFocusKey(rows)
    val compact = LocalCompactMenu.current
    Column(
        modifier = Modifier
            .widthIn(min = if (compact) 180.dp else 260.dp, max = if (compact) 250.dp else 360.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Panel)
            .pointerInput(Unit) { detectTapGestures { } } // swallow taps so the scrim does not close it
            .padding(vertical = if (compact) 4.dp else 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        if (title != null) {
            MenuRowView(MenuRow("back", title), isBack = true, focusRequester = null, onClick = { onBack?.invoke() }, onInteraction = onInteraction)
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(1.dp).background(Color(0x33FFFFFF)))
        }
        rows.forEach { row ->
            MenuRowView(row, isBack = false, focusRequester = if (row.key == focusKey) first else null, onClick = { onPick(row.key) }, onInteraction = onInteraction)
        }
        if (footer != null && !compact) Text(footer, color = Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 320.dp))
    }
}

/**
 * The phone's menu (Crunchyroll's phone app): a black page over the player, a back arrow and
 * the title at the top, then rows with the setting at the left and, at the right, its value
 * and a chevron, a switch for on/off settings, or a tick on the choice in a list. The arrow
 * goes up a level (a list back to the settings) or closes them.
 */
@Composable
private fun PhoneMenuPanel(title: String, rows: List<MenuRow>, onPick: (String) -> Unit, onInteraction: () -> Unit, onBack: () -> Unit, footer: String?) {
    val compact = LocalCompactMenu.current
    // Upright there is room: Crunchyroll's taller rows. Sideways they shrink to fit under the title bar.
    val tall = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 600
    val rowHeight = when { compact -> 40.dp; tall -> 56.dp; rows.size == 7 -> 42.dp; else -> 46.dp }
    // A long list opens where the viewer is (the chapter that plays, the track in use), two
    // rows above it in view; the remote's panel gets there by its focus.
    val opensAt = with(androidx.compose.ui.platform.LocalDensity.current) { (rowHeight * (rows.indexOfFirst { it.key == menuFocusKey(rows) } - 2).coerceAtLeast(0)).roundToPx() }
    val scroll = rememberScrollState(opensAt)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { } } // taps here are the panel's, not the scrim's
            .showsItScrolls(scroll, Color.Black)
            .verticalScroll(scroll)
            .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 4.dp),
    ) {
        // Header and rows sized so the six settings (seven with Chapters) fit under the title
        // bar on a phone held sideways (~410 dp tall), Autoplay last and in view without scrolling.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(if (compact) 36.dp else 40.dp).clip(CircleShape).tapClick { onInteraction(); onBack() }, contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(if (compact) 20.dp else 26.dp))
            }
            Text(title, color = Color.White, fontSize = if (compact) 16.sp else 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = if (compact) 10.dp else 20.dp))
        }
        rows.forEach { row ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().height(rowHeight).tapClick { onInteraction(); onPick(row.key) },
            ) {
                Text(row.label, color = Color.White, fontSize = if (compact) 14.sp else 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                when {
                    row.toggle -> androidx.compose.material3.Switch(
                        checked = row.checked, onCheckedChange = { onInteraction(); onPick(row.key) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Bar, uncheckedThumbColor = Color(0xFFE0E0E0), uncheckedTrackColor = Color(0xFF3A3A3E), uncheckedBorderColor = Color.Transparent),
                        modifier = Modifier.scale(if (compact) 0.75f else 0.9f),
                    )
                    row.submenu -> {
                        if (row.value != null) Text(row.value, color = Color(0xFFD8D8D8), fontSize = if (compact) 13.sp else 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Color(0xFFD8D8D8), modifier = Modifier.padding(start = 8.dp).size(if (compact) 20.dp else 26.dp))
                    }
                    else -> {
                        if (row.checked) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = Bar, modifier = Modifier.size(if (compact) 20.dp else 24.dp))
                        if (row.value != null) Text(row.value, color = Color(0xFFD8D8D8), fontSize = if (compact) 13.sp else 15.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
        if (footer != null) Text(footer, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

/**
 * The TV's menu: a full-height panel down the right third, its title at the top, then rows
 * with the setting at the left and its value at the right (or a tick on the choice), the
 * focused row filled with the accent colour, dark text on it. Back goes up a level
 * (PlayerActivity).
 */
@Composable
private fun TvMenuPanel(title: String, rows: List<MenuRow>, onPick: (String) -> Unit, onInteraction: () -> Unit, footer: String?) {
    val first = remember { FocusRequester() }
    LaunchedEffect(title, rows.size) { runCatching { first.requestFocus() } }
    val focusKey = menuFocusKey(rows)
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(Color(0xFF17181C))
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 32.dp, end = 32.dp, top = 36.dp, bottom = 24.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, bottom = 32.dp))
        rows.forEach { row ->
            var focused by remember { mutableStateOf(false) }
            val ink = if (focused) Color(0xFF0B0B0D) else Color.White
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .then(if (row.key == focusKey) Modifier.focusRequester(first) else Modifier)
                    .onFocusChanged { focused = it.isFocused; if (it.isFocused) onInteraction() }
                    .focusable()
                    .onOkPress { onPick(row.key) }
                    .background(if (focused) Bar else Color.Transparent)
                    .tapClick { onPick(row.key) }
                    .padding(horizontal = 16.dp),
            ) {
                Text(row.label, color = ink, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                // A choice with a value of its own (a chapter and its start) has both.
                if (row.value != null && row.checked && !row.submenu && !row.toggle) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = ink, modifier = Modifier.padding(start = 12.dp).size(20.dp))
                when {
                    row.value != null -> Text(row.value, color = if (focused) ink else Muted, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp).widthIn(max = 190.dp))
                    row.checked -> Icon(Icons.Filled.Check, contentDescription = "Selected", tint = ink, modifier = Modifier.padding(start = 12.dp).size(20.dp))
                }
            }
        }
        if (footer != null) Text(footer, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, top = 16.dp))
    }
}

@Composable
private fun MenuRowView(row: MenuRow, isBack: Boolean, focusRequester: FocusRequester?, onClick: () -> Unit, onInteraction: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val compact = LocalCompactMenu.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onInteraction() }
            .focusable()
            .onOkPress { onClick() }
            .background(if (focused) Color(0x33FFFFFF) else Color.Transparent)
            .tapClick(onClick)
            .padding(horizontal = if (compact) 10.dp else 16.dp, vertical = if (compact) 6.dp else 11.dp),
    ) {
        val glyph = if (compact) 16.dp else 20.dp
        when {
            isBack -> Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(glyph))
            row.submenu -> Spacer(Modifier.width(glyph))
            else -> Icon(Icons.Filled.Check, contentDescription = null, tint = if (row.checked) Color.White else Color.Transparent, modifier = Modifier.size(glyph))
        }
        Spacer(Modifier.width(if (compact) 8.dp else 14.dp))
        Text(row.label, color = Color.White, fontSize = if (compact) 12.sp else 14.sp, fontWeight = if (isBack) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
        if (row.value != null) {
            Spacer(Modifier.width(if (compact) 10.dp else 18.dp))
            Text(row.value, color = Muted, fontSize = if (compact) 11.sp else 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) // the label always shows whole; the value gives way
        }
        if (row.submenu) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
    }
}

private fun trackLabel(t: MpvPlayer.Track): String =
    listOf(langName(t.lang), trackTitle(t), t.codec.uppercase()).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Track ${t.id}" }

/** A track's title as the menus show it: a subtitle track for the hard of hearing says so. */
private fun trackTitle(t: MpvPlayer.Track): String = if (t.type == "sub") MpvTracks.hearingTitle(t.title, t.isHearingImpaired) else t.title

/** Language first ("English"), then a short title hint when several tracks share it. */
private fun shortTrackName(t: MpvPlayer.Track): String {
    val lang = langName(t.lang)
    val title = trackTitle(t)
    return when {
        lang.isNotEmpty() && title.isNotEmpty() -> "$lang · ${title.take(18)}"
        lang.isNotEmpty() -> lang
        title.isNotEmpty() -> title.take(24)
        else -> "Track ${t.id}"
    }
}

fun langName(code: String): String = when (code.lowercase()) {
    "eng", "en" -> "English"
    "jpn", "ja" -> "Japanese"
    "spa", "es" -> "Spanish"
    "por", "pt" -> "Portuguese"
    "fra", "fre", "fr" -> "French"
    "deu", "ger", "de" -> "German"
    "ita", "it" -> "Italian"
    "rus", "ru" -> "Russian"
    "zho", "chi", "zh" -> "Chinese"
    "kor", "ko" -> "Korean"
    "ara", "ar" -> "Arabic"
    "" -> ""
    else -> code
}

fun fmtTime(d: Double): String {
    val s = d.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** What the rating card says: "14+" and the content descriptors ("Sexual Content, Violence"). */
data class Advisory(val rating: String, val descriptors: List<String>)

/**
 * The card itself: a short brand-blue bar at the left, the rating large, the descriptors
 * under it. Smaller in the page's 16:9 box.
 */
@Composable
private fun AdvisoryCard(a: Advisory, compact: Boolean, modifier: Modifier = Modifier) {
    Row(modifier = modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.width(if (compact) 3.dp else 4.dp).fillMaxHeight().background(RoxyColors.accent))
        Column(modifier = Modifier.padding(start = if (compact) 8.dp else 12.dp)) {
            Text(
                a.rating, color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (compact) 15.sp else 22.sp,
                style = TextStyle(shadow = Shadow(Color(0xCC000000), blurRadius = 6f)),
            )
            if (a.descriptors.isNotEmpty()) Text(
                a.descriptors.joinToString(", "), color = Color.White.copy(alpha = 0.9f), fontSize = if (compact) 11.sp else 14.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = if (compact) 220.dp else 420.dp),
                style = TextStyle(shadow = Shadow(Color(0xCC000000), blurRadius = 6f)),
            )
        }
    }
}
