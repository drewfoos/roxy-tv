package tv.roxy.tv.music

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.MediaMetadata
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
class MusicService : MediaLibraryService() {
    private var session: MediaLibraryService.MediaLibrarySession? = null
    private var reports: PlayReports? = null
    private var covers: CoverLoader? = null

    /** The server is being asked about a song that failed, or waited for. */
    private var asking: Job? = null

    /** The player gave up on its song and stands idle on it; and it waits to try it again ([Step.TryAgain]). */
    private var gaveUp = false
    private var tryingAgain = false

    /** Whether the song that is waited for still comes, and what is done when it does not. */
    private val stall = SongStall(now = android.os.SystemClock::elapsedRealtime)
    private var songStalled: () -> Unit = {}
    private val pace = SongPace(now = android.os.SystemClock::elapsedRealtime)
    /** The song that plays ran dry and comes at this part of its speed. */
    private var songTooSlow: (part: Double) -> Unit = {}

    /** Follows whether the server answers, for what the player says while it is away. */
    private var serverWatch: Job? = null

    /** Follows the videos that take the sound, for music that waits for the server. */
    private var videoWatch: Job? = null

    /** Follows the levelling setting while the service lives. */
    private var levelling: Job? = null
    /** Keeps the heart in the system's controls as the song that plays and its heart are. */
    private var hearting: Job? = null
    private val main = Handler(Looper.getMainLooper())

