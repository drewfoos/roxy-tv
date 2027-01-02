package tv.roxy.tv.music

import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaButtonReceiver
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.listen.ListenService

/**
 * A headset's, a keyboard's or a watch's Play that comes once the music's session has ended
 * (paused and the app left with Back, the phone restarted). Android hands such a key to the
 * receiver the app's session named, and Media3's starts the player's service with it, which
 * takes up the kept queue where it stood (MusicService.onPlaybackResumption). Without a
 * receiver the key went to nobody: paused on the headphones, the phone put away, and Play
 * later did nothing.
 *
 * With no queue kept the key does nothing, as before: a service started into the foreground
 * with nothing to play has no notification to show, and Android ends an app for that.
 */
class MusicButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val app = context.applicationContext as? RoxyApp
        // A podcast or a book was what sounded last: the press is its player's (listen/ListenService.kt).
        if (forListening(runCatching { app?.prefs?.lastSound?.value }.getOrNull(), runCatching { app?.listen?.player?.resumable() }.getOrNull())) {
            ListenService.press(context, intent)
            return false
        }
        return wakes(runCatching { app?.musicPlayer?.resumable() }.getOrNull())
    }

    companion object {
        /** Whether a Play key is for podcasts and audiobooks: they sounded last, and there is one to go on with. */
        fun forListening(last: String?, resumable: Boolean?): Boolean = last == "listen" && resumable == true

        /** Whether a Play key starts the player: only for a queue there is to take up ([kept]; null: the app could not say). */
        fun wakes(kept: Boolean?): Boolean = kept == true
    }
}
