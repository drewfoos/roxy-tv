package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import tv.roxy.tv.api.Lyrics
import androidx.compose.runtime.saveable.rememberSaveable
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animate
import kotlinx.coroutines.Job
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.phone.PhonePad

/**
 * Only one playback bar is ever on screen: the music's bar gives way while a video's
 * player is there (open over the app, or docked as its small picture).
 */
fun musicBarShown(music: NowPlaying, videoOpen: Boolean): Boolean = music.active && !videoOpen

/**
 * What the music's bar lies on: the page of the side it is on. The strip around its panel is
 * painted in it and the panel's colour laid over it, so the panel floats over the page as it
 * does on the music's own pages. The shows' pages keep their own black while the music plays
 * (only their controls follow the song); the strip in the music's page colour stood there as a
 * grey band between the black page and the bottom bar (Drew 2026-12-21: "it isnt transparent
 * like it is on music").
 */
internal fun musicBarGround(side: tv.roxy.tv.ui.phone.Side, look: MusicLook): Color =
    if (side == tv.roxy.tv.ui.phone.Side.Music) look.page else tv.roxy.tv.ui.theme.RoxyColors.background

/** How far through the song the player is, from 0 to 1; 0 while its length is not known. */
fun played(positionMs: Long, durationMs: Long): Float = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/**
 * The song's place as the player says it, read again [everyMs] while this is on screen. A page
 * that moves the song sets it too, at once: read only at the next look, the line let go of
 * went back to where the song had been for up to [everyMs] and then forward (Drew 2026-12-17,
 * "dragging on the slider causes a flash").
 */
@Composable
private fun rememberPosition(hands: PlayerHands, song: String?, everyMs: Long): MutableLongState {
    val position = remember(song) { mutableLongStateOf(hands.position()) }
    LaunchedWhileStarted(song) {
        while (true) {
            position.longValue = hands.position()
            delay(everyMs)
        }
    }
    return position
}

/**
 * The music's bar: a rounded card over the bottom bar with the song that plays, a button
 * to pause it and one for the next song, and a thin line along its foot for how far the
 * song is. A press anywhere else on it opens the now-playing page.
 */
/** How far a finger must carry the open player down for it to be put away (the closed one goes at under half of it). */
val SWIPE_AWAY = 120.dp

/** How far the closed player's picture stands from the panel's edge; the line of where the song is begins there too. */
val BAR_INSET = 12.dp

/** How far to a side a finger must carry the closed player for it to close. */
val BAR_SWIPE_AWAY = 96.dp

/** What a swipe on the closed player does. */
enum class BarSwipe { Away, Stay }

/**
 * A swipe that carried the closed player [dx] to a side, with [far] the distance that
 * counts: far enough to either side, it goes away (the music ends and the bar with it);
 * anything less, it stays where it was. (It was also swiped down to close and up to open:
 * the owner's word was a press to open and a swipe to a side to close, and nothing else.)
 */
fun barSwipe(dx: Float, far: Float): BarSwipe = if (kotlin.math.abs(dx) >= far) BarSwipe.Away else BarSwipe.Stay

/** How tall the bar's panel is, and the bar with the space around it (the shell leaves this much of every page free). */
val MusicBarPanel = 76.dp
val MusicBarHeight = MusicBarPanel + 10.dp

/** What the closed player has room for beside its words: the previous-song button, the title over what the player has to say, and the cover. */
data class BarRoom(val previous: Boolean, val title: Boolean, val cover: Boolean = true)

/**
 * The closed player on a screen [screenDp] wide with its text at [fontScale]. Its words have
 * what the picture and the three buttons leave: 144 dp on a screen of 384, where every note
 * is read whole ([saying]: one is shown). With less, the previous-song button gives its place
 * to the note while it is said (pause and next stay where they are), and where that is not
 * enough the title does too, and on the narrowest phone with large text the cover as well.
 * Where hardly a word of a title is left, that button is not there at all: it is on the open
 * player.
 */