    /**
     * On a TV the music is paused when the app is left ([WhileOpen]) and when the TV is turned off: a TV that
     * is off falls silent, but its apps go on, and the music played on for nobody, counted as heard, with
     * autoplay for ever (seen 2026-12-29). A phone's music plays on through both.
     */
    private var tvSays: BroadcastReceiver? = null
    private fun onlyWhileTheTvShowsIt(open: WhileOpen) {
        if (!tv.roxy.tv.isTelevision(this)) return
        fun pause(why: String) {
            val player = session?.player ?: return
            if (!player.playWhenReady) return
            Timber.i("music: %s: paused", why)
            player.pause()
        }
        open.left = { pause("the app was left") }
        val told = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> pause("the TV was turned off")
                    Intent.ACTION_DREAMING_STARTED -> open.screensaver(true)
                    Intent.ACTION_DREAMING_STOPPED -> open.screensaver(false)
                }
            }
        }
        val what = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_DREAMING_STARTED); addAction(Intent.ACTION_DREAMING_STOPPED) }
        ContextCompat.registerReceiver(this, told, what, ContextCompat.RECEIVER_NOT_EXPORTED)
        tvSays = told
    }

    override fun onCreate() {
        super.onCreate()
        val app = RoxyApp.get(this)
        onlyWhileTheTvShowsIt(app.whileOpen)
        // Volume levelling: a step over the player's way out, whose factor is the gain of the song that plays (Levelling.kt).
        // Sound is handed on as floats where the decoder gives them: a song of 24 bits keeps its bits (as 16-bit
        // samples, which is what the player hands on otherwise, it lost the lower eight). Measured on the S25 Ultra
        // 2026-12-15 (DecoderCheck.kt): both of its FLAC decoders give the same, right floats.
        // (That was a song of 24 bits. For one of 16 bits the phone's own decoder, asked for floats, hands back half
        // of every block: the song played at twice its speed, in pieces. So a decoder is asked for floats only where
        // the song has more than 16 bits: SongRenderer.)
        var gain: LevelSink? = null
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
                LevelSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams).build()).also { gain = it }

            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: AudioSink, eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                out.add(SongRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink))
            }
        }.setEnableAudioFloatOutput(true)
        // What each opening of a song reads (SongStreams.kt): a song kept on the phone plays from its copy (the
        // server is not asked, there or away); on mobile data a song above the quality chosen for it comes converted;
        // an MP3 comes with its seek table in front.
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        val streams = SongStreams(
            kept = app.keptSongs::file,
            trackOf = { id -> app.musicPlayer.queue.value.entries.firstOrNull { it.track.id == id }?.track },
            metered = { connectivity?.isActiveNetworkMetered == true },
            quality = { app.prefs.musicMobileQuality.value },
            way = { "${tv.roxy.tv.player.StartTimeline.viaOf(app.api.baseUrl)} ${tv.roxy.tv.player.LineMemory.transport(app)}" },
        )
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ResolvingDataSource.Factory(DefaultDataSource.Factory(this, OkHttpDataSource.Factory(songHttp(app.api.http))), streams::resolve)))
            .setLoadControl(songLoadControl(songBufferBytes(getSystemService(android.app.ActivityManager::class.java)?.memoryClass ?: 0)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // The song comes over the network: the processor and the Wi-Fi are held while it plays (only the
            // processor while it and the song after it are copies on the phone: wakeModeFor, below).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Previous, this far into a song, starts the song over (SessionPlayer).
            .setMaxSeekToPreviousPositionMs(RESTART_AFTER_MS)
            .build()

        // What is heard is told to the server: listens, and what plays now (Reports.kt).
        val power = getSystemService(android.os.PowerManager::class.java)
        val told = PlayReports(
            app.scope, app.listens, profile = { app.prefs.session.value.profileId }, login = { loginOf(app.prefs.session.value) }, sendListens = app::sendListens,
            sendPlaying = { id, state, at, name, seq -> app.api.music.playing(id, state, at, name, seq) },
            // With the screen off nobody looks at the phone's music, and each "still playing" wakes its radio: half as often.
            every = { playingEvery(screenOn = power?.isInteractive != false) },
        )
        reports = told
        app.sendListens()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // The library as a tree, for what browses it through the session (a car's screen): music/Browse.kt.
        val tree = Browse(app.api.music)
        val cover = { art: String -> CoverProvider.uri(packageName, art) }
        session = MediaLibraryService.MediaLibrarySession.Builder(this, SessionPlayer(player, restarts = told::restarted, gaveUp = { gaveUp }), object : MediaLibraryService.MediaLibrarySession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    if (mayControl(controller.packageName, packageName, trusted = controller.isTrusted || session.isMediaNotificationController(controller))) {
                        // What is let in may also read covers (CoverProvider).
                        connected = connected + controller.packageName
                        // The heart in the system's controls (the notification, the lock screen, a car) sends a command of its own.
                        MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                            .setAvailableSessionCommands(withHeart(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS))
                            // Shuffle and repeat are the app's queue's (PlayQueue): only the app itself sets them on the player.
                            .setAvailablePlayerCommands(playerCommandsFor(app = controller.packageName == packageName && !session.isMediaNotificationController(controller)))
                            .build()
                    } else MediaSession.ConnectionResult.reject().also { Timber.i("music: a controller that is not the system's was turned away (%s)", controller.packageName) }

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    val now = app.musicPlayer.now.value
                    when (customCommand.customAction) {
                        // The song that plays, liked or not as everywhere else in the app (music/Hearts.kt: shown at once, then told to the server).
                        HEART_COMMAND -> {
                            val track = now.track ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                            // Not saved, it goes back and the app's pages say so; what pressed it (a car, the lock screen) is told too.
                            val want = !app.hearts.isOn("track", track.id, track.favorite)
                            app.hearts.toggle("track", track.id, track.favorite, failed = { e ->
                                this@MusicService.session?.sendError(SessionError(SessionError.ERROR_IO, tv.roxy.tv.data.notSavedWords(heartNotSaved("track", want), e)))
                            })
                        }
                        // Shuffle by the app's queue (PlayQueue), never the player's own: the order on screen is the order that plays.
                        SHUFFLE_COMMAND -> if (now.track != null) app.musicPlayer.shuffle(!now.shuffled) else return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                        else -> return super.onCustomCommand(session, controller, customCommand, args)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
                    connected = session.connectedControllers.filter { it != controller }.map { it.packageName }.toSet()
                    // A browser that comes back later sees the library as it is then.
                    tree.forget()
                }

                override fun onGetLibraryRoot(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
                    Futures.immediateFuture(LibraryResult.ofItem(browseItem(BrowseNode(Browse.ROOT, "Roxy", browsable = true), cover), params))

                override fun onGetChildren(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?) =
                    listed(params, cover) { tree.children(parentId)?.let { pageOf(it, page, pageSize) } }

                // A search is asked for, and its results fetched, in two steps: the browser is told how many there are.
                override fun onSearch(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<Void>> {
                    app.scope.launch {
                        val found = runCatching { tree.search(query).size }.getOrDefault(0)
                        session.notifySearchResultChanged(browser, query, found, params)
                    }
                    return Futures.immediateFuture(LibraryResult.ofVoid())
                }

                override fun onGetSearchResult(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?) =
                    listed(params, cover) { pageOf(tree.search(query), page, pageSize) }

                /**
                 * Songs to play. The app's own pages hand over whole songs (they are in this
                 * process) and are taken at their word. A browser names what was pressed by its
                 * id alone, or says what was asked for aloud: that is looked up in the tree, and
                 * the list the song was in becomes the queue, as a press on a row makes it one.
                 */
                override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    if (mediaItems.all { it.localConfiguration != null }) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
                    val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    app.scope.launch {
                        try {
                            val asked = mediaItems.firstOrNull()
                            val play = when {
                                asked == null -> null
                                asked.mediaId.isNotEmpty() -> tree.play(asked.mediaId)
                                else -> tree.spoken(asked.requestMetadata.searchQuery.orEmpty())
                            }
                            if (play == null) result.setException(IllegalArgumentException("nothing to play for what was asked"))
                            else result.set(MediaSession.MediaItemsWithStartPosition(app.musicPlayer.adopt(play.tracks, play.index, play.from), play.index, 0L))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            result.cancel(false)
                            throw e
                        } catch (e: Exception) {
                            Timber.i("music: what a browser asked to play could not be read (%s)", e.message)
                            result.setException(e)
                        }
                    }
                    return result
                }

                // Songs added to the queue by something that is not the app: only whole songs are
                // taken (the app's own). A browser's ids are for playing a list, not for adding to one.
                override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
                    if (mediaItems.all { it.localConfiguration != null }) Futures.immediateFuture(mediaItems)
                    else Futures.immediateFailedFuture(UnsupportedOperationException("songs are added to the queue from the app"))

                // "Resume" from the system's own controls after a restart, or a headset's play
                // button with the app closed: the queue that was kept, where it stood. Only
                // asked what WOULD play (the system drawing its resume card after a boot), the
                // song it stands on, and nothing is handed out (MusicPlayer.resumeCard).
                override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
                    resumption(app.musicPlayer, isForPlayback)?.let { Futures.immediateFuture(it) } ?: Futures.immediateFailedFuture(UnsupportedOperationException("no queue was kept"))
            })
            .setSessionActivity(open)
            // Previous and next keep their places when there is none (the first or the last song): the phone's controls
            // drew the others into the gap, and the heart and shuffle moved (the owner, on the queue's last song).
            .setSessionExtras(slotsKept())
            // Covers come from the server and need the sign-in: the session's own loader has none.
            // (A queue's song names its picture by the app's own cover address, which a car can read: fetched here from the server it stands for.)
            // A kept song's own cover, kept with it, comes first: the lock screen and a car show it with the server away (OM-4).
            .setBitmapLoader(CacheBitmapLoader(CoverLoader(app.api.http, local = { uri -> CoverProvider.artOf(uri, packageName)?.let { app.keptSongs.extras?.cover(it) } }) { uri -> if (uri.scheme == "content") CoverProvider.artOf(uri, packageName)?.let { app.api.music.artUrl(it, SESSION_COVER_PX) } else uri.toString() }.also { covers = it }))
            .build()

        // The song that plays is turned by its own figure, or by its album's beside another song of that
        // album: looked at when a song starts, when the queue around it changes, and when the setting does.
        // The song that follows it by itself is given its figure ahead: the step takes it at that song's
        // first sample (LevelSink), half a second before the player says the song has begun.
        fun level() {
            val at = player.currentMediaItemIndex
            if (at !in 0 until player.mediaItemCount) return
            fun around(i: Int) = if (i in 0 until player.mediaItemCount) levelOf(player.getMediaItemAt(i)) else null
            fun factorAt(i: Int) = gainFactor(gainFor(levelOf(player.getMediaItemAt(i)), around(i - 1), around(i + 1), mode = app.prefs.musicLevelling.value))
            val after = followingIndex(at, player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }, player.repeatMode == Player.REPEAT_MODE_ONE)
            gain?.level(factorAt(at), after?.takeIf { it in 0 until player.mediaItemCount }?.let(::factorAt))
        }
        // The Wi-Fi is held out of its power saving only for songs that come over it: not for a song and the one after
        // it that both play from their copies on the phone (six-area audit M5: the lock was held for every song).
        fun wake() {
            val at = player.currentMediaItemIndex
            if (at !in 0 until player.mediaItemCount) return
            val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET && it < player.mediaItemCount }
            player.setWakeMode(wakeModeFor(app.keptSongs.file(player.getMediaItemAt(at).mediaId) != null, next?.let { app.keptSongs.file(player.getMediaItemAt(it).mediaId) != null }))
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) wake()
            }
        })
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) { gain?.arrived(); level() }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = level()
            override fun onRepeatModeChanged(repeatMode: Int) = level()
        })
        levelling = app.scope.launch { app.prefs.musicLevelling.collect { level() } }
        // Beside the controls, one on each side so Play stands in the middle (as the owner asked, after YouTube Music's):
        // the heart (the song that plays, filled when it is liked; it changes with the song and a heart pressed anywhere)
        // and shuffle (lit while the queue is shuffled).
        hearting = app.scope.launch {
            combine(app.musicPlayer.now.map { it.track to it.shuffled }.distinctUntilChanged(), app.hearts.version) { (track, shuffled), _ ->
                track?.let { app.hearts.isOn("track", it.id, it.favorite) } to (track?.let { shuffled })
            }
                .distinctUntilChanged()
                .collect { (on, shuffled) -> session?.setMediaButtonPreferences(controlsBeside(on, shuffled)) }
        }

        player.addListener(object : Player.Listener {
            // Another song, or the same one once more (a round of repeat-one): a play of its own.
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (item != null) told.started(item.mediaId, player.currentPosition, player.isPlaying, meant(player), songLength(player.duration, item.mediaMetadata.durationMs))
            }

            // Within one song: it was dragged to another place. Else the song is left where it
            // stood (its end, or the place a skip found it at), before the next one starts.
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                pace.forget()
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
        // (Its clock counts the time the phone sleeps: a window of minutes is minutes of the listener's.)
        val recovery = Recovery(now = android.os.SystemClock::elapsedRealtime)
        // The server back: the next time it goes away, the songs not on the phone that are passed over are said again.
        serverWatch = app.scope.launch { app.server.online.collect { if (it) recovery.serverHere() } }
        // A video opened meanwhile has the sound: the music does not start over it when the server is back.
        videoWatch = app.scope.launch { app.musicPlayer.gaveWay.drop(1).collect { recovery.giveWay() } }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                recovery.played()
                asking?.cancel()
                asking = null
                if (serverNote(app.musicPlayer.note.value)) say(null)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_IDLE) gaveUp = false
            }

            /** The player is paused by what is done here, not by the listener (or a call, or a video). */
            private var waitsHere = false
            private fun pauseHere() { waitsHere = true; player.pause(); waitsHere = false }

            /** The song in the player is fetched, and plays: the music was meant to, or only waited for the server. */
            private fun goOn() {
                player.prepare()
                if (!player.playWhenReady) player.play()
            }

            // Paused while the server was asked, or the song about to be tried again: nothing goes on by itself any more.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Play, with the server believed away: it is looked at now, as a Retry on a page does. (Else the app refused the
                // song's call on its look of up to ten seconds before, and the music began that much after the line was back.)
                if (playWhenReady && !app.server.online.value) app.server.checkSoon()
                if (playWhenReady || waitsHere) return
                recovery.giveWay()
                if (!tryingAgain) return
                asking?.cancel()
                asking = null
                tryingAgain = false
                if (app.musicPlayer.note.value == NOTE_POOR_LINE) say(null)
            }

            override fun onPlayerError(error: PlaybackException) {
                val song = player.currentMediaItem ?: return
                Timber.w("music: the player gave up on a song (%s)", error.errorCodeName)
                // A conversion the server could not make (or not now): the song as it is, from where it stood, as the web does.
                if (conversionRefused(error.errorCode, streams.converted(song.mediaId))) {
                    Timber.i("music: a song's conversion failed; it plays as it is")
                    streams.plainFor(song.mediaId)
                    player.prepare()
                    return
                }
                lookInto(networkFault(error.errorCode))
            }

            /** The player stands idle on a song that failed, or stopped coming ([network]: that is the connection's doing): what now? */
            private fun lookInto(network: Boolean) {
                val song = player.currentMediaItem ?: return
                gaveUp = true
                tryingAgain = false
                // Held back by a call (or another app for a moment), the music is not to begin over it: the song that
                // failed gave the sound up, and one begun now would ask for it anew (MA-5).
                val held = player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
                asking?.cancel()
                // (In a turn of its own of the main thread, never within the player's word of the failure: a server known at once
                // to be gone was dealt with there, where the player tells of a pause only afterwards. pauseHere's was then taken for
                // the listener's, and the music did not go on by itself.)
                asking = app.scope.launch(Dispatchers.Main) {
                    val there = app.server.look()
                    // The listener went on to something else while the server was asked.
                    fun stillThere() = session != null && player.playbackState == Player.STATE_IDLE && player.currentMediaItem?.mediaId == song.mediaId
                    if (!stillThere()) return@launch
                    // (Its place is asked for now: the queue may have been changed around it meanwhile.)
                    val index = player.currentMediaItemIndex
                    val next = player.nextMediaItemIndex
                    // Away: the next song of the queue that is on the phone, which the music goes on to (OM-1).
                    val nextKept = if (there) null else nextKeptIndex(player.mediaItemCount, index, round = player.repeatMode == Player.REPEAT_MODE_ALL) { app.keptSongs.file(player.getMediaItemAt(it).mediaId) != null }
                    // (Paused while the server was asked, by the listener or for a video: it is not meant to play any more.)
                    val step = recovery.gaveUp(index, song.mediaId, player.currentPosition, player.playWhenReady && !held, serverThere = there, hasOther = next != C.INDEX_UNSET && next != index, network = network, nextKept = nextKept)
                    Timber.i("music: the server is %s: %s", if (there) "there" else "away", step) // (its class has no name of its own in a release build)
                    // With no network at all there is no server to blame (OA-6).
                    val hasNetwork = app.server.hasNetwork.value
                    when (step) {
                        is Step.SkipTo -> {
                            // The songs between are not on the phone: on to the next one that is, from its start, still playing.
                            // The queue is not changed: when the server is back, the others play when they come round.
                            if (step.say) say(NOTE_SKIPPING, NOTE_SKIPPING_MS)
                            player.seekTo(step.index, 0)
                            goOn()
                        }
                        is Step.Wait -> {
                            // Back to where the failing began (songs may have been passed over before the server was known to be away).
                            val to = step.at
                            if (to.index != player.currentMediaItemIndex && to.index < player.mediaItemCount && player.getMediaItemAt(to.index).mediaId == to.id) player.seekTo(to.index, to.positionMs)
                            pauseHere()
                            say(noteServerAway(hasNetwork))
                            var wait = 3_000L
                            while (!app.server.look()) {
                                // Too long: it no longer goes on by itself (Recovery.RESUME_WITHIN_MS), and the server is not asked again for it.
                                if (!recovery.stillWaiting()) {
                                    Timber.i("music: the server stayed away; the music waits for Play")
                                    say(noteServerGone(app.server.hasNetwork.value))
                                    return@launch
                                }
                                // (Sooner when the app hears that it is back: a network that came up is looked at at once.)
                                withTimeoutOrNull(wait) { app.server.online.first { it } }
                                wait = (wait * 2).coerceAtMost(30_000)
                            }
                            say(null)
                            recovery.serverBack() ?: return@launch
                            // From where it stood, or on the song the listener went on to meanwhile (Next on the lock screen).
                            if (session != null && player.mediaItemCount > 0 && !player.playWhenReady) {
                                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                                player.play()
                            }
                        }
                        is Step.TryAgain -> {
                            if (step.say) say(NOTE_POOR_LINE)
                            if (step.afterMs > 0) {
                                tryingAgain = true
                                delay(step.afterMs)
                                tryingAgain = false
                            }
                            if (stillThere()) goOn()
                        }
                        Step.NextSong -> {
                            say(noteCouldNotPlay(song.mediaMetadata.title?.toString()), NOTE_SHOWN_MS)
                            player.seekToNextMediaItem()
                            goOn()
                        }
                        Step.Stop -> {
                            // Shown paused, on the song: Play tries it again.
                            say(noteCouldNotPlay(song.mediaMetadata.title?.toString()), NOTE_SHOWN_MS)
                            pauseHere()
                        }
                    }
                }
            }

            init {
                songStalled = {
                    Timber.w("music: a song stopped coming")
                    player.stop()
                    lookInto(network = true)
                }
                songTooSlow = { part ->
                    val id = player.currentMediaItem?.mediaId
                    val before = streams.lighter
                    if (id != null && streams.tooSlow(id, part)) {
                        Timber.i("music: a song comes at %.2f of its speed: it is asked for lighter", part)
                        pace.forget()
                        // (From where it stands: a song stopped keeps its place, and whether it is meant to play.)
                        player.stop()
                        player.prepare()
                        if (!before) say(NOTE_LIGHTER, NOTE_SHOWN_MS)
                    }
                }
            }
        })

        // The music's notification wears Roxy's hat in the status bar (Media3's own play mark stood there).
        setMediaNotificationProvider(androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(tv.roxy.tv.R.drawable.ic_roxy_mark) })

        // Whoever started this service (the app's pages, the system, a headset), the app follows it.
        app.musicPlayer.attach()

        // A bench switch for the sound path, set by hand over adb and by nothing else (DecoderCheck.kt).
        benchSwitch("debug.roxy.flaccheck")?.let { id -> app.scope.launch { DecoderCheck.run(app.api.http, streamUrl(app.api.baseUrl, id), cacheDir) } }
    }

    /** While a song sounds or is meant to: has the play earned its listen, and is it time to say again that it plays. */
    private val everySecond = object : Runnable {
        override fun run() {
            val p = session?.player
            if (p != null) reports?.tick(p.currentPosition, songLength(p.duration, p.mediaMetadata.durationMs))
            main.postDelayed(this, 1000)
            // (Last: what is done about it may end this looking.)
            if (p == null) return
            val waiting = meant(p) && p.playbackState == Player.STATE_BUFFERING
            pace.look(p.currentMediaItem?.mediaId, p.bufferedPosition)
            if (stall.look(waiting, p.currentMediaItem?.mediaId, p.bufferedPosition)) songStalled()
            else if (waiting) pace.part()?.takeIf { it < PACE_ENOUGH }?.let { songTooSlow(it) }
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

    private fun benchSwitch(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
    }.getOrNull()?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }

    private fun meant(p: Player) = meantToPlay(p.playWhenReady, p.playbackState, suppressed = p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibraryService.MediaLibrarySession? = session

    /** A list of the tree as the session answers it: its nodes as media items, "no such node" for null, "could not be read" when the server did not answer. */
    private fun listed(params: MediaLibraryService.LibraryParams?, cover: (String) -> Uri?, read: suspend () -> List<BrowseNode>?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val result = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        RoxyApp.get(this).scope.launch {
            result.set(
                try {
                    read()?.let { nodes -> LibraryResult.ofItemList(nodes.map { browseItem(it, cover) }, params) } ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    result.cancel(false)
                    throw e
                } catch (e: Exception) {
                    Timber.i("music: a list for a browser could not be read (%s)", e.message)
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_IO)
                },
            )
        }
        return result
    }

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
        tvSays?.let { unregisterReceiver(it); RoxyApp.get(this).whileOpen.apply { left = null; screensaver(false) } }
        tvSays = null
        asking?.cancel()
        asking = null
        serverWatch?.cancel()
        serverWatch = null
        videoWatch?.cancel()
        videoWatch = null
        levelling?.cancel()
        levelling = null
        hearting?.cancel()
        hearting = null
        RoxyApp.get(this).musicPlayer.tell(null)
        reports?.stopped()
        reports = null
        covers?.close()
        covers = null
        connected = emptySet()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        /** The session's word to the system's controls: keep previous' and next's places when they cannot be pressed. */
        fun slotsKept(): Bundle = Bundle().apply {
            putBoolean(androidx.media3.session.MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
            putBoolean(androidx.media3.session.MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
        }

        /** What the heart in the system's controls sends. */
        const val HEART_COMMAND = "tv.roxy.music.HEART"

        /** What shuffle in the system's controls sends: the app's queue is shuffled (or not), never the player. */
        const val SHUFFLE_COMMAND = "tv.roxy.music.SHUFFLE"

        /**
         * What a controller may ask of the player: the app itself everything, any other
         * (the system's controls, a car, a watch, the Assistant) all but shuffle and repeat.
         * Those are the app's queue's: the player's own shuffle played another order than
         * the one on screen, and its repeat was not the one the page showed.
         */
        fun playerCommandsFor(app: Boolean): Player.Commands =
            if (app) MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            else MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE).build()

        /** What a controller let in may send: the session's and the library's own, and the heart. */
        fun withHeart(commands: SessionCommands): SessionCommands = commands.buildUpon().add(SessionCommand(HEART_COMMAND, Bundle.EMPTY)).add(SessionCommand(SHUFFLE_COMMAND, Bundle.EMPTY)).build()

        /**
         * The system's controls' buttons beside previous, play and next: the heart first and shuffle second, which the
         * phone's media controls draw on either side (Play in the middle, as YouTube Music's); none with no song.
         */
        fun controlsBeside(liked: Boolean?, shuffled: Boolean?): List<CommandButton> = listOfNotNull(heartButton(liked), shuffleButton(shuffled))

        /** Shuffle for the system's controls, lit while the queue is shuffled ([on]); none with no song. */
        fun shuffleButton(on: Boolean?): CommandButton? = on?.let {
            CommandButton.Builder(if (it) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName(if (it) "Shuffle off" else "Shuffle")
                .setSessionCommand(SessionCommand(SHUFFLE_COMMAND, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()
        }

        /**
         * The heart for the system's controls, for a song that is liked ([on]) or not; none
         * with no song. It goes after previous, play and next (their places are the
         * system's): Android draws it in the notification, on the lock screen and in a car.
         */
        fun heartButton(on: Boolean?): CommandButton? = on?.let {
            CommandButton.Builder(if (it) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (it) "Unlike" else "Like")
                .setSessionCommand(SessionCommand(HEART_COMMAND, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()
        }

        /** The packages now connected to the session: what was let in by [mayControl]. They may read covers (CoverProvider). */
        @Volatile var connected: Set<String> = emptySet()
            private set

        /** The page [page] of [list], [pageSize] to a page, as a browser asks for a long list. */
        fun <T> pageOf(list: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0) return emptyList()
            val from = page.toLong() * pageSize
            return if (from >= list.size) emptyList() else list.subList(from.toInt(), minOf(list.size.toLong(), from + pageSize).toInt())
        }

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

        /**
         * The server answered a song asked for converted with a refusal of its own (it could not
         * convert it, or not now): the song is then fetched as it is. Not the network's doing
         * (that is the server away, or a song to try again).
         */
        fun conversionRefused(errorCode: Int, converted: Boolean): Boolean = converted && errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS

        /** The service outlives the app's window only for a song that plays or is about to. */
        fun staysAfterSwipe(playWhenReady: Boolean, songs: Int): Boolean = playWhenReady && songs > 0

        /**
         * The session's answer to "what would resume": [forPlayback], the kept queue the
         * player is then handed and plays; else (the system drawing its card) only the song
         * it stands on, with nothing handed out. Null: no queue was kept.
         */
        fun resumption(player: MusicPlayer, forPlayback: Boolean): MediaSession.MediaItemsWithStartPosition? =
            if (forPlayback) player.keptItems()?.let { MediaSession.MediaItemsWithStartPosition(it.first, it.second, it.third) }
            else player.resumeCard()?.let { (item, at) -> MediaSession.MediaItemsWithStartPosition(listOf(item), 0, at) }
    }
}

/**
 * A node of the library's tree as the session hands it to a browser: its id (which is all
 * the browser says back when it is pressed), its name and the line under it, its picture
 * where it has one (asked for through [cover]: a browser cannot ask the server), and what
 * it is.
 */
fun browseItem(node: BrowseNode, cover: (String) -> Uri?): MediaItem =
    MediaItem.Builder()
        .setMediaId(node.id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(node.title)
                .setSubtitle(node.subtitle)
                .setArtist(node.subtitle.takeIf { node.kind == BrowseNode.Kind.Song || node.kind == BrowseNode.Kind.Album })
                .setArtworkUri(node.art?.takeIf { it.isNotEmpty() }?.let(cover))
                .setIsBrowsable(node.browsable)
                .setIsPlayable(node.playable)
                .setMediaType(
                    when (node.kind) {
                        BrowseNode.Kind.Song -> MediaMetadata.MEDIA_TYPE_MUSIC
                        BrowseNode.Kind.Album -> MediaMetadata.MEDIA_TYPE_ALBUM
                        BrowseNode.Kind.Artist -> MediaMetadata.MEDIA_TYPE_ARTIST
                        BrowseNode.Kind.Playlist -> MediaMetadata.MEDIA_TYPE_PLAYLIST
                        BrowseNode.Kind.Folder -> MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
                    },
                )
                .build(),
        )
        .build()

/**
 * The player as the session hands it to whatever works it (the app's pages, the
 * notification, a headset), with what Media3 does not do by itself:
 *  - Next and Previous fetch the song they go to where the player had given up on the one
 *    before ([gaveUp]);
 *  - a song started over by Previous, by Next (a queue of one song that repeats) or by its
 *    own row of the queue begins a play of its own ([restarts] is told just before), as the
 *    web's does, where a drag back to the start is still the play it was;
 *  - on the queue's last song with "repeat one" on, Next goes to the first, as the app's own
 *    button does (Media3 has no next song there: a headset's Next did nothing).
 */
@OptIn(UnstableApi::class)
internal class SessionPlayer(player: Player, private val restarts: () -> Unit, private val gaveUp: () -> Boolean = { false }) : ForwardingPlayer(player) {
    /** For each listener, the one that says after it what may be done here ([getAvailableCommands]) and not what the player under this one says. */
    private val told = java.util.concurrent.ConcurrentHashMap<Player.Listener, Player.Listener>()

    override fun seekToPrevious() {
        if (mediaItemCount > 0 && MusicService.previousStartsOver(currentPosition, hasPreviousMediaItem())) restarts()
        other { super.seekToPrevious() }
    }
    override fun seekToNext() = if (wraps()) toTheFirst() else other { super.seekToNext() }
    override fun seekToNextMediaItem() = if (wraps()) toTheFirst() else other { super.seekToNextMediaItem() }
    override fun seekToPreviousMediaItem() = other { super.seekToPreviousMediaItem() }

    /** (A drag is `seekTo(ms)`: this is a song of the queue gone to.) */
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (mediaItemCount > 0 && mediaItemIndex == currentMediaItemIndex && positionMs == 0L) restarts()
        super.seekTo(mediaItemIndex, positionMs)
    }

    /** The last song repeats: there is a next one to press for, though the music does not go to it by itself. */
    private fun wraps() = repeatMode == Player.REPEAT_MODE_ONE && mediaItemCount > 0 && !super.hasNextMediaItem()
    private fun toTheFirst() = other { seekTo(0, 0L) }

    override fun hasNextMediaItem() = super.hasNextMediaItem() || wraps()
    override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().let {
        if (wraps()) it.buildUpon().addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build() else it
    }
    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        told.getOrPut(listener) {
            object : Player.Listener {
                override fun onAvailableCommandsChanged(commands: Player.Commands) = listener.onAvailableCommandsChanged(availableCommands)
            }
        }.let { super.addListener(it) }
    }
    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        told.remove(listener)?.let { super.removeListener(it) }
    }

    /**
     * Another song is gone to. A player that gave up on its song stands idle, and Next only
     * moved it: from the lock screen, a headset or a car nothing was fetched, and the music
     * that was to go on when the server is back never did (music audit 2026-12-27, MA-4). (One
     * that was only handed a queue stays idle until Play: see MusicPlayer.handOver.)
     */
    private fun other(go: () -> Unit) {
        val again = gaveUp() && playbackState == Player.STATE_IDLE
        go()
        if (again && mediaItemCount > 0) prepare()
    }
}

/**
 * The client a song's sound is fetched with: the app's own (its sign-in, its following of
 * the server's addresses, its connections), with a dispatcher of its own. Media3 runs its
 * call through the client's dispatcher, whose six calls a host are the covers' as well
 * (Coil shares the client): with covers answering slowly (a cold cache, Tailscale over
 * mobile data) a song's start waited behind them, 0.6 s behind twelve and 1.6 s behind
 * thirty (six-area audit M6).
 */
fun songHttp(http: OkHttpClient): OkHttpClient = http.newBuilder().dispatcher(okhttp3.Dispatcher()).build()

/** A song is read ahead at least this far before the reading rests (and not further than [SONG_BUFFER_MAX_MS]). */
const val SONG_BUFFER_MIN_MS = 60_000
const val SONG_BUFFER_MAX_MS = 600_000

/**
 * How the player reads ahead: whole songs. Media3's own way for audio read 50 s ahead and
 * then a megabyte at a time as each megabyte played (one burst every 26 s of an MP3, every
 * 3 s of a 24-bit FLAC), with the connection open between and the phone's radio never at
 * rest (six-area audit M5); and stopped at 13 MB whatever the time, 31 s of a 24-bit FLAC.
 * Here it reads on to ten minutes ahead or [bytes] (a song and the ones after it, in one
 * go), rests, and reads again once a minute is left. Time comes before size below the
 * minute, so a 24-bit song never stands on a short read-ahead.
 */
@OptIn(UnstableApi::class)
fun songLoadControl(bytes: Int): androidx.media3.exoplayer.DefaultLoadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
    .setBufferDurationsMs(
        SONG_BUFFER_MIN_MS, SONG_BUFFER_MAX_MS,
        androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS, androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    )
    .setTargetBufferBytes(bytes)
    .setPrioritizeTimeOverSizeThresholds(true)
    .build()

/**
 * How many bytes of songs the player holds read ahead, by how much memory the app may use
 * ([memoryClassMb], ActivityManager.memoryClass): a fifth of it, between 16 and 48 MB (a
 * phone's 256 MB gives 48; a TV of 128 MB 25). Held in the app's own memory while a song is
 * paused, so not more.
 */
fun songBufferBytes(memoryClassMb: Int): Int = ((if (memoryClassMb > 0) memoryClassMb else 160) / 5).coerceIn(16, 48) * 1024 * 1024

/**
 * What the player holds awake while it plays: the processor and the Wi-Fi (out of its
 * power saving) while a song comes over the network; the processor alone while the song
 * that plays ([keptNow]) and the one after it ([keptNext]; null: none) are copies on the
 * phone.
 */
fun wakeModeFor(keptNow: Boolean, keptNext: Boolean?): Int = if (keptNow && keptNext != false) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK

/** The width the picture of the song that plays is asked for at, for the system's own controls (one of the server's widths). */
const val SESSION_COVER_PX = 640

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
internal class CoverLoader(
    private val http: OkHttpClient,
    /** The picture an address stands for as kept on the phone (a kept song's cover: KeptExtras), read in place of the server's. */
    private val local: (Uri) -> java.io.File? = { null },
    /** Where a picture's address is fetched from: itself, unless it is one of the app's own cover addresses, which stand for a picture on the server. Null: no such picture. */
    private val address: (Uri) -> String? = { it.toString() },
) : BitmapLoader {
    private val worker = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "music-cover").apply { isDaemon = true } }

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load { decode(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = load {
        local(uri)?.let { kept -> if (kept.length() in 1..COVER_MOST_BYTES) return@load decode(kept.readBytes()) }
        http.newCall(Request.Builder().url(address(uri) ?: throw IOException("cover: no such picture")).build()).execute().use { resp ->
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
