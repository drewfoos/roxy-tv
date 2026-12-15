package tv.roxy.tv.music

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import tv.roxy.tv.MainActivity
import tv.roxy.tv.RoxyApp
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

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
    private var covers: CoverLoader? = null

    /** The server is being asked about a song that failed, or waited for. */
    private var asking: Job? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        val app = RoxyApp.get(this)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(app.api.http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // The song comes over the network: the processor and the Wi-Fi are held while it plays.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Previous, this far into a song, starts the song over (SessionPlayer).
            .setMaxSeekToPreviousPositionMs(RESTART_AFTER_MS)
            .build()

        // What is heard is told to the server: listens, and what plays now (Reports.kt).
        val told = PlayReports(
            app.scope, app.listens, profile = { app.prefs.session.value.profileId }, sendListens = app::sendListens,
            sendPlaying = { id, state, at, name, seq -> app.api.music.playing(id, state, at, name, seq) },
        )
        reports = told
        app.sendListens()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, SessionPlayer(player, restarts = told::restarted))
            .setSessionActivity(open)
            // Covers come from the server and need the sign-in: the session's own loader has none.
            .setBitmapLoader(CacheBitmapLoader(CoverLoader(app.api.http).also { covers = it }))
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

        player.addListener(object : Player.Listener {
            // Another song, or the same one once more (a round of repeat-one): a play of its own.
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (item != null) told.started(item.mediaId, player.currentPosition, player.isPlaying, meant(player), songLength(player.duration, item.mediaMetadata.durationMs))
            }

            // Within one song: it was dragged to another place. Else the song is left where it
            // stood (its end, or the place a skip found it at), before the next one starts.
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION && old.mediaItemIndex == new.mediaItemIndex && old.periodUid == new.periodUid) told.moved(old.positionMs, new.positionMs)
                else told.left(old.positionMs)
            }

            override fun onEvents(p: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) return
                told.state(player.isPlaying, meant(player), player.currentPosition)
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) told.ended(player.currentPosition)
                main.removeCallbacks(everySecond)
                if (ticks(player.isPlaying, meant(player))) main.postDelayed(everySecond, 1000)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (timeline.isEmpty) told.stopped()
            }
        })

        // A song the player gave up on (Recovery.kt): the song, or the server? The server is asked.
        val recovery = Recovery()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                recovery.played()
                asking?.cancel()
                asking = null
                if (app.musicPlayer.note.value == NOTE_SERVER_AWAY) say(null)
            }

            override fun onPlayerError(error: PlaybackException) {
                val index = player.currentMediaItemIndex
                val song = player.currentMediaItem ?: return
                val at = player.currentPosition
                val playing = player.playWhenReady
                Timber.w("music: the player gave up on a song (%s)", error.errorCodeName)
                asking?.cancel()
                asking = app.scope.launch {
                    val there = app.api.reachable()
                    // The listener went on to something else while the server was asked.
                    fun stillThere() = session != null && player.playbackState == Player.STATE_IDLE && player.currentMediaItem?.mediaId == song.mediaId
                    if (!stillThere()) return@launch
                    val next = player.nextMediaItemIndex
                    val step = recovery.gaveUp(index, song.mediaId, at, playing, serverThere = there, hasOther = next != C.INDEX_UNSET && next != index, network = networkFault(error.errorCode))
                    Timber.i("music: the server is %s: %s", if (there) "there" else "away", step::class.simpleName)
                    when (step) {
                        is Step.Wait -> {
                            // Back to where the failing began (songs may have been passed over before the server was known to be away).
                            val to = step.at
                            if (to.index != player.currentMediaItemIndex && to.index < player.mediaItemCount && player.getMediaItemAt(to.index).mediaId == to.id) player.seekTo(to.index, to.positionMs)
                            player.pause()
                            say(NOTE_SERVER_AWAY)
                            var wait = 3_000L
                            while (!app.api.reachable()) {
                                delay(wait)
                                wait = (wait * 2).coerceAtMost(30_000)
                            }
                            say(null)
                            val from = recovery.serverBack() ?: return@launch
                            if (session != null && player.playbackState == Player.STATE_IDLE && player.currentMediaItem?.mediaId == from.id) {
                                player.prepare()
                                player.play()
                            }
                        }
                        Step.TryAgain -> player.prepare()
                        Step.NextSong -> {
                            say(noteCouldNotPlay(song.mediaMetadata.title?.toString()), NOTE_SHOWN_MS)
                            player.seekToNextMediaItem()
                            player.prepare()
                        }
                        Step.Stop -> {
                            // Shown paused, on the song: Play tries it again.
                            say(noteCouldNotPlay(song.mediaMetadata.title?.toString()), NOTE_SHOWN_MS)
                            player.pause()
                        }
                    }
                }
            }
        })

        // Whoever started this service (the app's pages, the system, a headset), the app follows it.
        app.musicPlayer.attach()
    }

    /** While a song sounds or is meant to: has the play earned its listen, and is it time to say again that it plays. */
    private val everySecond = object : Runnable {
        override fun run() {
            session?.player?.let { p -> reports?.tick(p.currentPosition, songLength(p.duration, p.mediaMetadata.durationMs)) }
            main.postDelayed(this, 1000)
        }
    }

    /** Tells the listener [text] (null: nothing more), for [forMs] or until something else is said. */
    private fun say(text: String?, forMs: Long = 0) {
        val player = RoxyApp.get(this).musicPlayer
        main.removeCallbacks(unsay)
        player.tell(text)
        if (text != null && forMs > 0) main.postDelayed(unsay, forMs)
    }

    private val unsay = Runnable { RoxyApp.get(this).musicPlayer.tell(null) }

    private fun meant(p: Player) = meantToPlay(p.playWhenReady, p.playbackState, suppressed = p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE)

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
        main.removeCallbacks(unsay)
        asking?.cancel()
        asking = null
        RoxyApp.get(this).musicPlayer.tell(null)
        reports?.stopped()
        reports = null
        covers?.close()
        covers = null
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
         * The connection's doing (the song may well play at the next try), as against the
         * song's own (the server says it is gone or will not send it; nothing can read it).
         */
        fun networkFault(errorCode: Int): Boolean = errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED

        /**
         * The song is meant to play: asked to, and neither at the queue's end, given up on,
         * nor held back by the system (a call, another app's sound for a moment). It is what
         * the server is told: a song still being fetched "plays", it is not "paused".
         */
        fun meantToPlay(playWhenReady: Boolean, state: Int, suppressed: Boolean): Boolean =
            playWhenReady && !suppressed && (state == Player.STATE_BUFFERING || state == Player.STATE_READY)

        /**
         * Whether the song is looked at every second: while it sounds, and while it is
         * meant to and does not yet (it is being fetched, the network stalled). The server
         * is told "playing" of such a song, and takes a player that says nothing for 35 s
         * to be paused: looked at only while it sounded, a song that buffered for long
         * fell silent to the server though nobody had paused it.
         */
        fun ticks(sounding: Boolean, meant: Boolean): Boolean = sounding || meant

        /** How long a song is: what the player found out, else what the library says; 0 when neither knows. */
        fun songLength(playerMs: Long, libraryMs: Long?): Long = playerMs.takeIf { it != C.TIME_UNSET && it > 0 } ?: libraryMs?.takeIf { it > 0 } ?: 0

        /**
         * Previous starts the song over once it is [RESTART_AFTER_MS] in, or when no song is
         * before it; sooner, it goes to the song before (the web's rule, and Media3's own).
         */
        fun previousStartsOver(positionMs: Long, hasPrevious: Boolean): Boolean = !hasPrevious || positionMs > RESTART_AFTER_MS

        /** The service outlives the app's window only for a song that plays or is about to. */
        fun staysAfterSwipe(playWhenReady: Boolean, songs: Int): Boolean = playWhenReady && songs > 0
    }
}

