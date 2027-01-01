package tv.roxy.tv.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import tv.roxy.tv.music.NowPlaying

/**
 * The TV stays on while music plays, as it does for a film. To the TV somebody who listens
 * and presses nothing is nobody: after its "inactive" time (15 minutes as sold) it put its
 * screensaver over the music and then turned itself off, and with the TV off the music is
 * paused (MusicService). Paused, or played to its end, the TV rests as usual. Its own limit
 * for somebody who watches and presses nothing (4 hours as sold) holds for music too, so
 * autoplay does not go on all night for nobody.
 *
 * Also while the next song is fetched: the TV's time starts anew when this lets go, so
 * nothing is lost there either way.
 */
@Composable
fun TvAwakeForMusic(now: NowPlaying) {
    val view = LocalView.current
    val awake = now.playing || now.loading
    DisposableEffect(view, awake) { view.keepScreenOn = awake; onDispose { view.keepScreenOn = false } }
}
