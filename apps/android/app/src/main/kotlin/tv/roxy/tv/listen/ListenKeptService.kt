package tv.roxy.tv.listen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.MainActivity
import tv.roxy.tv.R
import tv.roxy.tv.RoxyApp

/**
 * Keeps the app up while episodes and books are fetched to be kept on the phone
 * ([ListenCopies] does the fetching), with a notification of how far it is: as the songs'
 * (music/KeptService.kt) and the videos' have one, and for the same reason. It ends when the
 * fetching does; refused by Android (the app is in the background), the fetching goes on
 * as long as the process does.
 */
class ListenKeptService : Service() {
    private var following: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = RoxyApp.get(this)
        val copies = app.listen.copies
        getSystemService(NotificationManager::class.java)?.let { nm -> if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Podcasts and books downloaded to this phone", NotificationManager.IMPORTANCE_LOW)) }
        val shown = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this, copies.all.value.values), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        }.onFailure { Timber.i("listen: the copies' service could not come to the front (%s)", it.message) }.isSuccess
        if (!shown || !copies.working.value) { stop(); return START_NOT_STICKY }
        if (following?.isActive != true) following = app.scope.launch {
            combine(copies.working, copies.all) { working, all -> working to all }.collect { (working, all) ->
                if (!working) stop() else runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(this@ListenKeptService, all.values)) }
            }
        }
        return START_NOT_STICKY
    }

    /** Android's time for this kind of service is used up: the service goes, the fetching goes on as long as the process does. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    private fun stop() {
        following?.cancel()
        following = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        following?.cancel()
        following = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listen-kept"
        private const val NOTIFICATION_ID = 45

        fun start(context: Context) {
            if (RoxyApp.underUnitTest()) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ListenKeptService::class.java)) }.onFailure { Timber.i("listen: the copies' service was not started (%s)", it.message) }
        }

        fun notification(context: Context, all: Collection<Copy>): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val now = all.firstOrNull { it.state == CopyState.Fetching }
            val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_roxy_mark).setContentTitle("Downloading to this phone").setContentText(line(all)).setContentIntent(open).setOnlyAlertOnce(true).setSilent(true).setOngoing(true)
            val part = now?.part
            if (part == null) b.setProgress(0, 0, true) else b.setProgress(1000, (part * 1000).toInt(), false)
            return b.build()
        }

        /** "The name of it", and how many wait after it. */
        fun line(all: Collection<Copy>): String {
            val now = all.firstOrNull { it.state == CopyState.Fetching }?.page?.title ?: return "Starting"
            val more = all.count { it.state == CopyState.Waiting }
            return if (more == 0) now else "$now · $more more"
        }
    }
}
