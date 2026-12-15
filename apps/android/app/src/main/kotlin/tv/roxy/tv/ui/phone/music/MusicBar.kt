package tv.roxy.tv.ui.phone.music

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
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.Lyrics
import tv.roxy.tv.api.Lyrics
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.runtime.saveable.rememberSaveable
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.Repeat
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

/** How far through the song the player is, from 0 to 1; 0 while its length is not known. */
fun played(positionMs: Long, durationMs: Long): Float = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/** The song's place as the player says it, read again [everyMs] while this is on screen. */
@Composable
private fun rememberPosition(hands: PlayerHands, song: String?, everyMs: Long): Long {
    var position by remember(song) { mutableLongStateOf(hands.position()) }
    LaunchedEffect(song) {
        while (true) {
            position = hands.position()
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
@Composable
fun MusicBar(now: NowPlaying, hands: PlayerHands, modifier: Modifier = Modifier, note: String? = null, onOpen: () -> Unit) {
    val track = now.track ?: return
    val look = LocalMusicLook.current
    val position = rememberPosition(hands, track.id, everyMs = 1000)
    Box(modifier = modifier.fillMaxWidth().background(look.page).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(look.cardHigh).testTag("music-bar")) {
            Row(
                modifier = Modifier.fillMaxWidth().height(58.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
                    .semantics { contentDescription = "Now playing: ${track.title}, ${track.artist}. Open the player" }
                    .padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(track.art, track.title, 42.dp, shape = MusicShape.smallCover)
                Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(track.title, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // What the player has to say (a song passed over, the server away) takes the artist's line while it is said.
                    if (note != null) Text(note, fontSize = 12.sp, lineHeight = 16.sp, color = look.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("music-bar-note"))
                    else Text(track.artist, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                HeartButton("track", track.id, track.favorite, track.title, size = 40.dp)
                PlayPause(now, 44.dp, "music-bar", filled = false, onClick = hands.toggle)
                RoundButton(Icons.Filled.SkipNext, "Next song", 44.dp, tag = "music-bar-next", onClick = hands.next)
            }
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(look.pill)) {
                Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(played(position, hands.duration())).background(look.accent))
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
        RoundButton(if (pauses) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (pauses) "Pause" else "Play", size, tag = "$tag-toggle", filled = filled, onClick = onClick)
        if (now.loading) LoadingCircle(size = size, stroke = 2.dp, color = if (filled) LocalMusicLook.current.text else LocalMusicLook.current.accent, tag = "$tag-loading")
    }
}

@Composable
private fun RoundButton(icon: ImageVector, says: String, size: Dp, tag: String, filled: Boolean = false, tint: androidx.compose.ui.graphics.Color? = null, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(if (filled) look.accent else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint ?: if (filled) look.onAccent else look.text, modifier = Modifier.size(size * 0.55f))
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
    playback: List<SheetEntry> = emptyList(), onClose: () -> Unit,
) {
    val track = now.track ?: return
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var lyricsOpen by rememberSaveable { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        NowPlayingBody(now, hands, note, playback, onQueue = { queueOpen = true }, onLyrics = if (lyrics != null) ({ lyricsOpen = true }) else null, onClose = onClose)
        if (queueOpen) {
            BackHandler { queueOpen = false }
            QueuePage(queue, now, hands, onClose = { queueOpen = false })
        }
        // The song's words, over the player: asked for when they are looked at, and they stay with the song as it changes.
        if (lyricsOpen && lyrics != null) {
            BackHandler { lyricsOpen = false }
            LyricsPage(track, hands, read = lyrics, onClose = { lyricsOpen = false })
        }
    }
}

@Composable
private fun NowPlayingBody(now: NowPlaying, hands: PlayerHands, note: String?, playback: List<SheetEntry>, onQueue: () -> Unit, onLyrics: (() -> Unit)?, onClose: () -> Unit) {
    val track = now.track ?: return
    val look = LocalMusicLook.current
    val position = rememberPosition(hands, track.id, everyMs = 250)
    val duration = hands.duration()
    // While the line is dragged it shows the finger's place, and the song goes there when it is let go.
    var dragged by remember(track.id) { mutableStateOf<Float?>(null) }
    var shownAt by remember(track.id) { mutableFloatStateOf(0f) }
    shownAt = dragged ?: played(position, duration)
    Column(modifier = Modifier.fillMaxSize().background(look.page).statusBarsPadding().navigationBarsPadding().padding(horizontal = PhonePad).testTag("now-playing"), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Filled.KeyboardArrowDown, "Put the player away", 44.dp, tag = "now-playing-close", onClick = onClose)
            val menus = LocalMenus.current
            Text("${now.index + 1} of ${now.count}", fontSize = 13.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(end = if (menus == null) 44.dp else 0.dp))
            if (menus != null) MoreButton("More for this song", size = 44.dp, tag = "now-playing-more") { menus.sheet.show(menus.song(track, playback)) }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.layout.BoxWithConstraints {
                Cover(track.art, track.title, minOf(maxWidth, maxHeight), shape = RoundedCornerShape(22.dp))
            }
        }
        Column(modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, fontSize = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
                HeartButton("track", track.id, track.favorite, track.title, size = 48.dp)
            }
            // Its place is kept while there is nothing to say, so the page does not jump when there is.
            Text(note ?: "", fontSize = 13.sp, lineHeight = 17.sp, color = look.accent, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp).testTag("now-playing-note"))
        }
        Slider(
            value = shownAt, onValueChange = { dragged = it },
            onValueChangeFinished = { dragged?.let { hands.seekTo((it * duration).toLong()) }; dragged = null },
            enabled = duration > 0,
            colors = SliderDefaults.colors(thumbColor = look.accent, activeTrackColor = look.accent, inactiveTrackColor = look.pill),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("now-playing-seek"),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock((shownAt * duration).toLong()), fontSize = 12.sp, color = look.soft)
            Text(clock(duration), fontSize = 12.sp, color = look.soft)
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Filled.SkipPrevious, "Previous song", 56.dp, tag = "now-playing-previous", onClick = hands.previous)
            PlayPause(now, 76.dp, "now-playing", filled = true, onClick = hands.toggle)
            RoundButton(Icons.Filled.SkipNext, "Next song", 56.dp, tag = "now-playing-next", onClick = hands.next)
        }
        // What the queue does next (in a random order or not; again or not), and the queue itself.
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Filled.Shuffle, if (now.shuffled) "Shuffle is on" else "Shuffle is off", 48.dp, tag = "now-playing-shuffle", tint = if (now.shuffled) look.accent else look.soft, onClick = { hands.setShuffle(!now.shuffled) })
            // A song with no words has the button too, stepped back: the page behind it says how a song gets some.
            if (onLyrics != null) RoundButton(Icons.Outlined.Lyrics, if (track.lyrics != null) "Lyrics" else "Lyrics: this song has none", 48.dp, tag = "now-playing-lyrics", tint = if (track.lyrics != null) look.text else look.soft, onClick = onLyrics)
            RoundButton(Icons.AutoMirrored.Filled.QueueMusic, "The queue", 48.dp, tag = "now-playing-queue", onClick = onQueue)
            RoundButton(if (now.repeat == Repeat.One) Icons.Filled.RepeatOne else Icons.Filled.Repeat, repeatSays(now.repeat), 48.dp, tag = "now-playing-repeat", tint = if (now.repeat == Repeat.Off) look.soft else look.accent, onClick = hands.cycleRepeat)
        }
    }
}
