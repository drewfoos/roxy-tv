package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.phone.PhonePad

/*
 * What the music's pages ask of the player, and what they are told of it. The rules of
 * what a press plays are the web's (apps/web/src/music/Parts.tsx, pages/Music.tsx).
 */

/** What the pages, the bar and the now-playing page ask of the player. Set by the phone's shell; a page drawn on its own (a test, a drawing) asks nothing. */
class PlayerHands(
    val toggle: () -> Unit = {},
    val next: () -> Unit = {},
    val previous: () -> Unit = {},
    val seekTo: (Long) -> Unit = {},
    /** Where the song is and how long it is, in ms: asked for while something that shows it is on screen. */
    val position: () -> Long = { 0 },
    val duration: () -> Long = { 0 },
    /** The songs become the queue and play from the one at the index. `from`: what they are, when they are one thing (an album, an artist, a playlist). */
    val play: (tracks: List<MusicTrack>, index: Int, from: PlayedFrom?) -> Unit = { _, _, _ -> },
    /** The songs become the queue in a random order, a song picked by chance first. */
    val shuffle: (tracks: List<MusicTrack>, from: PlayedFrom?) -> Unit = { _, _ -> },
    val playNext: (List<MusicTrack>) -> Unit = {},
    val playLast: (List<MusicTrack>) -> Unit = {},
    /** The queue's own: play its song at a place, move one, take one out, empty it. */
    val jump: (Int) -> Unit = {},
    val move: (from: Int, to: Int) -> Unit = { _, _ -> },
    val remove: (Int) -> Unit = {},
    val clear: () -> Unit = {},
    val setShuffle: (Boolean) -> Unit = {},
    val cycleRepeat: () -> Unit = {},
    /** How many videos have taken the sound (MusicPlayer.gaveWay): another count than when songs were asked for, and they came too late to be started. */
    val gaveWay: () -> Int = { 0 },
    /** How many times songs were started (MusicPlayer.starts): another count than when songs were asked for, and something else was started since. */
    val starts: () -> Int = { 0 },
)

/** The player's hands, for any page of the music's side. */
val LocalPlayer = staticCompositionLocalOf { PlayerHands() }

/** What the player is doing (the song, whether it plays, what its queue was started from): the rows and buttons that show it read it here. */
val LocalNowPlaying = compositionLocalOf { NowPlaying() }

/**
 * Which row of a list is the song that plays, or -1. One row, never two: where the list
 * is what plays (it was started [from] this album, artist or playlist, in this order) it
 * is the queue's own place; else the first row of that song. A song that is in a playlist
 * twice had both rows marked, and a press on the other one paused it.
 */
fun markedRow(tracks: List<MusicTrack>, now: NowPlaying, from: PlayedFrom?): Int {
    val id = now.track?.id ?: return -1
    if (from != null && from == now.from && !now.shuffled && now.count == tracks.size && tracks.getOrNull(now.index)?.id == id) return now.index
    return tracks.indexOfFirst { it.id == id }
}

@Composable
fun rememberMarked(tracks: List<MusicTrack>, from: PlayedFrom?): Int {
    val now = LocalNowPlaying.current
    return remember(tracks, from, now.track?.id, now.index, now.count, now.shuffled, now.from) { markedRow(tracks, now, from) }
}

/**
 * What a press on the row at [i] of a list does: the whole list as shown becomes the
 * queue from that row (in the order shown: shuffle is off for it), and that song begins.
 * The row that plays ([marked]) is drawn as such and is pressed like any other.
 */
fun PlayerHands.press(tracks: List<MusicTrack>, i: Int, @Suppress("UNUSED_PARAMETER") marked: Int, from: PlayedFrom?) {
    // Always: the list becomes the queue and the song begins, the song that plays too. (On the row that plays a press
    // paused it, as the web's rows do. The owner pressed the playing song in another row of Home to hear it from its
    // start in that row's list, and it stopped: "clicking a song even if its playing should restart it". The pause
    // is the player's own button.)
    play(tracks, i, from)
}

/** Whether a page's Play is a Pause: the page is what plays (the queue was started from it), and it is playing or about to. */
fun pausesHere(now: NowPlaying, from: PlayedFrom?): Boolean = from != null && now.from == from && (now.playing || now.loading)