fun barRoom(screenDp: Int, fontScale: Float, saying: Boolean): BarRoom {
    val words = (screenDp - 240) / fontScale
    val previous = if (saying) words >= 144 else words >= 95
    val with = if (previous) words else (screenDp - 240 + 42) / fontScale
    return BarRoom(previous, title = !saying || with >= 144, cover = !saying || with >= 105)
}

@Composable
fun MusicBar(
    now: NowPlaying, hands: PlayerHands, modifier: Modifier = Modifier, note: String? = null,
    /** The bar was swiped away. Null: the player is simply emptied. */ onDismiss: (() -> Unit)? = null,
    /** The page the bar lies on ([musicBarGround]); null: the music's own page. */ ground: Color? = null,
    onOpen: () -> Unit,
) {
    val track = now.track ?: return
    val look = LocalMusicLook.current
    val under = ground ?: look.page
    val room = barRoom(LocalConfiguration.current.screenWidthDp, LocalDensity.current.fontScale, saying = note != null)
    // Read only by the line that shows it (Following): a look at the song's place composes the line, not the bar.
    val position = rememberPosition(hands, track.id, everyMs = 1000)
    // The reference's closed player: a rounded panel that floats over the page's foot, the
    // page's own colour with the song's laid over it (more at its top than at its foot), a
    // soft shadow around it, and where the song is as a thin line along its lower edge.
    Box(modifier = modifier.fillMaxWidth().background(under).padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 6.dp)) {
        // A swipe to either side closes it (counted in the gesture itself, as the open player's pull is); it follows the
        // finger sideways only. A press opens it. Up and down do nothing here: the page under it is what scrolls.
        val scope = rememberCoroutineScope()
        var carried by remember { mutableFloatStateOf(0f) }
        var settling by remember { mutableStateOf<Job?>(null) }
        val away = with(LocalDensity.current) { BAR_SWIPE_AWAY.toPx() }
        val backHome = { settling = scope.launch { animate(carried, 0f) { v, _ -> carried = v } } }
        Box(
            modifier = Modifier.fillMaxWidth().height(MusicBarPanel)
                .graphicsLayer { translationX = carried; alpha = 1f - (kotlin.math.abs(carried) / (away * 2.5f)).coerceIn(0f, 0.6f) }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { settling?.cancel() },
                        onDragEnd = {
                            // Swiped away: the music ends and the bar goes. Not the queue's own "Clear": the shell keeps the queue for one Undo.
                            if (barSwipe(carried, away) == BarSwipe.Away) (onDismiss ?: hands.clear)()
                            backHome()
                        },
                        onDragCancel = { backHome() },
                    ) { change, by ->
                        change.consume()
                        carried += by
                    }
                }
                .shadow(10.dp, MusicShape.panel, clip = false).clip(MusicShape.panel)
                .background(Brush.verticalGradient(listOf(look.panelTop(0.26f, under), look.panelFoot(0.20f, under)))).testTag("music-bar"),
        ) {
            Row(
                modifier = Modifier.fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
                    .semantics { contentDescription = "Now playing: ${track.title}, ${track.artist}. Open the player" }
                    .padding(start = BAR_INSET, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (room.cover) Cover(track.art, track.title, 58.dp, shape = MusicShape.smallCover, modifier = Modifier.testTag("music-bar-cover"))
                Column(modifier = Modifier.weight(1f).padding(horizontal = if (room.title) 12.dp else 6.dp)) {
                    if (room.title) Text(track.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // What the player has to say (a song passed over, the server away) takes the artist's line while it is said, and one
                    // more under it: on one, "Slow connection. Playing a…" was all there was to read (seen on the emulator, 2026-12-27).
                    if (note != null) Text(note, fontSize = MusicType.small, lineHeight = 15.sp, color = look.accent, maxLines = if (room.title) 2 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("music-bar-note"))
                    else Text(track.artist, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (room.previous) RoundButton(MusicIcons.Previous, "Previous song", 42.dp, tag = "music-bar-previous", tint = look.mid, onClick = hands.previous)
                PlayPause(now, 44.dp, "music-bar", filled = true, onClick = hands.toggle)
                RoundButton(MusicIcons.Next, "Next song", 42.dp, tag = "music-bar-next", tint = look.mid, onClick = hands.next)
            }
            // Where the song is: the played part alone, along the panel's lower edge.
            // It begins under the picture's left corner (the row's own inset) and ends as far from the other edge.
            Box(modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = BAR_INSET).fillMaxWidth().height(2.dp).testTag("music-bar-line")) {
                tv.roxy.tv.ui.Following({ played(position.longValue, hands.duration()) }) { done ->
                    Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(done).clip(CircleShape).background(look.accent.copy(alpha = 0.8f)))
                }
            }
        }
    }
}

