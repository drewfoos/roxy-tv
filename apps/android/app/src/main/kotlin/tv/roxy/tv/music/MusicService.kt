package tv.roxy.tv.music

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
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
    private var reports: PlayReports? = null
    private val main = Handler(Looper.getMainLooper())

    /** When the song was last seen playing (elapsed real time), for adding up what was heard; 0 while it does not play. */
    private var heardFrom = 0L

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

                // "Resume" from the system's own controls after a restart, or a headset's play
                // button with the app closed: the queue that was kept, where it stood.
                override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val kept = app.musicPlayer.keptItems() ?: return Futures.immediateFailedFuture(UnsupportedOperationException("no queue was kept"))
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(kept.first, kept.second, kept.third))
                }
            })
            .build()

        // What is heard is told to the server: listens, and what plays now (Reports.kt).
        val told = PlayReports(
            app.scope, app.listens, profile = { app.prefs.session.value.profileId }, sendListens = app::sendListens,
            sendPlaying = { id, state, at, name, seq -> app.api.music.playing(id, state, at, name, seq) },
        )
        reports = told
        app.sendListens()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                addHeard(player)
                if (item != null) told.started(item.mediaId, player.currentPosition, player.isPlaying)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                addHeard(player)
                heardFrom = if (isPlaying) SystemClock.elapsedRealtime() else 0L
                told.playing(isPlaying, player.currentPosition)
                main.removeCallbacks(everySecond)
                if (isPlaying) main.postDelayed(everySecond, 1000)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (timeline.isEmpty) told.stopped()
            }
        })

        // A song the player gave up on (Recovery.kt): tried again, passed over, or the end.
        val recovery = Recovery()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) recovery.played() }

            override fun onPlayerError(error: PlaybackException) {
                val step = recovery.gaveUp(network = networkFault(error.errorCode), hasNext = player.hasNextMediaItem())
                Timber.w("music: the player gave up on a song (%s): %s", error.errorCodeName, step)
                when (step) {
                    Step.TryAgain -> main.postDelayed({ if (session != null && player.playbackState == Player.STATE_IDLE) player.prepare() }, 2_000)
                    Step.NextSong -> { player.seekToNextMediaItem(); player.prepare() }
                    Step.Stop -> Unit
                }
            }
        })

        // Whoever started this service (the app's pages, the system, a headset), the app follows it.
        app.musicPlayer.attach()
    }

    private val everySecond = object : Runnable {
        override fun run() {
            session?.player?.let(::addHeard)
            main.postDelayed(this, 1000)
        }
    }

    /** Adds the time the song has sounded since it was last added up. A gap longer than a few seconds was the phone asleep, not the song playing. */
    private fun addHeard(player: Player) {
        val from = heardFrom
        if (from == 0L) return
        val now = SystemClock.elapsedRealtime()
        heardFrom = now
        reports?.heard((now - from).coerceAtMost(5_000), player.currentPosition, player.duration.takeIf { it != C.TIME_UNSET } ?: 0)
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
        main.removeCallbacks(everySecond)
        reports?.stopped()
        reports = null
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

        /**
         * The network's doing (the song may well play at the next try), as against the
         * song's own (the server says it is gone or will not send it; nothing can read it).
         */
        fun networkFault(errorCode: Int): Boolean = errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED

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
