package tv.roxy.tv.music

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import timber.log.Timber
import tv.roxy.tv.RoxyApp

/**
 * Pause, Resume and Cancel of the notification of songs being kept (KeptService; offline
 * audit 2026-12-20, OM-6). Pause stops the fetching where it is (a paused notification with
 * Resume and Cancel stands meanwhile); Cancel lets go of what has not come yet, and the
 * albums and playlists it came with are no longer followed (KeptGroups.cancelComing; what
 * came stays). Not exported: only the app's own notification sends here.
 */
class KeptActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = RoxyApp.get(context)
        when (intent.action) {
            PAUSE -> {
                app.keptSongs.pause()
                KeptService.showPaused(context, app.keptSongs.batch.value)
            }
            RESUME -> {
                KeptService.showPaused(context, null)
                app.keptSongs.resume()
            }
            CANCEL -> {
                KeptService.showPaused(context, null)
                val gone = app.keptGroups.cancelComing()
                Timber.i("music: keeping was cancelled; %d songs let go", gone)
            }
        }
    }

    companion object {
        const val PAUSE = "tv.roxy.music.kept.PAUSE"
        const val RESUME = "tv.roxy.music.kept.RESUME"
        const val CANCEL = "tv.roxy.music.kept.CANCEL"

        /** What a button of the notification sends: [action], to this receiver only. */
        fun intent(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(context, action.hashCode(), Intent(context, KeptActions::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