/**
 * A page's Play and Shuffle. Play starts the songs from the first, in order; on the page
 * of what is playing already (its album, its artist, its playlist) it pauses and goes on
 * instead of starting it again from the top. Shuffle starts them in a random order.
 * A list that is not one thing (all songs, the liked ones, a genre) always starts anew.
 * [keep]: what the page is, when it can be kept on the phone whole (an album, a playlist,
 * the liked songs): its keep button stands after Shuffle (KeptGroups.kt).
 */
@Composable
fun PlayButtons(tracks: List<MusicTrack>, from: PlayedFrom?, modifier: Modifier = Modifier, keep: GroupRef? = null, more: (@Composable () -> Unit)? = null) {
    if (tracks.isEmpty()) return
    val hands = LocalPlayer.current
    val now = LocalNowPlaying.current
    val keeps = keep != null && LocalMenus.current?.keep != null
    val here = from != null && now.from == from
    val pauses = pausesHere(now, from)
    // The reference's way: a row of small buttons at the right, each a picture alone in a
    // rounded frame. (Its own row has no Play; ours leads with one, filled, because a page's
    // Play is also its Pause.)
    Row(modifier = modifier.fillMaxWidth().padding(start = PhonePad, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        PillButton(if (pauses) "Pause" else "Play", if (pauses) MusicIcons.Pause else MusicIcons.Play, filled = true, tag = "page-play") {
            if (here) hands.toggle() else hands.play(tracks, 0, from)
        }
        PillButton("Shuffle", Icons.Filled.Shuffle, filled = false, tag = "page-shuffle") { hands.shuffle(tracks, from) }
        // Before the two lesser ones, which give way to it on a narrower phone (they are in the page's menu; keeping a whole list is the button's alone).
        if (keeps && keep != null) KeepButton(keep, tracks)
        // The reference's row has these two as well: the whole of it after the song that plays, or at the queue's end.
        // (On a narrow phone the two that are also in the page's menu give way: the row must not push its heart and its menu off the page.)
        val toast = LocalToast.current
        val extra = extraButtons(LocalConfiguration.current.screenWidthDp, keep = keeps)
        if (extra >= 1) PillButton("Play next", MusicIcons.Next, filled = false, tag = "page-next") { hands.playNext(tracks); toast.show(songsSaid(tracks, "Playing next", " playing next")) }
        if (extra >= 2) PillButton("Add to queue", Icons.AutoMirrored.Outlined.QueueMusic, filled = false, tag = "page-queue") { hands.playLast(tracks); toast.show(songsSaid(tracks, "Added to the queue", " added to the queue")) }
        // What the page is has things of its own beside the two: its heart (an album, an artist), its menu.
        more?.invoke()
    }
}

/** What a page's Play next / Add to queue says: its songs counted once each (the queue takes a song once). */
private fun songsSaid(tracks: List<MusicTrack>, one: String, many: String): String {
    val n = tracks.distinctBy { it.id }.size
    return if (n == 1) one else plural(n, "song") + many
}

/**
 * How many of a page's two lesser buttons (play next, add to queue) there is room for on a
 * screen [screenDp] wide: play, shuffle, the heart and the menu come first, and the keep
 * button too when the page has one ([keep]: one more button and its gap, 54 dp).
 */
fun extraButtons(screenDp: Int, keep: Boolean = false): Int {
    val room = screenDp - if (keep) 54 else 0
    return when {
        room >= 340 -> 2
        room >= 286 -> 1
        else -> 0
    }
}

@Composable
private fun PillButton(text: String, icon: ImageVector, filled: Boolean, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    // Filled: the colour itself, fading a little towards its end, as the player's own play button.
    // Not filled: a breath of the colour inside a hairline, the reference's everyday button.
    // What is pressed is 48 by 48 (a finger's size); what is drawn in it is the reference's low rounded frame, 36 high.
    Box(modifier = modifier.size(48.dp).tile(onClick).semantics { contentDescription = text }.testTag(tag), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.width(48.dp).height(36.dp).clip(MusicShape.button)
                .then(if (filled) Modifier.background(Brush.linearGradient(listOf(look.disc, look.fill))) else Modifier.background(look.tint).border(0.5.dp, look.line, MusicShape.button)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (filled) look.onFill else look.accent, modifier = Modifier.size(20.dp))
        }
    }
}