/**
 * The player as the session hands it to whatever works it (the app's pages, the
 * notification, a headset), with the one thing Media3 cannot tell by itself: Previous that
 * starts the song over begins a play of its own ([restarts] is told just before), where a
 * drag back to the start is still the play it was.
 */
@OptIn(UnstableApi::class)
internal class SessionPlayer(player: Player, private val restarts: () -> Unit) : ForwardingPlayer(player) {
    override fun seekToPrevious() {
        if (mediaItemCount > 0 && MusicService.previousStartsOver(currentPosition, hasPreviousMediaItem())) restarts()
        super.seekToPrevious()
    }
}

/** A cover is not larger than this as a file: what says it is, is not read to its end. */
const val COVER_MOST_BYTES = 8L * 1024 * 1024

/** A cover is not drawn larger than this (its longer side, in pixels): the system's controls show it far smaller. */
const val COVER_MOST_PX = 1024

/** At most [most] bytes of [source]; more than that is refused, and not read. */
internal fun readAtMost(source: BufferedSource, most: Long): ByteArray {
    if (source.request(most + 1)) throw IOException("cover: larger than $most bytes")
    return source.readByteArray()
}

/**
 * How a picture of [width] by [height] is read so that its longer side is at most [most]:
 * every how-manieth pixel (1: all of them; a power of two, which is what the decoder takes).
 */