/**
 * Play or pause. It shows what was asked for: a song that is still being fetched has the
 * pause button, with a circle going round it, and can be paused. (A circle in the
 * button's place, and nothing to press, left a song that would not load unstoppable.)
 */
@Composable
private fun PlayPause(now: NowPlaying, size: Dp, tag: String, filled: Boolean, onClick: () -> Unit) {
    val pauses = now.playing || now.loading
    Box(contentAlignment = Alignment.Center) {
        RoundButton(if (pauses) MusicIcons.Pause else MusicIcons.Play, if (pauses) "Pause" else "Play", size, tag = "$tag-toggle", filled = filled, onClick = onClick)
        if (now.loading) LoadingCircle(size = size, stroke = 2.dp, color = if (filled) LocalMusicLook.current.onFill else LocalMusicLook.current.accent, tag = "$tag-loading")
    }
}

@Composable
private fun RoundButton(icon: ImageVector, says: String, size: Dp, tag: String, filled: Boolean = false, tint: androidx.compose.ui.graphics.Color? = null, /** It is on: a small dot under it, for a song whose colour is hardly one (a grey cover's). */ on: Boolean = false, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        // Filled: a disc of the colour, paler towards its top left, a thin light rim, and a soft glow of the colour about it.
        modifier = Modifier.size(size)
            .then(if (filled) Modifier.drawBehind { drawCircle(Brush.radialGradient(listOf(look.glow.copy(alpha = 0.55f), look.glow.copy(alpha = 0f)), radius = this.size.minDimension * 0.86f), radius = this.size.minDimension * 0.86f) } else Modifier)
            .clip(CircleShape)
            .then(if (filled) Modifier.background(Brush.linearGradient(listOf(look.disc, look.fill))).border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint ?: if (filled) look.onFill else look.text, modifier = Modifier.size(size * (if (filled) 0.44f else 0.55f)))
        if (on) Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(4.dp).background(tint ?: look.text, CircleShape).testTag("$tag-on"))
    }
}

/** What the repeat button says of itself. */
fun repeatSays(repeat: Repeat): String = when (repeat) {
    Repeat.Off -> "Repeat is off"
    Repeat.All -> "Repeat: the whole queue"
    Repeat.One -> "Repeat: this song"
}

/**
 * The now-playing page: the song's cover, its name and artist, where it is (a line to drag),
 * previous, play or pause, next, and under them what the queue does next (shuffle, repeat)
 * and the queue itself, which opens over the page. It lies over the app; the arrow at its
 * top (or Back) puts it away again.
 */
