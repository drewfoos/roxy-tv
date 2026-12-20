package tv.roxy.tv.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
 * Keeps the app's process up while songs are being kept on the phone (KeptSongs fetches
 * them; this service only stands beside it, with a notification of how far it is), as the
 * video downloads' own service does. Without it, a phone that put the app in the
 * background stopped the fetching soon after (Android freezes a cached app, and Samsung
 * has limits of its own): an album kept before leaving the house was half there (six-area
 * audit M3). It ends when the fetching does.
 *
 * Android lets an app start such a service only while it is in front (or for a few other
 * reasons): asked from the background, it is not started, and the fetching goes on as long
 * as the process does.
 */
class KeptService : Service() {
    private var following: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = RoxyApp.get(this)
        channel(this)
        val shown = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this, app.keptSongs.index.value), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
            true
        }.getOrElse { Timber.i("music: the kept songs' service could not come to the front (%s)", it.message); false }
        if (!shown || !app.keptSongs.working.value) {
            stop()
            return START_NOT_STICKY
        }
        if (following?.isActive != true) {
            following = app.scope.launch {
                combine(app.keptSongs.working, app.keptSongs.index) { working, index -> working to index }.collect { (working, index) ->
                    if (!working) stop()
                    else runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(this@KeptService, index)) }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15's time for this kind of service is used up: the service goes, the fetching goes on as long as the process does. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Timber.w("music: the kept songs' service timed out")
        stop()
    }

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
        private const val CHANNEL = "music-kept"
        private const val NOTIFICATION_ID = 43

        /** Starts the service for fetching that has begun; refused (the app is in the background), the fetching goes on without it. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, KeptService::class.java)) }
                .onFailure { Timber.i("music: the kept songs' service was not started (%s)", it.message) }
        }

        private fun channel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Songs kept on this phone", NotificationManager.IMPORTANCE_LOW))
        }

        /** "Keeping songs on this phone", how many are left, and the one being fetched as a bar. */
        fun notification(context: Context, index: KeptIndex): Notification {
            val fetching = index.songs.values.firstOrNull { it.state == KeptState.Fetching }
            val left = index.waiting
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val b = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_roxy_mark)
                .setContentTitle("Keeping songs on this phone")
                .setContentText(keptLine(left, fetching?.track?.title))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
            val size = fetching?.track?.size ?: 0
            if (fetching != null && size > 0) b.setProgress(1000, ((fetching.bytes * 1000) / size).toInt().coerceIn(0, 1000), false)
            else b.setProgress(0, 0, true)
            return b.build()
        }

        /** The notification's line: how many songs are left, and which is being fetched. */
        fun keptLine(left: Int, title: String?): String = when {
            left <= 0 -> "Done"
            title.isNullOrBlank() -> if (left == 1) "1 song left" else "$left songs left"
            left == 1 -> title
            else -> "$title · ${left - 1} more"
        }

        /**
         * A network the songs may be fetched on came (any network, or one not paid for by the
         * byte): what waits is fetched. The video downloads' service listens the same way.
         */
        fun followNetworks(context: Context, kept: KeptSongs) {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            runCatching {
                cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { main.post { kept.work() } }
                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) main.post { kept.work() }
                    }
                })
            }.onFailure { Timber.w(it, "music: the kept songs' network callback") }
        }
    }
}
