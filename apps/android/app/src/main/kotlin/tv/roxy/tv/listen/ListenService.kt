package tv.roxy.tv.listen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.MainActivity
import tv.roxy.tv.R
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.CoverLoader
import tv.roxy.tv.music.MusicService

/**
 * Keeps podcasts and audiobooks sounding with the app in the background and the screen off,
 * and puts them into the system's controls (the notification, the lock screen, a headset, a
 * car). It stands beside [ListenPlayer], which plays; the music has a service and a session of
 * its own ([MusicService]), and the one of the two that begins takes the sound from the other.
 */
@OptIn(UnstableApi::class)
class ListenService : MediaSessionService() {
    private var session: MediaSession? = null
    private var following: Job? = null
    private var covers: CoverLoader? = null

    override fun onCreate() {
        super.onCreate()
        val app = RoxyApp.get(this)
        val player = ListenSessionPlayer(app.listen.player, Looper.getMainLooper()) { ListenCovers.uri(packageName, it) }
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // (A notification and a channel of its own: under the music's number the one would take the other's place.)
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).setNotificationId(NOTIFICATION_ID).setChannelId(CHANNEL).setChannelName(R.string.listen_channel).build().apply { setSmallIcon(R.drawable.ic_roxy_mark) },
        )
        session = MediaSession.Builder(this, player).setId("listen")
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    if (MusicService.mayControl(controller.packageName, packageName, trusted = controller.isTrusted || session.isMediaNotificationController(controller))) super.onConnect(session, controller)
                    else MediaSession.ConnectionResult.reject()
            })
            .setSessionActivity(open)
            .setMediaButtonPreferences(buttons())
            .setBitmapLoader(CacheBitmapLoader(CoverLoader(app.api.http, local = { uri -> ListenCovers.keyOf(uri, packageName)?.let(app.listen.copies::cover) }) { uri -> ListenCovers.keyOf(uri, packageName)?.let { app.api.listen.artUrl(it, tv.roxy.tv.music.SESSION_COVER_PX) } }.also { covers = it }))
            .build()
        following = app.scope.launch {
            launch { app.listen.player.state.collect { player.changed() } }
            // (Its place is told along with every change; while it only plays on, the system counts by itself. Now and then it is set right.)
            app.listen.player.state.collectLatest { now -> while (now.playing) { delay(15_000); player.changed() } }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** A headset's Play with the app gone: what was heard last is put back first, so there is something to play. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) RoxyApp.get(this).listen.player.restore()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        following?.cancel()
        following = null
        RoxyApp.get(this).listen.serviceGone()
        session?.run { player.release(); release() }
        session = null
        covers?.close()
        covers = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listening"
        private const val NOTIFICATION_ID = 1002

        /** Ten back and thirty on beside Play, where music has the song before and the one after. */
        fun buttons(): List<CommandButton> = listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10).setDisplayName("10 seconds back").setPlayerCommand(Player.COMMAND_SEEK_BACK).setSlots(CommandButton.SLOT_BACK).build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30).setDisplayName("30 seconds on").setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setSlots(CommandButton.SLOT_FORWARD).build(),
        )

        /** Binds the service, which comes to the front by itself once it sounds. The returned controller holds it until it is released. */
        fun bind(context: Context): ListenableFuture<MediaController> =
            MediaController.Builder(context, SessionToken(context, android.content.ComponentName(context, ListenService::class.java))).buildAsync()

        /** A headset's button handed on to this service (MusicButtonReceiver). */
        fun press(context: Context, button: Intent) {
            runCatching { ContextCompat.startForegroundService(context, Intent(button).setComponent(android.content.ComponentName(context, ListenService::class.java))) }
                .onFailure { Timber.i("listen: the service could not be started by a button (%s)", it.message) }
        }
    }
}