@Composable
fun NowPlayingPage(
    now: NowPlaying, hands: PlayerHands, note: String? = null, queue: PlayQueue = PlayQueue(), lyrics: (suspend (id: String) -> Lyrics)? = null,
    /** What the player adds to its song's menu: how it plays (volume levelling). */
    playback: List<SheetEntry> = emptyList(),
    /** The song's shape, from the server (MusicApi.waveform); without it the line of bars stays flat. */
    wave: (suspend (id: String) -> List<Int>)? = null,
    /** Whether the words are shown in the cover's place, held by whoever shows this page: the page goes when the player is shrunk, and what it held itself went with it. */
    wordsShown: MutableState<Boolean>? = null,
    onClose: () -> Unit,
) {
    val track = now.track ?: return
    // Nothing under the open player keeps the keyboard's focus: the Search tab's field kept it under the player, and
    // the keyboard came up over the player when the app was come back to (Drew 2026-12-17).
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus(force = true) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    // (A page drawn by itself, with nobody to hold it, holds it for as long as it is there.)
    val ownWords = rememberSaveable { mutableStateOf(false) }
    var lyricsOpen by (wordsShown ?: ownWords)
    // A swipe down puts the page away (it follows the finger, and goes back up when it is let go too soon).
    // How far the finger has carried it is counted as the finger moves, in the gesture itself:
    // nothing is started for a move, so the count at the lift is the whole of it. Only the way
    // back up (let go too soon) is something that runs, and a new touch ends it.
    val scope = rememberCoroutineScope()
    var pull by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val farEnough = with(LocalDensity.current) { SWIPE_AWAY.toPx() }
    val backUp = { settling = scope.launch { animate(pull, 0f) { v, _ -> pull = v } } }
    Box(modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pull }) {
        Box(
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { settling?.cancel() },
                    onDragEnd = { if (pull > farEnough) onClose() else backUp() },
                    onDragCancel = { backUp() },
                ) { change, dy ->
                    change.consume()
                    pull = (pull + dy).coerceAtLeast(0f)
                }
            },
        ) {
            NowPlayingBody(
                now, hands, note, playback, wave, onQueue = { queueOpen = true }, onLyrics = if (lyrics != null) ({ lyricsOpen = !lyricsOpen }) else null, onClose = onClose,
                words = if (lyricsOpen && lyrics != null) lyrics else null,
            )
        }
        // Back takes the words away first: the cover is there again.
        if (lyricsOpen && lyrics != null) BackHandler { lyricsOpen = false }
        if (queueOpen) {
            BackHandler { queueOpen = false }
            QueuePage(queue, now, hands, onClose = { queueOpen = false })
        }
    }
}