fun coverSample(width: Int, height: Int, most: Int): Int {
    var every = 1
    while (maxOf(width, height) / every > most) every *= 2
    return every
}

/**
 * Loads a cover for the system's controls through the app's HTTP client (the sign-in goes
 * with it). One at a time, off the main thread; the session keeps the last one itself.
 *
 * A cover is bounded twice: as a file ([COVER_MOST_BYTES]: an answer that goes on is not
 * read into memory to its end) and as a picture ([COVER_MOST_PX]: a larger one is read
 * at a fraction, not whole and then shrunk). The server sends the width asked for; the
 * bounds are for an answer that is not what was asked.
 *
 * Its thread goes when it has had nothing to load for a while, and with [close]: a thread
 * that waited for ever was one more for every start of the player's service.
 */
@OptIn(UnstableApi::class)
internal class CoverLoader(private val http: OkHttpClient) : BitmapLoader {
    private val worker = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "music-cover").apply { isDaemon = true } }

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load { decode(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = load {
        http.newCall(Request.Builder().url(uri.toString()).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("cover: HTTP ${resp.code}")
            decode(readAtMost(resp.body.source(), COVER_MOST_BYTES))
        }
    }

    /**
     * The service is going: nothing more is loaded, and the thread ends. A cover that was
     * asked for and has not been started is answered now, with a failure: left alone, its
     * asker waited for an answer that nobody was going to give.
     */
    fun close() {
        worker.shutdownNow().forEach { (it as? Load)?.result?.setException(CancellationException("the player's service ended")) }
    }

    /** One cover to load, with the answer its asker waits on. */
    private class Load(val result: SettableFuture<Bitmap>, private val read: () -> Bitmap) : Runnable {
        override fun run() {
            runCatching(read).onSuccess { result.set(it) }.onFailure { result.setException(it) }
        }
    }

    private fun decode(data: ByteArray): Bitmap {
        if (data.size > COVER_MOST_BYTES) throw IOException("cover: larger than $COVER_MOST_BYTES bytes")
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) throw IOException("not a picture")
        val read = BitmapFactory.Options().apply { inSampleSize = coverSample(size.outWidth, size.outHeight, COVER_MOST_PX) }
        return BitmapFactory.decodeByteArray(data, 0, data.size, read) ?: throw IOException("not a picture")
    }

    private fun load(read: () -> Bitmap): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        try {
            worker.execute(Load(result, read))
        } catch (e: RejectedExecutionException) {
            // Asked after close(): an answer, not a crash in whoever asked.
            result.setException(e)
        }
        return result
    }
}
