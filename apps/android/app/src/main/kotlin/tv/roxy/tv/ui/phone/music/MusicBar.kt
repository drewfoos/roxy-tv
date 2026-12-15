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
import androidx.compose.material.icons.Icons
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
import androidx.compose.runtime.compositionLocalOf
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
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.phone.PhonePad

/**
 * Plays a list of songs from the one at a place in it: what a press on a song does. Set by
 * the phone's shell; a page drawn on its own (a test, a drawing) plays nothing.
 */
val LocalPlaySongs = compositionLocalOf<(List<MusicTrack>, Int) -> Unit> { { _, _ -> } }

/** What the bar and the now-playing page ask of the player. */
class PlayerHands(
    val toggle: () -> Unit = {},
    val next: () -> Unit = {},
    val previous: () -> Unit = {},
    val seekTo: (Long) -> Unit = {},
    /** Where the song is and how long it is, in ms: asked for while something that shows it is on screen. */
    val position: () -> Long = { 0 },
    val duration: () -> Long = { 0 },
)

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
fun MusicBar(now: NowPlaying, hands: PlayerHands, modifier: Modifier = Modifier, onOpen: () -> Unit) {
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
                    Text(track.artist, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (now.loading) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { LoadingCircle(size = 22.dp, tag = "music-bar-loading") }
                else RoundButton(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", 44.dp, tag = "music-bar-toggle", onClick = hands.toggle)
                RoundButton(Icons.Filled.SkipNext, "Next song", 44.dp, tag = "music-bar-next", onClick = hands.next)
            }
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(look.pill)) {
                Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(played(position, hands.duration())).background(look.accent))
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, says: String, size: Dp, tag: String, filled: Boolean = false, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(if (filled) look.accent else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (filled) look.onAccent else look.text, modifier = Modifier.size(size * 0.55f))
    }
}

/**
 * The now-playing page: the song's cover, its name and artist, where it is (a line to drag),
 * and previous, play or pause, next. It lies over the app; the arrow at its top (or Back)
 * puts it away again.
 */
@Composable
fun NowPlayingPage(now: NowPlaying, hands: PlayerHands, onClose: () -> Unit) {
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
            Text("${now.index + 1} of ${now.count}", fontSize = 13.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(end = 44.dp))
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.layout.BoxWithConstraints {
                Cover(track.art, track.title, minOf(maxWidth, maxHeight), shape = RoundedCornerShape(22.dp))
            }
        }
        Column(modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
            Text(track.title, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(track.artist, fontSize = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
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
        Row(modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 28.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Filled.SkipPrevious, "Previous song", 56.dp, tag = "now-playing-previous", onClick = hands.previous)
            if (now.loading) Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) { LoadingCircle(size = 34.dp, tag = "now-playing-loading") }
            else RoundButton(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", 76.dp, tag = "now-playing-toggle", filled = true, onClick = hands.toggle)
            RoundButton(Icons.Filled.SkipNext, "Next song", 56.dp, tag = "now-playing-next", onClick = hands.next)
        }
    }
}
