package tv.roxy.tv.music

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import tv.roxy.tv.MainActivity
import tv.roxy.tv.RoxyApp
import java.io.IOException
import java.util.concurrent.Executors

/**
 * The music's player: a Media3 player behind a media session, in a foreground service, so
 * a song goes on with the app in the background and the screen off, and the system's own
 * controls (the notification, the lock screen, a headset's buttons) work it.
 *
 * Songs are asked for through the app's own HTTP client, so each request carries the
 * sign-in and the profile and goes to whichever of the server's addresses is in use. The
 * player handles audio focus itself (another app's sound pauses or lowers it) and pauses
 * when headphones are pulled.
 *
 * Video stays on libmpv; the app talks to this service only through its session
 * ([MusicPlayer]), as any controller does.
 */
@OptIn(UnstableApi::class)
class MusicService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = RoxyApp.get(this)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(app.api.http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // The song comes over the network: the processor and the Wi-Fi are held while it plays.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            // Covers come from the server and need the sign-in: the session's own loader has none.
            .setBitmapLoader(CacheBitmapLoader(CoverLoader(app.api.http)))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    if (mayControl(controller.packageName, packageName, trusted = controller.isTrusted || session.isMediaNotificationController(controller))) super.onConnect(session, controller)
                    else MediaSession.ConnectionResult.reject().also { Timber.i("music: a controller that is not the system's was turned away (%s)", controller.packageName) }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * The app was swiped away. A song that plays (or is about to: one still loading is not
     * "playing" yet) goes on, which is what the notification is for; a paused or empty
     * player has nothing to stay for.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !staysAfterSwipe(player.playWhenReady, player.mediaItemCount)) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        /**
         * Who may connect to the music's session: the app itself, and what the system
         * vouches for (its notification and lock screen, Bluetooth, a car). Any other app
         * on the phone is turned away: connected, it could read what plays and work the player.
         */
        fun mayControl(controller: String, own: String, trusted: Boolean): Boolean = controller == own || trusted

        /** The service outlives the app's window only for a song that plays or is about to. */
        fun staysAfterSwipe(playWhenReady: Boolean, songs: Int): Boolean = playWhenReady && songs > 0
    }
}

/**
 * Loads a cover for the system's controls through the app's HTTP client (the sign-in goes
 * with it). One at a time, off the main thread; the session keeps the last one itself.
 */
@OptIn(UnstableApi::class)
internal class CoverLoader(private val http: OkHttpClient) : BitmapLoader {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "music-cover").apply { isDaemon = true } }

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load { BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("not a picture") }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = load {
        http.newCall(Request.Builder().url(uri.toString()).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("cover: HTTP ${resp.code}")
            val bytes = resp.body.bytes()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("not a picture")
        }
    }

    private fun load(read: () -> Bitmap): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        worker.execute { runCatching(read).onSuccess { result.set(it) }.onFailure { result.setException(it) } }
        return result
    }
}