@Composable
private fun NowPlayingBody(now: NowPlaying, hands: PlayerHands, note: String?, playback: List<SheetEntry>, wave: (suspend (id: String) -> List<Int>)?, onQueue: () -> Unit, onLyrics: (() -> Unit)?, onClose: () -> Unit, /** The song's words are shown in the cover's place ([words] reads them); null: the cover. */ words: (suspend (id: String) -> Lyrics)? = null) {
    val track = now.track ?: return
    val look = LocalMusicLook.current
    // Where the song is, read only by what shows it (Following: the line, the time, the words): a look at
    // the place, four times a second, composes those, not the page.
    val positionState = rememberPosition(hands, track.id, everyMs = 250)
    val duration = hands.duration()
    // While the line is dragged it shows the finger's place, and the song goes there when it is let go.
    var dragged by remember(track.id) { mutableStateOf<Float?>(null) }
    val shownAt = { dragged ?: played(positionState.longValue, duration) }
    // The song's shape: there already as a rule (ShapesRead), and flat until it is, or for a song that has none.
    var levels by remember(track.id, track.size) { mutableStateOf(ShapesRead.of(track).orEmpty()) }
    LaunchedEffect(track.id, track.size, wave != null) { if (levels.isEmpty() && wave != null) levels = ShapesRead.ahead(track, wave) }
    val shape = remember(levels) { waveBars(levels) }
    // The reference's open player: the page's own colour, and over its lower part a panel
    // with rounded shoulders that carries the song's colour, strong at its top and gone by
    // its foot; the cover stands across the panel's upper edge.
    // The visualisers (Visualisers.kt): the cover's box is followed so that what is drawn round it lies behind it.
    val visualiser = LocalVisualiser.current
    val running = rememberVisualiser(visualiser, now.playing)
    val visualColours = if (running != null) visualiserColours(visualiser, look, track.art) else emptyList()
    var coverBox by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var under by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(modifier = Modifier.fillMaxSize().background(look.page).onGloballyPositioned { under = it.positionInRoot() }) {
        // Under everything: the background the player wears (the cover blurred, or its colours drifting: Backdrop.kt).
        val backdrop = LocalBackdrop.current
        val worn = backdropWorn(backdrop.kind)
        val own = if (backdrop.kind == IMAGE && backdrop.picture == null) rememberOwnPicture() else null
        val scene = remember { SceneLight() }
        val shade = rememberShade(backdrop.kind, track.art, look, backdrop.light ?: own?.light, scene)
        val sheet = LocalSheet.current
        PlayerBackdrop(backdrop.kind, track.art, look, shade, backdrop.moves, picture = backdrop.picture, own = own?.bitmap, scene = scene, held = { sheet.ask != null })
        // Over a background the panel lets it through, shaded as much as this picture needs for the words on it to read (Backdrop.kt).
        if (running != null && visualiser.has("particles")) VisualiserWallpaper(running, visualColours)
        Box(
            // (Beside the song the cover stands higher, and the panel's edge went between the song's name and its line.)
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(if (playerBeside()) 0.76f else 0.583f).testTag("now-playing-panel").clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .drawBehind { drawRect(Brush.verticalGradient(panelColours(look, worn, shade().panel))) },
        ) { if (running != null) VisualiserPanel(running, visualiser.main, visualColours) }
        if (running != null && visualiser.has("edges")) VisualiserEdges(running, visualColours)
        if (running != null) VisualiserArtwork(running, visualiser, coverBox?.translate(-under), with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.toPx() }, visualColours)
    }
    // The page's parts: the same on a phone and on a tablet, where they stand in other places.
    val head = @Composable {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(MusicIcons.Down, "Put the player away", 44.dp, tag = "now-playing-close", tint = look.mid, onClick = onClose)
            val menus = LocalMenus.current
            // Which song of how many, over the album it is of.
            Column(modifier = Modifier.weight(1f).padding(end = if (menus == null) 44.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${now.index + 1}/${now.count}", fontSize = 11.sp, lineHeight = 14.sp, color = look.soft, textAlign = TextAlign.Center)
                val album = track.album.orEmpty()
                if (album.isNotEmpty()) Text(album, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
            if (menus != null) Box(modifier = Modifier.padding(end = 3.dp).size(38.dp).clip(CircleShape).background(look.text.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                MoreButton("More for this song", size = 38.dp, tag = "now-playing-more", tint = look.mid, icon = Icons.Filled.MoreHoriz) { menus.sheet.show(menus.song(track, playback)) }
            }
        }
    }
    val cover = @Composable {
        androidx.compose.foundation.layout.BoxWithConstraints {
            val side = minOf(maxWidth, maxHeight)
            // The song's words take the cover's place when they are asked for (asked for only then), and stay with the song as it changes.
            // (They are told where the song is by this page, which asks the player already: one asking, not two.)
            if (words != null) tv.roxy.tv.ui.Following({ positionState.longValue }) { position -> LyricsInPlace(track, position, hands.seekTo, words, modifier = Modifier.size(side).shadow(14.dp, RoundedCornerShape(16.dp), clip = false).onGloballyPositioned { coverBox = it.boundsInRoot() }) }
            else Cover(track.art, track.title, side, shape = RoundedCornerShape(16.dp), modifier = Modifier.shadow(14.dp, RoundedCornerShape(16.dp), clip = false).onGloballyPositioned { coverBox = it.boundsInRoot() })
        }
    }
    val large = tv.roxy.tv.ui.phone.titleWide() // its name is read from further away there
    val song = @Composable {
        Column(modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, fontSize = if (large) 24.sp else MusicType.playing, lineHeight = if (large) 30.sp else 22.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, fontSize = if (large) 17.sp else MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
                HeartButton("track", track.id, track.favorite, track.title, size = 48.dp, glyph = 30.dp)
            }
            // Its place is kept while there is nothing to say, so the page does not jump when there is.
            Text(note ?: "", fontSize = MusicType.small, lineHeight = 16.sp, color = look.accent, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp).testTag("now-playing-note"))
        }
        // Where the song is, drawn as the song; a press or a drag along it moves the song there when the finger lifts.
        val mirrored = if (running != null && visualiser.main == "mirrored") remember(running, visualColours) { MirroredBars(running, visualColours) } else null
        tv.roxy.tv.ui.Following(shownAt) { at -> WaveSeek(
            shape, at, enabled = duration > 0, onDrag = { dragged = it }, mirrored = mirrored,
            onLetGo = {
                dragged?.let { at ->
                    val ms = (at * duration).toLong()
                    hands.seekTo(ms)
                    positionState.longValue = ms // where it was let go, from the next frame on (see rememberPosition)
                }
                dragged = null
            },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(64.dp).testTag("now-playing-seek"),
        ) }
        // The times stand at the two ends of the row of previous, play and next, as the reference has them.
        // (On a narrow screen, or with large text, the buttons stand closer: the song's length broke over two lines.)
        val between = if (tv.roxy.tv.ui.phone.tight()) 4.dp else 14.dp
        Row(modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            tv.roxy.tv.ui.Following({ clock((shownAt() * duration).toLong()) }) { time -> Text(time, fontSize = MusicType.small, color = look.soft, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f)) }
            RoundButton(MusicIcons.Previous, "Previous song", 52.dp, tag = "now-playing-previous", tint = look.text, onClick = hands.previous)
            Spacer(Modifier.width(between))
            PlayPause(now, 68.dp, "now-playing", filled = true, onClick = hands.toggle)
            Spacer(Modifier.width(between))
            RoundButton(MusicIcons.Next, "Next song", 52.dp, tag = "now-playing-next", tint = look.text, onClick = hands.next)
            Text(clock(duration), fontSize = MusicType.small, color = look.soft, textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f).testTag("now-playing-length"))
        }
        // What the queue does next (in a random order or not; again or not), and the queue itself. All of one tone, and in the
        // song's colour what is on (the owner, 2026-12-27: they were "different colors when not selected": four tones for
        // four buttons that were off).
        val off = look.mid
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            RoundButton(MusicIcons.Shuffle, if (now.shuffled) "Shuffle is on" else "Shuffle is off", 42.dp, tag = "now-playing-shuffle", tint = if (now.shuffled) look.accent else off, on = now.shuffled, onClick = { hands.setShuffle(!now.shuffled) })
            // A song with no words has the button too: the page behind it says how a song gets some.
            if (onLyrics != null) RoundButton(MusicIcons.Lyrics, if (track.lyrics != null) "Lyrics" else "Lyrics: this song has none", 42.dp, tag = "now-playing-lyrics", tint = if (words != null) look.accent else off, on = words != null, onClick = onLyrics)
            RoundButton(MusicIcons.Queue, "The queue", 42.dp, tint = off, tag = "now-playing-queue", onClick = onQueue)
            RoundButton(if (now.repeat == Repeat.One) MusicIcons.RepeatOne else MusicIcons.Repeat, repeatSays(now.repeat), 42.dp, tag = "now-playing-repeat", tint = if (now.repeat == Repeat.Off) off else look.accent, on = now.repeat != Repeat.Off, onClick = hands.cycleRepeat)
        }
    }
    val page = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp).testTag("now-playing")
    Column(modifier = page, horizontalAlignment = Alignment.CenterHorizontally) {
        head()
        if (playerBeside()) Row(modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // A tablet on its side: under each other, the cover had what the rest left of a low screen, and the song's line was a screen long.
            Box(modifier = Modifier.weight(0.46f).fillMaxHeight().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { cover() }
            Column(modifier = Modifier.weight(0.54f).padding(start = 44.dp, end = 12.dp)) { song() }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { cover() }
            song()
        }
    }
}

/** Whether the open player has its cover beside the song and its buttons: on a tablet or an open fold that lies on its side. */
@Composable
private fun playerBeside(): Boolean = tv.roxy.tv.ui.phone.titleWide() && LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
