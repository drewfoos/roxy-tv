package tv.roxy.tv.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import tv.roxy.tv.tv.WatchNext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.SubtitleInfo
import tv.roxy.tv.api.MediaSegment
import tv.roxy.tv.api.subtitleInfos
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.diagnostics.DeviceReport
import tv.roxy.tv.ui.PlayRequest
import tv.roxy.tv.ui.nextEpisodeLookup
import tv.roxy.tv.ui.playRequest

/**
 * One playback: libmpv plus everything the controls need (position, tracks, segments,
 * the next-episode card, progress reports, the stats overlay), independent of where the
 * video is drawn. [PlayerActivity] hosts a session full-screen; the phone's episode page
 * hosts the same session in a 16:9 box that fills the screen when the phone turns. The
 * session is the one player; the hosts only differ in how they answer [Host].
 *
 * Runs on the main thread: [MpvPlayer] posts its listener calls there.
 */
class PlayerSession(
    context: Context,
    private val app: RoxyApp,
    val params: Params,
    hostScope: CoroutineScope,
    var host: Host,
) {
    /**
     * The page's or the activity's context, held weakly (the application's once it is gone): a
     * closed session can be held a while longer by a press handler of its page (L11), and must
     * not hold the activity with it.
     */
    private val contextRef = java.lang.ref.WeakReference(context)
    private val appContext: Context = context.applicationContext
    private val context: Context get() = contextRef.get() ?: appContext

    /**
     * The session's own coroutines: under the host's (so they end with the page or the
     * activity) and ended with the session ([destroy]). Launched on the host's scope itself,
     * the ones that wait for something for as long as they live (the app moving to another
     * address, the server coming back) outlived their session: a TV player that was asked
     * for another title forty times kept forty-one sessions, each with its player, until
     * the activity closed (Kodi audit, 2026-12-19).
     */
    private val scope = CoroutineScope(hostScope.coroutineContext + Job(hostScope.coroutineContext[Job]))
    /** What one playback starts with; the extras of [PlayerActivity.intent] in a bag. */
    data class Params(
        val url: String,
        val title: String,
        /** When Play was pressed (elapsedRealtime), for the start's timing; null: when the player began. */
        val askedAt: Long? = null,
        val subtitleLine: String,
        val itemId: String?,
        val sourceId: String?,
        val startSeconds: Int,
        val local: Boolean,
        val hwdec: String,
        val vo: String,
        val subMode: String,
        val forceSid: Int,
        /** mpv `alang` list (every spelling of each preferred language). */
        val audioLangs: List<String>,
        /** mpv `slang` list. */
        val subLangs: List<String>,
        val anime: Boolean,
        val showStats: Boolean,
        /** The item's saved subtitle choice is "off" (userData.subtitleIndex -1): start without subtitles. */
        val subtitlesOff: Boolean = false,
        /** The item's saved subtitle stream (userData.subtitleIndex > 0): the track it starts on. */
        val subtitleIndex: Int? = null,
        /** The item's saved audio stream: the track it starts on. */
        val audioIndex: Int? = null,
        /** The page was rebuilt with its video paused (Android ended the app meanwhile): it opens paused, where it was. */
        val startPaused: Boolean = false,
    ) {
        companion object {
            fun from(req: PlayRequest, settings: PlayerSettings) = Params(
                url = req.url, title = req.title, subtitleLine = req.subtitleLine, itemId = req.item.id, sourceId = req.sourceId, askedAt = req.askedAt,
                startSeconds = req.startSeconds, local = req.local, hwdec = settings.hwdec, vo = settings.vo, subMode = settings.subMode,
                forceSid = 0, audioLangs = settings.mpvAudioLangs, subLangs = settings.mpvSubLangs, anime = req.item.isAnime, showStats = settings.showStats,
                subtitlesOff = req.item.userData?.subtitleIndex == -1,
                subtitleIndex = req.item.userData?.subtitleIndex?.takeIf { it > 0 },
                audioIndex = req.item.userData?.audioIndex?.takeIf { it > 0 },
            )
        }
    }

    /** What a host (an activity or a page) does for the session. */
    interface Host {
        /** The back arrow / Back key with nothing of the player's own to close. */
        fun back()
        /** The Cast button: the phone opens its "Play on" picker; the TV has none. */
        fun cast() {}
        val pipSupported: Boolean get() = false
        val inPip: Boolean get() = false
        fun enterPip() {}
        /** Playing state changed: the activity keeps its PiP auto-enter in step. */
        fun playingChanged(playing: Boolean) {}
        /** The next episode took over the player (autoplay or Next): a page updates its text. */
        fun nowPlaying(req: PlayRequest) {}
        /** The settings page lost the focus with a video playing: the app is being left (see MainActivity.pipLeaving). */
        fun leaving() {}
        /** Page hosts: null when the player owns the screen; else whether it is fullscreen now. */
        val fullscreen: Boolean? get() = null
        fun toggleFullscreen() {}
        /**
         * The file played to its end and nothing follows it (a film, the last episode):
         * the full-screen player closes, as streaming apps do. A page host keeps its player.
         */
        fun ended() {}
        /** "Go to Details": leave the player for the page of [itemId]'s show (or film). */
        fun openDetails(itemId: String?) { back() }
    }

    /** What the end of a file leads to (see [endAction]). */
    enum class EndAction { PlayNext, Close, WaitForNext, Stay }

    companion object {
        /**
         * At the end of a file: the next episode plays when autoplay is on; with nothing to
         * play (a film, the last episode, offline with the next not downloaded) the player
         * closes. With autoplay off and a next episode the player stays, its card offering
         * it. The next episode is looked up when the file starts; at an end reached before
         * the answer it waits for it, but only [END_WAIT_MS]: a lookup that hangs (network
         * gone) counts as nothing next, so the player still closes instead of holding the
         * last frame for ever.
         */
        fun endAction(autoplay: Boolean, nextKnown: Boolean, hasNext: Boolean, waitedOut: Boolean = false, cardUp: Boolean = true): EndAction = when {
            !nextKnown && waitedOut -> EndAction.Close
            !nextKnown -> EndAction.WaitForNext
            hasNext && autoplay -> EndAction.PlayNext
            // Autoplay off: stay only while the next-episode card offers it. The card is
            // opt-in (and gone once dismissed or in PiP): without it, staying was a frozen
            // last frame.
            hasNext && cardUp -> EndAction.Stay
            else -> EndAction.Close
        }

        /**
         * The position a report carries: the one named, else a seek still loading, else the
         * start position not yet reached, else where the stream was lost ([standsAt], see
         * [PlaybackLifecycle.standsAt]), else mpv's clock (the order the controls show).
         * mpv's clock alone sent the pre-seek position when Back came during a seek's load,
         * or nothing while the file opened.
         */
        fun reportPosition(atSec: Double?, reloadTarget: Double?, pendingStart: Double?, timePos: Double?, standsAt: Double? = null): Double? =
            atSec ?: reloadTarget ?: pendingStart ?: standsAt ?: timePos

        /** The position moved (more than mpv's jitter on a paused frame) since [last]. */
        fun positionMoved(last: Double?, pos: Double): Boolean = last == null || kotlin.math.abs(pos - last) > 0.5

        /** Seconds before the end at which running out of stream counts as the end. */
        const val END_MARGIN_S = 10.0

        /**
         * Running out of stream at [pos] is a dropped connection, not the end: a stream (not
         * a file on disk) well before the end. With no length known it counts as the end.
         * [bytes]: how far the stream was read and its length (mpv's `stream-pos`, `stream-end`;
         * null when not known): a stream read to its last bytes has ended, wherever its clock
         * stands. A file cut short (an interrupted copy, a release cut, a drive error) ends
         * before the length its header says; taken for a dropped connection, it was reopened
         * twelve times over two minutes, each open ending at once at the same byte, then said
         * "keeps failing", and never counted as watched. Kodi decides the end by bytes too.
         */
        fun droppedStream(pos: Double, dur: Double?, fromDisk: Boolean, bytes: Pair<Long, Long>? = null): Boolean =
            !fromDisk && dur != null && pos < dur - END_MARGIN_S && !readToTheEnd(bytes)

        /** Bytes short of a stream's length within which it is read to its end (a demuxer stops a few kilobytes short of a cut file's last byte). */
        const val END_BYTES = 64 * 1024L

        /**
         * The stream was read to its last bytes (see [droppedStream]). Not past them: a seek the
         * server refused leaves mpv with the length of the refusal as the stream's ("11789526 of
         * 86 bytes"), and a jump in a file that was gone played the next episode (2026-12-27).
         */
        fun readToTheEnd(bytes: Pair<Long, Long>?): Boolean =
            bytes != null && bytes.second > END_BYTES && bytes.first in bytes.second - END_BYTES..bytes.second + END_BYTES

        /**
         * Still where the file ended (nothing seeked back since): the same margin the end was
         * taken at. A 2 s margin here, against 10 s for the end, left a player that ended 2-10
         * s early (a transcode a little shorter than the file) waiting for ever.
         */
        fun stillAtEnd(pos: Double?, dur: Double?): Boolean = dur == null || pos == null || pos >= dur - END_MARGIN_S

        private const val AUTO_HIDE_MS = 4000L
        /** How long the end of a file waits for the next-episode lookup before closing. */
        const val END_WAIT_MS = 8_000L
        private const val PROGRESS_INTERVAL_MS = 10_000L
        /** Seconds the next-episode card counts down before it plays (Netflix uses about this). */
        private const val NEXT_COUNTDOWN_S = 15
        /** Waits between reconnect attempts after the stream drops (then it waits for the server). */
        private val RECONNECT_DELAYS_MS = longArrayOf(0, 2_000, 4_000, 8_000, 15_000, 30_000)
        /** A stream asked for again has this long to open before the player says it is still waiting (see watchReload). */
        private const val RELOAD_WAIT_MS = 20_000L
        private const val LOST_CONNECTION = "Lost connection to Roxy. Reconnecting…"
        private const val WAITING_FOR_SERVER = "Can't reach Roxy. Playback resumes when it's back (or press play to retry)."
        /** After a load, a seek or another track the stream fills up first: what it does then says nothing of the link. */
        private const val SETTLE_MS = 5_000L
        /** What the line carries is told from the last seconds: whether what is left of the stream is about to run out, and what it is gone down to. */
        private const val LATELY_MS = 3_000L
        private const val LINE_MS = 8_000L
        /** A stream that began elsewhere than asked is shown where it is after playing this long. */
        private const val PLACE_OWN_MS = 2_000L
        /** How long a seek is shown as made before mpv says so (see [soughtTo]): its core can be busy for most of a second. */
        private const val SOUGHT_MS = 3_000L
        /** mpv is where it was sent when it says a place this near: less than the smallest step (two seconds was taken for made before mpv had heard of it). */
        private const val SOUGHT_WITHIN_S = 1.5
        /** Next is answered by the next one's file within this, or the old one stops: on a fast line nothing stands still in between. */
        private const val NEXT_COMES_MS = 250L
        /** Next again within this of the last time is one press that came twice. */
        private const val NEXT_AGAIN_MS = 700L
        /** How long a press of Next waits for the server where a later episode is on the phone. */
        private const val NEXT_WANTED_MS = 4_000L
        /** What follows could not be found out: asked again after these, then every last one of them. */
        private val NEXT_ASKED_AGAIN_MS = longArrayOf(10_000, 20_000, 40_000, 60_000)
        internal const val FINDING_NEXT = "Finding the next episode…"
        internal const val NEXT_NOT_KNOWN = "Can't reach the server for the next episode"
        internal const val NOTHING_FOLLOWS = "This is the last episode"
        /** Seconds further on than playing brings it: mpv went there by itself (see [farAhead]). */
        private const val JUMP_S = 5.0
        private const val JUMP_STANDS_MS = 400L
        /** A file that is not there any more: its new one is looked for this often, each so long after the last (an import takes the old one away first). */
        private val NEW_FILE_LOOKS_MS = longArrayOf(0, 1_500, 2_500, 4_000, 5_000)
        /**
         * With the final words on screen it is still looked for, this often: the library reads
         * a changed folder once it has been still for half a minute (watchQuiet in the server's
         * library/watch.go), and only an import by the TV or movie manager is told to it at once.
         */
        private const val NEW_FILE_LATER_MS = 5_000L
        private const val NEW_FILE_LATER_LOOKS = 8
        internal const val LOOKING_FOR_NEW_FILE = "This video was changed on the server. Looking for the new file…"
        internal const val IN_THE_NEW_FILE = "This video was replaced on the server. Playing the new file."
        internal const val DOWNLOAD_NOT_PLAYED = "This download can't be played. Playing it from the server."
        internal const val DOWNLOAD_NOT_PLAYED_AWAY = "This download can't be played, and Roxy can't be reached. Delete it and download it again when you are connected."
        /** A stream that is here already takes the film over within this: no spinner for it before. */
        private const val QUIET_MS = 700L
    }

    val player: MpvPlayer
    private val cpu = CpuSampler()
    private val main = Handler(Looper.getMainLooper())
    private val settings = app.prefs.settings.value
    private val isTv = DeviceReport.isTelevision(context)

    var statsLines by mutableStateOf<List<String>>(emptyList()); private set
    var fontLog by mutableStateOf<List<String>>(emptyList()); private set
    var showStats by mutableStateOf(params.showStats); private set
    var osd by mutableStateOf<String?>(null); private set

    /**
     * The picture is on the device's own video hardware (native HDR). The page then gives
     * the video's view the picture's shape ([nativeShape]: nothing but the view places a
     * picture that mpv does not draw) and lays a second surface over it for mpv's
     * subtitles ([MpvPlayer.subtitleSurface]).
     */
    var nativeHdr by mutableStateOf(false); private set
    var nativeShape by mutableStateOf<Pair<Int, Int>?>(null); private set

    /** The file's picture as the server describes it, when it is HDR: it then starts on the native output. */
    private var itemPicture: KnownPicture? = null
    /** The picture is decoded in software (see needsSoftwareDecoding): every load of the file is. */
    private var itemSoftware = false
    /** The rate the server worked out for the display, and whether the file has no one rate (see frameRateHint). */
    private var itemDisplayRate: Double? = null
    private var itemVariableRate = false
    /** The server says the file ends before its header does: where it really ends, in seconds. */
    private var playableSec: Double? = null
    /** Where a file cut short ended (read to its last byte before its header's length): its end from then on. */
    private var cutEnd: Double? = null
    /** The quality was put in place for an interlaced file (see interlacedStandIn): the next file starts from Original again. */
    private var interlacedStandInUsed = false
    /** The conversion this file is shown as in place of itself, for its picture's sake; null for nearly every file. */
    private var itemStandIn: QualityOption? = null

    /** mpv gave that second surface up: the page takes it away (until another file plays). */
    var subtitleSurfaceRefused by mutableStateOf(false); private set
    private var osdJob: Job? = null
    var ui by mutableStateOf(PlayerUiState()); private set
    /** Where the playhead is, apart from [ui]: it moves twice a second, the rest seldom (see [PlayerPosition]). */
    var position by mutableStateOf(PlayerPosition()); private set

    /** How this session's first start went: Playing once frames are really being shown. */
    enum class StartState { Loading, Playing, Failed }
    /**
     * Loading until the file has loaded and two progress ticks in a row show the clock
     * moving at playback speed (a seek's jump does not count), then Playing; Failed when the
     * first load fails. "Play on" acknowledges a handover only on Playing (RemotePlay).
     *
     * Known limit: "frames shown" is read from the playback clock, which audio alone also
     * moves. A file whose video this device cannot decode but whose audio plays counts as
     * Playing. Left that way on purpose: audio-only playback is legitimate once music is
     * supported, so a "no video" check would have to tell the two apart first.
     */
    val startState = kotlinx.coroutines.flow.MutableStateFlow(StartState.Loading)
    private var startProbeSec: Double? = null // last tick's position once the file loaded
    var controlsVisible by mutableStateOf(controlsAtStart(host.fullscreen)); private set
    var sheet by mutableStateOf(Sheet.None)
    private var hideJob: Job? = null
    var trickplay by mutableStateOf<TrickplayPreview?>(null); private set

    /** The previews of the file that plays now; the ones of the file before let what they kept go. */
    private fun previewsOf(next: TrickplayPreview?) {
        trickplay?.takeIf { it !== next }?.close()
        trickplay = next
    }
    var doubleTapFlash by mutableStateOf(0); private set // -10 / +10 while the ripple shows
    private var flashJob: Job? = null
    private var lastSid = 0
    private var autoSkip = false
    private var segments: List<MediaSegment> = emptyList()
    /** The file's chapters as the player offers them (see [Chapters]). */
    private var chapters: List<ChapterMark> = emptyList()
    /** Segments auto-skipped this playback, by type and start (an episode can have two of a type). */
    private val skipped = HashSet<String>()
    private fun segKey(s: MediaSegment) = "${s.type}@${s.startSec}"
    /** The controls looked at again at a segment's start (see AutoSkip): the skip is made there. */
    private val skipAtStart = Runnable { if (!destroyed) refreshUi() }
    var title = params.title; private set
    var subtitleLine = params.subtitleLine; private set
    val hwdec = params.hwdec
    val vo = params.vo
    var itemId: String? = params.itemId; private set
    private var sourceId: String? = params.sourceId
    private var local = params.local

    // Quality: Original plays the file; a preset plays a server transcode of it. The choice
    // holds for the rest of this playback, next episodes included (downloads always play
    // their own file). A transcode is a live stream with no byte ranges: mpv can seek only
    // inside what it has buffered, so any other seek restarts the stream at the target.
    private var quality: QualityOption = QualityOption.Original
    /** True while [quality] came from the settings: a file a little past it plays as it is too (see [worthTranscoding]). */
    private var qualityFromSettings = true
    /**
     * Too slow a link steps the quality down to one it has room for (see [watchLink],
     * [SlowLink]), until the viewer picks a quality in the menu: what they pick is what plays.
     */
    private var autoQuality = true
    /** A change of quality on its way: [url] is opened beside what plays, null until it was asked for (see [ChangeOver]). */
    private class Coming(val quality: QualityOption, val words: String?, /** Only tried (Auto, on its way up): nothing is seen or said of it unless it comes in fast enough. */ val trial: Trial? = null, /** The line is too slow for what plays. */ val down: Boolean = false) {
        var over: ChangeOver? = null
        var url: String? = null
        var askedMs = 0L
        var came = false
    }
    private var coming: Coming? = null
    /** The one on its way that was chosen, not one Auto only tries. */
    private val chosenComing: Coming? get() = coming?.takeIf { it.trial == null }
    private var comingLook: Job? = null
    /** When the stream that is opening was asked for (0: none), and what the last one took from there to open: how long the next change is given. */
    private var openAskedMs = 0L
    private var openTookMs: Long? = null
    /** Until then (elapsedRealtime) no spinner is shown for the stream that takes over (see [goOnWith]). */
    private var quietUntil = 0L
    /** The subtitle file (the server's number) that was shown when the stream changed under it: shown again before any other is looked at. */
    private var besideShown: Int? = null
    private val slowLink = SlowLink()
    private val lineRate = LineRate()
    /** Auto is what was chosen, in the settings or the menu: what plays is the line's to say (see [AutoQuality]). */
    private var auto = false
    private var up = AutoUp(guess = false)
    private val lines by lazy { LineMemory(app.getSharedPreferences("roxy-lines", Context.MODE_PRIVATE)) }
    /** The most that was noted of the line since it is measured, in kb/s. */
    private var lineNoted = 0
    /** Until then (elapsedRealtime) the stream is filling up after a load, a seek or another track (see SETTLE_MS). */
    private var settlingUntil = 0L
    /** What the item's file needs of the link, bytes per second (its size over its length); 0 when not known. */
    private var fileBytesPerSec = 0L
    /** The same in kb/s, of a download too: what a conversion of it is weighed against. */
    private var fileKbps = 0
    /** How large the file is, in bytes: another size under the same id is another file (see [anotherFileByNow]). 0 when not known. */
    private var fileSize = 0L
    private var transcoding = false
    /** Where the conversion that was asked for last begins (see [askConversion]): it holds nothing from before that. */
    private var conversionBegins = 0.0
    /**
     * Playing the downloaded file itself. A download at a lower quality is a server
     * transcode (local stays true), so a stream that drops there is a lost connection
     * to reconnect, not the end of the file.
     */
    private val fromDisk: Boolean get() = local && !transcoding
    /** The server is not answering (away from home, no network): only what is on this device plays. */
    private val serverAway: Boolean get() = !app.server.online.value
    private var directUrl = params.url
    private var sourceHeight = 0
    private var sourceDurationSec: Double? = null
    /** Where a restarted stream will begin; shown as the position until it plays. */
    @Volatile private var reloadTarget: Double? = null

    /**
     * Where a newly loaded file is meant to start, until mpv's clock gets there. mpv reports
     * 0 (or nothing) for a moment before the resume seek lands, and an intro marked from
     * 0:00 then flashed its Skip button on every resume; meanwhile the position shown is
     * the start and no segment is offered.
     */
    @Volatile private var pendingStart: Double? = null

    /**
     * Where the video is, for whoever asks: where the stream that is opening was asked to
     * begin until its picture is there, then mpv's place. mpv says 0:00 of a conversion that
     * has opened and shows nothing yet: a change of quality took the seek bar to the
     * beginning, with the intro's Skip button, and a second change or a stream lost in that
     * moment did begin there (2026-12-26). While there is no stream (lost, waiting for the
     * server, refused) it is where that happened: mpv has no place then, and the bar stood at
     * 0:00 for as long as the server was away. Null when nothing is known.
     */
    private fun place(): Double? = reloadTarget ?: pendingStart ?: life.standsAt ?: soughtTo ?: player.timePosSeconds()

    /**
     * Where the viewer has just sent the picture, until mpv says the same: it hears of a seek
     * a moment after the press, and what it says until then is from before it. The bar went
     * back to where the video was each time it was let go of, for up to half a second. mpv
     * says the new place once it has taken the seek (its picture may be seconds away); one it
     * does not take is forgotten after [SOUGHT_MS].
     */
    @Volatile private var soughtTo: Double? = null
    private var soughtAt = 0L

    /**
     * The viewer went somewhere else before the file was open: mpv takes no seek then, so it is
     * made as soon as it is ([place] has where to), unless the file is asked for only now.
     */
    private var seekOnOpen = false

    /** Where the file that is asked of mpv now begins: where it was meant to, or where the viewer has gone since. */
    private fun begins(at: Double): Double = (place() ?: at).also { seekOnOpen = false }

    /**
     * Where the video was when that was last known, by playing or by being sent there, and when.
     * A stream refused in the middle of a seek (the file gone from the server, the server gone)
     * is the end of the file to mpv: it goes to the last picture there is and says that place, so
     * a jump of the viewer's played the next episode (2026-12-27). See [ranOutAt].
     */
    private var knownAt = 0.0
    private var knownWhen = 0L
    /** A place far ahead of that was first heard of then: believed once it has stood for a while. */
    private var aheadSince = 0L

    private fun known(at: Double) { knownAt = at; knownWhen = SystemClock.elapsedRealtime(); aheadSince = 0L }

    /** [at] is further on than playing can have come since. */
    private fun farAhead(at: Double): Boolean =
        at > knownAt + (SystemClock.elapsedRealtime() - knownWhen) / 1000.0 * maxOf(1.0, player.speed()) + JUMP_S

    private fun hears(at: Double) {
        val now = SystemClock.elapsedRealtime()
        if (!farAhead(at) || (aheadSince != 0L && now - aheadSince >= JUMP_STANDS_MS)) known(at) else if (aheadSince == 0L) aheadSince = now
    }

    /** Where the stream ran out, which mpv says was at [said]: where the video was, when it can only have been sent there by mpv itself. */
    private fun ranOutAt(said: Double, bytes: Pair<Long, Long>?): Double =
        if (fromDisk || readToTheEnd(bytes) || !farAhead(said)) said
        else knownAt.also { Timber.w("mpv is at %.1f s, the video was at %.1f s: the stream was refused, this is not its end", said, it) }

    /** The stream that opens next was asked to begin at [at]: the place until it is there (see [place]). Its number (see [decided]). */
    private fun opensAt(at: Double): Int {
        reloadTarget = at; pendingStart = null; soughtTo = null; seekOnOpen = false
        known(at)
        player.forgetComing()
        return ++decided
    }

    /**
     * Counts the streams decided on: an item's file, another quality, a seek that needs a
     * stream of its own, a reconnect. Most of them wait for an answer of the server first (what
     * the file is, a media token, why it was refused), for seconds over a slow line, and the
     * viewer may have decided on another one by then: whoever waited looks whether its own is
     * still the one, and lets it be otherwise. (Next pressed while the first file's facts were
     * on their way opened the first file again, under the next one's name.)
     */
    private var decided = 0

    /**
     * mpv has begun the stream decided on, and what it says is of that one. It has not while a
     * media token is waited for, or the last file is still being let go: the stream before it
     * may play on, and its clock says nothing of where the next one begins. (Taken for that,
     * the bar went back from where the viewer had just gone, and to 0:00 once the token was
     * there.) Another quality goes on from wherever the picture is by then; a place the viewer
     * went to stays.
     */
    private val mpvHasIt get() = player.lastAskedBegan

    /**
     * The open stream is where it was asked to begin ([want]), or has played on from somewhere
     * else. A conversion never before its first picture: mpv says 0:00 of it, which is near
     * enough to a beginning at 0:02 to be taken for it.
     */
    private fun begunThere(want: Double, timePos: Double): Boolean =
        (startReached(want, timePos, player.startedAtKeyframe) && (!transcoding || timePos > 0.0 || player.begunFor(0))) || player.begunFor(PLACE_OWN_MS)
    @Volatile var destroyed = false; private set

    // Next-episode queue (Netflix): resolved in the background once an episode starts;
    // the card appears at the outro (or the last 15 s) and counts down when autoplay is on.
    private var autoplay = true
    private var skipWindowSec = 20
    private var nextCardEnabled = false
    private var next: PlayRequest? = null
    /** What follows as far as the app knows by itself: Next is offered on it while the server is asked (see [lookUpNext]). */
    private var atHand: tv.roxy.tv.ui.Following? = null
    /** Next was pressed before there was a stream to open: it is gone to as soon as there is (see [wantNext]). */
    private var nextWanted: Job? = null
    /** The video was paused when Next was pressed: a pause since is one of the viewer's, and nothing begins to play over it. */
    private var pausedWhenWanted = false
    private var lookupJob: Job? = null
    /** When this episode was gone to with Next (elapsedRealtime; 0: it was not). */
    private var wentOnAt = 0L
    /**
     * Where the player is with its file: opening (and why), playing, reconnecting, waiting
     * for the server, ended; whether the item's own file has opened; the next-episode lookup.
     * The names below read it (they were flags kept in step by hand; see PlaybackLifecycle).
     */
    private val life = PlaybackLifecycle()
    /** A new stream is on its way: the old one's end events are not the end of this item. */
    private val switching get() = life.switching
    /** mpv still plays the previous episode: its position is not this item's. */
    private val changingItem get() = life.changingItem
    private val reconnecting get() = life.reconnecting
    /** After the quick attempts: paused here until the server answers. */
    private val waitingAt get() = life.waitingAt
    /** This file's end was reported (EOF and END_FILE both arrive at the end). */
    private val endReported get() = life.ended
    // When the position last moved (or tracks were picked), by the monotonic clock: a report's
    // age (see reportProgress). Reset per item.
    private val reporter = ProgressReporter(AppProgressSink(app), ProgressReporter.SendQueue.app(app.scope), monoNow = { android.os.SystemClock.elapsedRealtime() })

    private fun notePosition(pos: Double) = reporter.notePosition(pos)

    private var endWaitJob: Job? = null
    var nextCard by mutableStateOf<NextCard?>(null); private set
    /** A finger looks for a place on the phone's bar. */
    internal val sliding = mutableStateOf(false)
    private var nextCardDismissed = false
    /** Where the segment begins whose Skip the viewer put away (see [putSkipAway]), while the video is inside it. */
    private var skipPutAway: Double? = null
    private var countdownJob: Job? = null
    // The age rating card: what it says, and whether it is up (a few seconds per title).
    private var advisory: Advisory? = null
    private var advisoryUp = false
    private var advisoryJob: kotlinx.coroutines.Job? = null

    // Lost connection: the stream ended (or would not open) well before the end of the file.
    /** Reconnects in a row; reset only once a reopened stream has really played on. */
    private val reconnects = ReconnectBudget()
    private var reconnectJob: Job? = null
    /** After the quick attempts: waits for the server to answer, then reopens at [waitingAt]. */
    private var waitJob: Job? = null

    /**
     * The server answered and would not open the stream (see [afterRefusedOpen]): what the
     * player says, with its button, in place of the controls; null while nothing is refused.
     */
    var refused by mutableStateOf<Refusal?>(null); private set
    /** Times this open was asked again since it last opened (a refusal asked again quietly, a fresh token). */
    private var refusedTries = 0
    private var refusalJob: Job? = null
    /** Whether the host is on screen (see [hostStopped]). */
    private val onScreen = kotlinx.coroutines.flow.MutableStateFlow(true)
    /** Half-second looks made so far (for tests). */
    @Volatile internal var ticks = 0; private set
    /** A stream that stands buffering with nothing else going on: when to ask the server and open it again. */
    private val stallWatch = StallWatch()
    /** Where the read-ahead ended at the stall watch's last look (see [watchStall]). */
    private var stallCacheEnd: Double? = null
    /** The bytes the network has brought this app so far; the same number for ever where Android does not count them. */
    internal var receivedBytes: () -> Long = { android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()) }
    /** Those at the stall watch's last look; -1: not counted yet (Android is asked only while a stream stands). */
    private var stallBytes = -1L
    private var stallShown = false

    /** The viewer's timing offsets, kept on this device (see [Offsets]). */
    private val offsets = OffsetStore.of(context)
    /** The subtitle offset applied: for which title and track ("<item>\u001f<track>"; null: none showing), and how much. */
    private var subOffsetFor: String? = null
    private var subOffsetMs = 0

    // D-pad scrubbing: Left/Right move a preview position (trickplay), one seek on OK.
    private var scrubTarget: Double? = null
    /** The remote goes to the seek bar as the controls come up, whatever else is there (see [showBar]). */
    var onBar by mutableStateOf(false); private set

    /**
     * The viewer's own track picks, carried to the next episode by language and kind (the
     * same mpv id can be a different track there). Null = the policy decides.
     */
    private var subPick: TrackPick? = null
    private var audioPick: TrackPick? = null
    /** The current item was last watched with subtitles off; applies until the viewer picks a track. */
    private var savedSubsOff = params.subtitlesOff
    /** The item's saved subtitle stream: started on unless the viewer picked one in this session. */
    private var savedSubIndex = params.subtitleIndex
    /** The item's saved audio stream: started on unless the viewer picked one in this session. */
    private var savedAudioIndex = params.audioIndex
    /** This item's subtitle streams and container as the server (or the download's snapshot) lists them; empty when unknown. */
    private var itemSubs: List<SubtitleInfo> = emptyList()
    private var itemContainer: String? = null
    /** The file's tracks as the server lists them (null: not known), for the sound of a file come back to from a conversion. */
    private var itemStreams: List<tv.roxy.tv.api.MediaStream>? = null
    /** The item whose sound was last reported, and that sound: what goes on when its file is another one (see [goOnIn]). */
    private var heard: Pair<String, tv.roxy.tv.api.MediaStream>? = null
    /** The playing file's own fonts, in a folder, when it was opened with them apart (Fonts.kt); a reload of it opens the same way. */
    private var itemFonts: String? = null
    /** The fonts the playing file was opened without, on their way behind it (FontStore.ForStart.rest), and whether the line has room for them. */
    private var fontsRest: kotlinx.coroutines.Deferred<java.io.File?>? = null
    private val fontRoom = FontRoom()
    private val roomForFonts: () -> Boolean = { fontRoom.open }
    /** The playing file is opened as the server's view of it for players (see playerViewWanted); a reload of it too. */
    private var itemApart = false
    /** This item's start as it is timed (StartTimeline), until it is said; the position it was last seen at; where it began; whether from the device. */
    private var timeline: StartTimeline? = null
    private var timelineProbe: Double? = null
    private var timelineResume = 0
    private var timelineLocal = false
    /** The subtitle files beside this item's video: added to every load of it (see [addSidecars]). */
    private var itemSidecars: List<Sidecar> = emptyList()
    /** The server's copies of an MP4's own text subtitles: added to every load of the file itself (see [streamCopies]). */
    private var itemCopies: List<Sidecar> = emptyList()
    /** Counts the viewer's own track choices: one made while subtitle files are still being added stands. */
    private var trackChoices = 0
    /** The tracks this item's file was opened on (chosen before the load), for reloads before it played. */
    private var itemPreload = TrackIds(null, null)
    /** The tracks this item's file is playing on (not a transcode's): a reload of the item reopens on them. */
    private var itemTracks: TrackIds? = null

    /**
     * The sound outputs changed while this player is up: a soundbar switched off or on,
     * headphones, another output chosen. What the output takes is looked at again (see
     * [followSoundOutput]), and if it is not what the player was told, the playing file is
     * opened again where it is, so its sound goes out the way that fits the output now.
     * Outputs being plugged and unplugged are reported here; a change of route between
     * outputs that stay plugged in is reported to nobody, so the route itself is looked
     * at while playing ([soundRoute]).
     */
    private val soundDevices = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) = soundWatch.reported(SystemClock.elapsedRealtime())
        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) = soundWatch.reported(SystemClock.elapsedRealtime())
    }
    private val soundWatch = SoundOutputWatch()
    /** Where sound went when it was last looked at (null: the device does not tell). */
    private var soundRoute: String? = null

    private val glue: PlaybackGlue
    private var lastGlueUpdate = 0L
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        // A frame-rate hint switched the TV's mode (or the user did): tell mpv the new rate.
        override fun onDisplayChanged(displayId: Int) {
            if (destroyed) return
            // (The session's context, not the constructor's: this listener must not hold the activity.)
            val fps = DeviceReport.refreshRate(this@PlayerSession.context)
            Timber.i("display now %.3f Hz", fps)
            player.setDisplayFps(fps)
        }
    }

    val actions: PlayerActions

    // Everything the session keeps has its value before the start below, whatever part of this
    // file it belongs to: on a TV the work begun there runs at once, inside the constructor,
    // when nothing has to be waited for (the page that was pressed knew the file already). What
    // stood further down had no value yet, and every play closed the app (TvPlayerKnownFactsTest).

    private var duckJob: Job? = null
    /** mpv's volume as this session last set it (full, or on its way down or up: see [Duck]). */
    private var volume = Duck.FULL
    private var statsJob: Job? = null
    /** The words put up while a stream opens, until it plays. */
    private var saidAsItOpens: String? = null
    private var seekReportJob: Job? = null
    private var reloadWatch: Job? = null

    /** The way to the server, as what it carries is kept by: the kind of its address, and the network under it. (Asked of the app: the page's own context would be held by a closed session.) */
    @androidx.annotation.VisibleForTesting internal var lineWay: () -> String = { "${StartTimeline.viaOf(app.api.baseUrl)} ${LineMemory.transport(app)}" }

    /** What Auto can choose from for this file. */
    private var autoAll: List<AutoQuality.Choice> = emptyList()

    init {
        autoSkip = settings.autoSkip
        autoplay = settings.autoplay
        skipWindowSec = settings.skipWindowSec
        nextCardEnabled = settings.nextCard
        val passthrough = AudioPassthrough.forSetting(context, settings.passthrough)
        player = MpvPlayer(
            context = context,
            options = MpvPlayer.Options(
                hwdec = params.hwdec, vo = params.vo, startSeconds = params.startSeconds, subMode = params.subMode, forceSid = params.forceSid,
                audioLangs = params.audioLangs, subLangs = params.subLangs, anime = params.anime,
                sound = passthrough.output(),
                // Bench switch for measuring the display's queue on a device (six-area audit T6):
                // `adb shell setprop debug.roxy.smooth yes|no` (clear with '""').
                smoothMotion = benchSwitch("debug.roxy.smooth")?.let { it == "yes" } ?: settings.smoothMotion,
                hdrNative = settings.hdrNative,
                hdrDisplay = DeviceReport.hdrDisplay(context),
                tv = isTv,
                lowRam = DeviceReport.lowRam(context),
                verboseLog = params.showStats,
            ),
            fontsDir = app.fontsDir,
            displayRefreshRate = DeviceReport.refreshRate(context),
        )
        // Whether a refused open may mean a server that wants the token in the URL (MpvPlayer.tokenGoesIntoTheUrl).
        player.serverApiLevel = { app.api.serverApiLevel }
        player.listener = object : MpvPlayer.Listener {
            override fun onFileLoaded() {
                // Mid-switch, before the next episode's file was even asked for, a load is the
                // OLD file reopening (passthrough watchdog, token retry): taking it for the new
                // one sent the old file's position under the new item's id.
                val wasReconnecting = reconnecting
                if (!life.fileLoaded()) { Timber.w("old file reloaded during a switch: ignored"); return }
                if (startState.value == StartState.Loading && startProbeSec == null) startProbeSec = player.timePosSeconds() ?: 0.0
                timeline?.let { it.mark("loaded"); if (timelineProbe == null) timelineProbe = player.timePosSeconds() ?: 0.0 }
                if (wasReconnecting || stallShown) flashOsd(null) // ("Lost connection": this one is not)
                saidAsItOpens?.let { flashOsd(it, 5_000); saidAsItOpens = null }
                // Open: whatever was refused before is over.
                refusedTries = 0
                if (refused != null) refused = null
                stallWatch.reset(); stallShown = false
                settlingUntil = SystemClock.elapsedRealtime() + SETTLE_MS
                if (openAskedMs != 0L) { openTookMs = SystemClock.elapsedRealtime() - openAskedMs; openAskedMs = 0L }
                applyTrackPicks()
                addSidecars()
                if (seekOnOpen) { seekOnOpen = false; place()?.let { Timber.i("sent to %.1f s while it opened", it); seekOpen(it) } }
                // Ask the display for the film's rate (24p on a TV that has it): the server's,
                // worked out from the whole file, else mpv's (a conversion: mpv's).
                frameRateHint(if (transcoding) null else itemDisplayRate, itemVariableRate, player.containerFps())?.let { player.hintFrameRate(it) }
                itemId?.let { app.remote.reportState(it, title, 0, false) } // the remote bar shows it at once
                refreshUi(forceGlue = true)
                // The address changed while this was on its way: asked of the old one, it goes
                // on from the new one now (a move is told once, and was passed over then).
                followAddress()
            }

            override fun onEndFile() {
                if (switching || endReported) return // the old file giving way to the next one
                // A stream that ends with an error well before the end of the file (server
                // restarted, connection reset) is a dropped connection, not the end.
                val dur = knownDuration()
                val pos = place() ?: position.positionSec
                if (droppedStream(pos, dur, fromDisk)) {
                    Timber.w("stream closed at %.1f of %.1f s: reconnecting", pos, dur)
                    reconnect(pos)
                    return
                }
                Timber.i("end of file")
                if (life.fileEnded()) reportProgress("end")
                // Ended with an error near the end (no eof-reached follows): still the end.
                atFileEnd()
            }

            override fun onLoadFailed() {
                if (life.oldFileOnItsWay) { Timber.w("the old file did not open; the next one is on its way"); return }
                if (startState.value == StartState.Loading) startState.value = StartState.Failed
                val at = place() ?: 0.0
                if (fromDisk) { downloadDidNotOpen(at); return }
                openFailed(at, player.lastOpenHttpStatus)
            }

            override fun onEofReached() {
                if (switching) return
                handleEof()
            }

            override fun onPauseChanged(paused: Boolean) {
                refreshUi(forceGlue = true)
                // mpv stops by itself where a video is over: that is the end, not a pause. Taken for
                // one, it brought the bar up over the change to the next episode. (Not asked of
                // whether it stands now: this word of it may come after the next file's.)
                if (paused && !player.pauseAsked()) return
                if (paused) showControls() else scheduleHide()
                if (paused && atEnd()) return
                reportProgress(if (paused) "pause" else "resume")
            }

            override fun onBufferingChanged(buffering: Boolean) = refreshUi(forceGlue = true)

            override fun onHdrNative(active: Boolean) {
                nativeHdr = active
                nativeShape = if (active) player.nativeShape else null
                if (!active) subtitleSurfaceRefused = false
            }

            override fun onSubtitleSurfaceRefused() {
                if (subtitleSurfaceRefused) return
                Timber.w("mpv gave the subtitle surface up: taken away")
                subtitleSurfaceRefused = true
                flashOsd("Subtitles cannot be drawn over native HDR on this device. HDR Video: Tone-map shows them.", 7000)
            }

            override fun onNativeHdrFailed(atSec: Double): Boolean {
                flashOsd("This video could not be shown in HDR on this device: it plays tone-mapped.", 7000)
                if (!life.audioOutputReload()) return false
                Timber.i("native HDR output failed: reopening at %.1f s", atSec)
                reopenSameItem(atSec)
                return true
            }

            override fun onConversionPictureBack() = reopenConversionForItsPicture()

            override fun onReadsAgain() { settlingUntil = SystemClock.elapsedRealtime() + SETTLE_MS }

            override fun onPassthroughFailed(atSec: Double): Boolean {
                // Reopened as a reload of this item: done by the player behind the session's
                // back, the old file's end looked like a dropped stream ("Lost connection",
                // reconnects spent) or, with no length known, the end of the episode.
                val at = reloadTarget ?: pendingStart ?: atSec // (a conversion with no sound yet says 0:00)
                if (life.audioOutputReload()) { Timber.i("passthrough failed: reopening at %.1f s", at); reopenSameItem(at) }
                return true
            }
        }
        glue = PlaybackGlue(context, object : PlaybackGlue.Controls {
            override fun play() { if (!commitScrub() && !retryRefused() && !retryAfterGivingUp()) player.setPaused(false); refreshUi(forceGlue = true) }
            override fun pause() { player.setPaused(true); refreshUi(forceGlue = true) }
            override fun seekTo(seconds: Double) = actions.seekTo(seconds)
            override fun seekBy(seconds: Int) = actions.seekBy(seconds)
            override fun next() = playNext()
            override fun stop() { reportProgress("stop"); host.back() }
            override fun duck(on: Boolean) = this@PlayerSession.duck(on)
            override fun isPlaying(): Boolean = !player.isPaused()
            override fun onScreen(): Boolean = onScreen.value
        })
        runCatching { displayManager?.registerDisplayListener(displayListener, main) }
        // (Called once at once with the outputs that are there: nothing has changed then.)
        runCatching { context.getSystemService(android.media.AudioManager::class.java)?.registerAudioDeviceCallback(soundDevices, main) }
        // Bench switch for timing a conversion on a device: `adb shell setprop debug.roxy.quality 480`.
        quality = QualityOption.byKey(benchSwitch("debug.roxy.quality") ?: if (onMeteredNetwork()) settings.qualityMobile else settings.qualityWifi)
        auto = quality.isAuto
        if (params.startPaused) player.startPaused()
        app.fonts.room = roomForFonts // fonts nobody waits for leave the line to this video (FontRoom)
        actions = object : PlayerActions {
            // While waiting for the server, Play means "try now".
            override fun togglePause() { if (!commitScrub() && !retryRefused() && !retryAfterGivingUp()) player.togglePause() }
            override fun seekTo(seconds: Double) {
                cancelScrub()
                // A manual seek backwards into a segment re-arms its auto-skip.
                segments.filter { seconds < it.startSec }.forEach { skipped.remove(segKey(it)) }
                seek(seconds); refreshUi(forceGlue = true)
            }
            override fun seekBy(seconds: Int) { cancelScrub(); seekRelative(seconds); refreshUi(forceGlue = true) }
            override fun scrub(direction: Int, repeat: Int) = this@PlayerSession.scrub(direction, repeat)
            override fun commitScrub(): Boolean = this@PlayerSession.commitScrub()
            override fun showBar() = this@PlayerSession.showBar()
            override fun setQuality(key: String) { changeQuality(QualityOption.byKey(key)) }
            override fun selectSubtitle(id: Int) {
                if (id > 0) lastSid = id
                trackChoices++
                player.setSubtitleTrack(id)
                subPick = pickOf(id, "sub")
                savedSubsOff = false; savedSubIndex = null // the viewer chose: the saved "off" no longer applies
                refreshUi()
            }
            override fun selectAudio(id: Int) {
                trackChoices++
                player.setAudioTrack(id)
                audioPick = pickOf(id, "audio")
                subPick = null // the subtitles follow the audio again (the policy just re-ran)
                savedSubsOff = false; savedSubIndex = null; savedAudioIndex = null
                refreshUi()
            }
            override fun setSpeed(speed: Double) { player.setSpeed(speed); refreshUi(forceGlue = true) }
            override fun toggleMute() { player.setMuted(!player.isMuted()); refreshUi() }
            override fun toggleCaptions() {
                // CC button: off <-> the last chosen track (or the first one).
                val current = player.currentTrackId("sub")
                val target = if (current > 0) { lastSid = current; 0 } else lastSid.takeIf { it > 0 } ?: ui.subtitleTracks.firstOrNull()?.id ?: 0
                trackChoices++
                player.setSubtitleTrack(target)
                subPick = pickOf(target, "sub")
                savedSubsOff = false; savedSubIndex = null
                refreshUi()
            }
            override fun toggleAutoSkip() {
                autoSkip = !autoSkip
                app.scope.launch { app.prefs.saveSettings(app.prefs.settings.value.copy(autoSkip = autoSkip)) }
                refreshUi()
            }
            override fun toggleAutoplay() {
                autoplay = !autoplay
                app.scope.launch { app.prefs.saveSettings(app.prefs.settings.value.copy(autoplay = autoplay)) }
                refreshUi()
            }
            override fun stepAudioDelay(byMs: Int) { player.stepAudioDelay(byMs); refreshUi() }
            override fun resetAudioDelay() { player.resetAudioDelay(); refreshUi() }
            override fun stepSubtitleDelay(byMs: Int) { moveSubtitles(byMs); refreshUi() }
            override fun resetSubtitleDelay() { moveSubtitles(null); refreshUi() }
            override fun toggleFill() { player.setFill(!player.isFill()); refreshUi() }
            override fun enterPip() { host.enterPip() }
            override fun toggleFullscreen() { host.toggleFullscreen() }
            override fun next() { playNext() }
            override fun back() { host.back() }
            override fun cast() { host.cast() }
            override fun openDetails() { reportProgress("stop"); host.openDetails(itemId) }
        }
        // The start, with everything above in place: on a TV it may run here and now.
        prepareAndPlay(params.url, params.sourceId, params.local, params.startSeconds, askedAt = params.askedAt)
        showAdvisory(params.itemId)
        app.remote.activePlayer = this
        app.server.playerActive.value = true
        // The app moved to another of the server's addresses (left the home Wi-Fi, came
        // home): the stream goes with it at once (see AddressFollow, followAddress).
        scope.launch { app.prefs.session.map { it.serverUrl }.distinctUntilChanged().drop(1).collect { followAddress() } }
        // A download playing away from the server knows only the downloaded episodes after
        // it: once the server answers again, ask it what really comes next. Gone, what follows
        // is the next one on the phone, not a stream of a server that is not there.
        scope.launch { app.server.backOnline.drop(1).collect { if (local || next == null) lookUpNextAgain() } }
        scope.launch { app.server.online.drop(1).collect { there -> if (!there && local && next?.local != true) lookUpNextAgain() } }
        // A download that is done, or deleted, while this one plays: the next one was to be
        // streamed though it is on the phone by now, or opened from a file that is gone.
        scope.launch {
            app.downloads.settled.map { d -> d.entries.filterValues { it.isDone }.keys }.distinctUntilChanged().drop(1).collect {
                val n = next
                val here = n != null && app.downloads.localFile(n.item.id) != null
                if (n != null && n.local && !here) next = null
                if (n == null || n.local != here) lookUpNextAgain()
            }
        }

        scheduleHide()

        // Controls state (cheap now: tracks are cached until mpv says they changed), the
        // stats overlay (only while it is on) and periodic progress.
        scope.launch {
            var tick = 0
            while (!destroyed) {
                delay(500)
                // Off screen (the phone's app left with the video paused) nothing here has
                // anything to do: it waited for the page to come back. It asked for frames of
                // a stopped window twice a second and for the sound's route every two (L4).
                if (!onScreen.value) onScreen.first { it }
                tick++
                ticks = tick
                refreshUi()
                watchStall()
                watchLink()
                fontRoom.look(fromDisk, life.phase == PlaybackLifecycle.Phase.Playing && !switching && !reconnecting, player.readAhead(), player.readerIdle())
                // Real playback (not a reconnect or a switch in progress) far enough past the
                // last reconnect: the stream recovered.
                if (!reconnecting && !switching) player.timePosSeconds()?.let { reconnects.progress(it) }
                timelineProbe?.let { prev ->
                    val pos = player.timePosSeconds()
                    if (pos != null) {
                        if (!player.isPaused() && pos - prev in 0.1..2.0) sayStart()
                        if (timeline != null) timelineProbe = pos
                    }
                }
                if (startState.value == StartState.Loading) startProbeSec?.let { prev ->
                    val pos = player.timePosSeconds()
                    if (pos != null) {
                        // Half a second of ticking moves the clock by about that much while
                        // frames play; a seek jumps it further, a stall not at all.
                        if (!player.isPaused() && pos - prev in 0.1..2.0) startState.value = StartState.Playing
                        startProbeSec = pos
                    }
                }
                runCatching { followSoundOutput(tick.toLong()) }
                if (tick % 2 != 0) continue
                if (showStats) readStats()
                if ((tick / 2) % (PROGRESS_INTERVAL_MS / 1000).toInt() == 0 && !player.isPaused()) reportProgress("tick")
            }
        }
    }

    /**
     * The host went off screen (the phone's page stopped: not the floating window, which keeps
     * it started): the half-second looks and the wait for the server rest until [hostStarted].
     * The TV's player closes when it is stopped.
     */
    fun hostStopped() { onScreen.value = false; stopWantingNext() }

    /** The host is on screen again. */
    fun hostStarted() { onScreen.value = true; glue.cameBack() }

    /** The sound down under another app's short sound, or back up: as a ramp, from wherever it is (see [Duck]). */
    private fun duck(on: Boolean) {
        duckJob?.cancel()
        val steps = Duck.ramp(volume, if (on) Duck.LOW else Duck.FULL)
        duckJob = scope.launch { for (v in steps) { volume = v; player.setVolume(v); delay(Duck.STEP_MS) } }
    }

    /**
     * The stats overlay's figures: asked of mpv by a thread that may wait for it (they are
     * not among what mpv reports by itself, and each read waits for mpv's core: read on the
     * main thread, the overlay made every press wait with them), and shown when they are in.
     * One asking at a time: a slow mpv is not asked again before it has answered.
     */
    private fun readStats() {
        if (statsJob?.isActive == true) return
        val cores = Runtime.getRuntime().availableProcessors()
        statsJob = scope.launch {
            val read = withContext(Dispatchers.IO) { runCatching { player.readStats() }.getOrNull() } ?: return@launch
            if (destroyed) return@launch
            // The picture's numbers, then the sound's (what adb was needed for).
            statsLines = read.picture.lines(cpu.sample(), cores) + runCatching { player.soundReport(read.sound) }.getOrDefault(emptyList()) +
                (if (soundWatch.waiting) listOf("  the sound output changed: the file is opened again when it plays") else emptyList())
            fontLog = read.picture.fontLog
        }
    }

    // ---- gestures the surface reports ----

    fun onTap() { if (controlsVisible && sheet == Sheet.None) hideControls() else showControls() }

    fun onDoubleTap(back: Boolean) {
        actions.seekBy(if (back) -10 else 10)
        doubleTapFlash = if (back) -10 else 10
        flashJob?.cancel()
        flashJob = scope.launch { delay(700); doubleTapFlash = 0 }
    }

    fun openSheet(s: Sheet) { cancelScrub(); sheet = s; showControls() }

    /** The stats overlay; mpv logs verbosely only while it is up. */
    fun toggleStats() {
        showStats = !showStats
        player.setVerboseLog(showStats)
    }

    // ---- scrubbing (TV remote) ----

    /**
     * Move the preview position [direction] (-1 / +1) one step; the step grows while the key
     * is held ([repeat] = the key's repeat count): 10 s, then 30 s, then 60 s. The video
     * stands meanwhile and goes nowhere by itself (YouTube's way on a TV): OK or Play goes
     * there, Back goes on from where it was. It used to go there by itself 0.65 s after the
     * last press, which loaded every place somebody stopped to look at on the way.
     */
    fun scrub(direction: Int, repeat: Int) {
        val step = when { repeat < 6 -> 10.0; repeat < 20 -> 30.0; else -> 60.0 }
        val dur = ui.durationSec
        val from = scrubTarget ?: position.positionSec
        var t = (from + direction * step).coerceAtLeast(0.0)
        if (dur > 0) t = t.coerceAtMost((dur - 1.0).coerceAtLeast(0.0))
        scrubTo(t)
    }

    /** The preview goes to [seconds], over the video standing still. (Rewind pressed over an open list: the list gives way, or the video stood behind it with nothing to say why.) */
    private fun scrubTo(seconds: Double) {
        sheet = Sheet.None
        if (scrubTarget == null) player.hold()
        scrubTarget = seconds
        showControls()
        refreshUi()
    }

    /**
     * The remote's next ([by] 1) and previous (-1) chapter: a scrub to its start, so the
     * preview shows its picture and name, a second press goes on from there, and OK goes
     * there. False when the file has no chapters or a list is open (the key is then not the player's).
     */
    fun scrubChapter(by: Int): Boolean {
        if (chapters.isEmpty() || sheet != Sheet.None) return false
        val to = Chapters.step(chapters, scrubTarget ?: position.positionSec, by)
        if (to != null) scrubTo(to.startSec) else showControls()
        return true
    }

    /**
     * To the scrubbed position, playing from there though the video was paused before, and the
     * controls away: the viewer has said where. False when nothing was being scrubbed.
     */
    fun commitScrub(): Boolean {
        val t = scrubTarget ?: return false
        scrubTarget = null
        actions.seekTo(t)
        player.letGo(play = true)
        hideControls()
        return true
    }

    /** The scrub given up: the video goes on from where it stands, as it was. False when there was none. */
    fun cancelScrub(): Boolean {
        if (scrubTarget == null) return false
        scrubTarget = null
        player.letGo()
        refreshUi()
        return true
    }

    /** The place on the bar is being looked for (see [scrub]). */
    val scrubbing: Boolean get() = scrubTarget != null
    /** The television's player: the screen is its own, and a remote works it. */
    private val onTv: Boolean get() = host.fullscreen == null

    /** What Back does now (see [tv.roxy.tv.player.backStep]). */
    internal val backStep: BackStep get() = backStep(
        sheet, controlsVisible, refused = refused != null, scrubbing = scrubbing, cardUp = nextCard != null,
        skipUp = !ui.autoSkip && nextCard == null && ui.offeredSegment(position.positionSec) != null,
    )

    /**
     * Flash the title's age rating and content descriptors for a few seconds once it
     * plays. Episodes take the show's (they carry none); a download uses its snapshot.
     */
    private fun showAdvisory(id: String?) {
        advisoryJob?.cancel()
        advisory = null; advisoryUp = false
        if (id == null) return
        advisoryJob = scope.launch {
            suspend fun lookup(itemId: String): tv.roxy.tv.api.Item? =
                app.downloads.entry(itemId)?.item ?: app.items[itemId] ?: runCatching { app.api.item(itemId) }.getOrNull()
            val item = lookup(id) ?: return@launch
            val show = if (item.officialRating.isNullOrBlank() || item.advisories.isEmpty()) item.seriesId?.let { lookup(it) } else null
            val rating = (item.officialRating?.takeIf { it.isNotBlank() } ?: show?.officialRating)?.takeIf { it.isNotBlank() } ?: return@launch
            val descriptors = item.advisories.ifEmpty { show?.advisories.orEmpty() }
            advisory = Advisory(tv.roxy.tv.ui.phone.ageLabel(rating), descriptors)
            // Wait for the picture, then hold it long enough to read.
            var waited = 0
            while ((player.timePosSeconds() == null || switching) && waited < 40) { delay(250); waited++ }
            // The player opens with its controls up, which would hide the card: start the
            // count once they have gone (or after 20 s, if someone keeps them up).
            waited = 0
            while (controlsVisible && waited < 80) { delay(250); waited++ }
            delay(500)
            advisoryUp = true; refreshUi()
            delay(6_000)
            advisoryUp = false; refreshUi()
        }
    }

    /**
     * Fetch what the server knows about the source (segments, sniffed subtitle languages,
     * trickplay) and start the file. For a download the snapshot answers instead, so
     * playback never waits on the network. Then resolve the episode after this one.
     */
    private fun prepareAndPlay(url: String, sourceId: String?, local: Boolean, start: Int, askedAt: Long? = null) {
        takeComing() // (a quality picked in the last one's last moments is this one's)
        // Timed from the press (the first item) or from now (the next one: its request was
        // made while the last one played), and said to the server once it plays (StartTimeline).
        timeline = StartTimeline(askedAt)
        timelineProbe = null
        // A new file: nothing of the last one's refusal holds.
        refusalJob?.cancel()
        refused = null
        refusedTries = 0
        saidAsItOpens = null
        timelineResume = start
        timelineLocal = local
        directUrl = url
        pendingStart = start.toDouble()
        known(start.toDouble())
        sourceHeight = 0
        itemPicture = null
        itemSoftware = false
        itemDisplayRate = null
        itemVariableRate = false
        itemStandIn = null
        playableSec = null
        cutEnd = null
        // An interlaced file's conversion was for it: the next one plays as chosen.
        if (interlacedStandInUsed) { interlacedStandInUsed = false; quality = QualityOption.Original }
        // (What Auto begins this one with is said once the server has told what the file takes.)
        if (auto) quality = QualityOption.Original
        sourceDurationSec = null
        reloadTarget = null
        soughtTo = null
        seekOnOpen = false
        val mine = ++decided
        transcoding = false
        slowLink.reset()
        fileBytesPerSec = 0
        fileKbps = 0
        fileSize = 0
        // The previous file's sniffed languages name its own track ids; when this file's
        // lookup fails they must not relabel its tracks (and steer the language policy).
        itemSubs = emptyList()
        itemContainer = null
        itemStreams = null
        itemSidecars = emptyList()
        itemCopies = emptyList()
        itemFonts = null
        fontsRest?.cancel(); fontsRest = null
        itemApart = false
        player.subtitleLanguageOverrides = emptyMap()
        player.subtitleCopies = emptyMap()
        player.conversionTracks = null
        itemTracks = null
        itemPreload = TrackIds(null, null)
        val wantTranscode = !local && sourceId != null && (auto || !quality.isOriginal) && app.prefs.session.value.isLoggedIn
        val snapshot = if (local) itemId?.let { app.downloads.entry(it)?.item } else null
        if (snapshot != null) {
            val src = snapshot.primarySource
            segments = src?.segments.orEmpty()
            chapters = Chapters.of(src?.chapters, src?.durationMs?.let { it / 1000.0 })
            // The Quality menu names the file by its resolution ("1080p", "4K") offline too.
            sourceHeight = QualityOption.classHeight(src?.streams)
            sourceDurationSec = src?.durationMs?.let { it / 1000.0 }
            noteVideoFacts(src?.asMediaSource())
            itemSubs = subtitleInfos(src?.streams.orEmpty())
            itemContainer = src?.container
            player.conversionTracks = ConversionTracks.of(src?.streams.orEmpty(), itemSubs, itemContainer)
            // The subtitle files saved with the download: mpv does not find them by their names.
            itemSidecars = localSidecars(url, java.io.File(url).parentFile?.list()?.toList().orEmpty(), itemSubs)
            applyLanguageOverrides()
            // A download as the next episode: without this its load was taken for the old
            // file's and ignored, and the player stayed mid-switch (no progress, Next blocked).
            life.fileRequested()
            itemPreload = preloadTracks(src?.streams.orEmpty())
            itemStreams = src?.streams
            itemPicture = knownPicture(src?.streams)
            timeline?.mark("facts"); timeline?.mark("load")
            // An interlaced download plays as it is: the player cannot deinterlace (see interlacedStandIn).
            if (interlaced(src?.streams?.firstOrNull { it.type == "video" })) Timber.w("interlaced download: played as it is")
            player.play(url, start, sid = itemPreload.sid, aid = itemPreload.aid, sidByPolicy = itemPreload.byPolicy, picture = itemPicture,
                audio = Sound.expected(src?.streams.orEmpty(), itemPreload.aid, params.audioLangs),
                audioTracks = src?.streams?.let { Sound.tracks(it) }, softwareVideo = itemSoftware, resume = true)
            // Is the server there? The Quality menu and "Play on" depend on the answer, and
            // nothing else may ask for a while (reports rest a minute when it is away).
            app.server.checkSoon()
            // Seek previews are a bonus when the server happens to be reachable.
            if (sourceId != null && app.prefs.session.value.isLoggedIn) scope.launch {
                val m = runCatching { app.api.trickplay(sourceId) }.getOrNull()
                if (m != null && m.sheets > 0 && this@PlayerSession.sourceId == sourceId) previewsOf(TrickplayPreview(app.api, sourceId, m))
            }
        } else if (sourceId != null && app.prefs.session.value.isLoggedIn) {
            // What the server knows about the file: skippable segments (intro/outro), its
            // size and length for the Quality menu, and whether a preferred quality helps.
            // The play request read it with the item a moment ago: then nothing is asked,
            // and the file does not wait for an answer.
            val known = app.fetchedSources.take(sourceId)
            val source = if (known != null) kotlinx.coroutines.CompletableDeferred<tv.roxy.tv.api.MediaSource?>(known)
                else scope.async { runCatching { app.api.source(sourceId) }.onFailure { Timber.w(it, "source %s", sourceId) }.getOrNull() }
            Timber.i("file facts for %s: %s", sourceId, if (known != null) "from the play request" else "asked")
            scope.launch {
                val src = source.await() ?: return@launch
                if (this@PlayerSession.sourceId != sourceId) return@launch
                segments = src.segments
                chapters = Chapters.of(src.chapters, src.durationMs?.let { it / 1000.0 })
                segments.forEach { Timber.i("segment %s %.1f-%.1f s (%s)", it.type, it.startSec, it.endSec, it.origin) }
                sourceHeight = QualityOption.classHeight(src.streams)
                sourceDurationSec = src.durationMs?.let { it / 1000.0 }
                noteVideoFacts(src)
                fileBytesPerSec = (sourceKbps(src) * 1000 / 8).toLong()
            }
            // Seek-preview thumbnails: ask once now and, if the server is still generating
            // them (202), a few more times while the episode plays.
            scope.launch {
                repeat(6) { attempt ->
                    val m = runCatching { app.api.trickplay(sourceId) }.getOrNull()
                    if (this@PlayerSession.sourceId != sourceId) return@launch
                    if (m != null && m.sheets > 0) { previewsOf(TrickplayPreview(app.api, sourceId, m)); return@launch }
                    delay(if (attempt == 0) 5_000 else 20_000)
                }
            }
            // Ask the server which language each subtitle track really is (the same source
            // lookup as above), then play.
            scope.launch {
                val src = source.await()
                if (destroyed || this@PlayerSession.sourceId != sourceId) return@launch // (Next was pressed meanwhile)
                timeline?.mark("facts")
                val streams = src?.streams
                // The file's fonts apart (Fonts.kt): fetched (once, by their content) while the
                // rest is worked out, and handed to the player as a folder; the file then skips
                // them. Waited for a few seconds at most: over a slow line the video starts with
                // those that are here, and the rest follow it (fontsFollow). Anything that goes
                // wrong opens it as before, its fonts inside it.
                val fonts = if (src != null && fontsApartWanted(src.container, src.attachments.size, local = false))
                    async { app.fonts.folderFor(sourceId, behind = this@PlayerSession.scope) } else null
                if (streams != null) {
                    val subs = subtitleInfos(streams)
                    subs.forEach { Timber.i("server sub mpvId=%d idx=%d tag=%s detected=%s title=%s", it.mpvId, it.index, it.language, it.detectedLanguage, it.title) }
                    itemSubs = subs
                    itemContainer = source.await()?.container
                    itemStreams = streams
                    player.conversionTracks = ConversionTracks.of(streams, subs, itemContainer)
                    itemSidecars = streamSidecars(app.api.baseUrl, sourceId, subs)
                    // An MP4's own text subtitles from the server's copy (Kodi #31289).
                    itemCopies = streamCopies(app.api.baseUrl, sourceId, subs, itemContainer)
                    player.subtitleCopies = SubtitleCopies.of(itemCopies)
                } else Timber.w("could not fetch subtitle languages for %s", sourceId)
                // An interlaced file opens as a conversion, which deinterlaces it (the player
                // cannot); played as chosen once the viewer picks a quality.
                val byLine = auto && wantTranscode && mine == decided
                if (byLine) {
                    val height = QualityOption.classHeight(streams)
                    val stand = interlacedStandIn(streams?.firstOrNull { it.type == "video" }, QualityOption.Original, height)
                    quality = autoBegins(height, src?.let { sourceKbps(it).toInt() } ?: 0, stand).quality.takeUnless { it == stand } ?: QualityOption.Original
                }
                val asItIs = if (byLine) quality.isOriginal else !wantTranscode || !worthTranscoding(quality, source.await())
                val standIn = if (asItIs && !local && sourceId != null && app.prefs.session.value.isLoggedIn && autoQuality)
                    interlacedStandIn(streams?.firstOrNull { it.type == "video" }, QualityOption.Original, QualityOption.classHeight(streams)) else null
                // A quality from the settings, or picked for the episode before, says "no more
                // than this": a file that takes no more plays as it is.
                val use = standIn != null || !asItIs
                if (wantTranscode && !use && !byLine) Timber.i("preferred quality %s skipped: the file is already smaller", quality.key)
                val mt = if (use) runCatching { app.api.mediaToken(sourceId) }.getOrNull() else null
                // A conversion too: asked for with them apart, it carries none (N1).
                val had = fonts?.await()
                if (destroyed || this@PlayerSession.sourceId != sourceId) return@launch
                itemFonts = had?.dir?.path
                if (had?.rest != null) fontsFollow(sourceId, had.dir.path, had.rest)
                if (itemFonts != null) timeline?.mark("fonts")
                // The server's view of a Matroska file for players, with or without fonts in it (see
                // playerViewWanted): for every open of the file itself, also after a conversion.
                itemApart = src != null && playerViewWanted(src.container, src.attachments.size, fontsHad = itemFonts != null, local = false, transcoded = false)
                // What the file takes of the link, for how far a seek reads back for its subtitles (SubtitlePreroll).
                if (src != null) fileBytesPerSec = (sourceKbps(src) * 1000 / 8).toLong()
                // The original file's numbering; a transcode is opened on mpv's own choice.
                itemPreload = preloadTracks(streams.orEmpty())
                itemPicture = knownPicture(streams)
                if (mine != decided) {
                    // Another stream of it was decided on meanwhile (a quality picked in the menu):
                    // that one plays, and what is known of the file now is for its next open.
                    Timber.i("%s: another stream was asked for meanwhile", sourceId)
                    applyLanguageOverrides()
                    if (life.phase == PlaybackLifecycle.Phase.Playing) addSidecars() // (open already, without them)
                    return@launch
                }
                if (standIn != null) {
                    Timber.i("interlaced video: opened as a conversion at %s, which deinterlaces it", standIn.key)
                    quality = standIn
                    interlacedStandInUsed = true
                }
                // Without a token the file itself plays: it is not a transcode (its track
                // numbers are the file's own, see savedAudioStart / subtitleStart).
                transcoding = use && mt != null
                timeline?.mark("load")
                Timber.i("fonts: %s%s", if (fonts == null) "none apart" else if (itemFonts != null) "apart" else "in the file (not had apart)", if (itemApart && !transcoding) "; opened as the server's view for players" else "")
                applyLanguageOverrides() // numbered as what is about to be opened numbers them
                life.fileRequested()
                // (Where the viewer has gone meanwhile, exactly there.)
                val resume = !seekOnOpen
                val from = begins(start.toDouble())
                openAskedMs = SystemClock.elapsedRealtime()
                if (mt != null) askConversion(sourceId, from, mt)
                else player.play(url, from.toInt(), sid = itemPreload.sid, aid = itemPreload.aid, sidByPolicy = itemPreload.byPolicy, fontsDir = itemFonts,
                    picture = itemPicture, resume = resume,
                    audio = Sound.expected(streams.orEmpty(), itemPreload.aid, params.audioLangs),
                    audioTracks = streams?.let { Sound.tracks(it) }, softwareVideo = itemSoftware, apart = itemApart, bytesPerSec = fileBytesPerSec)
            }
        } else {
            life.fileRequested()
            timeline?.mark("load")
            player.play(url, start)
        }
        // What comes after this one (null for movies and the last episode).
        endWaitJob?.cancel()
        val id = itemId ?: run { life.noLookup(); return }
        lookUpNext(id)
    }

    /** The file is opened with [with], a folder of some of its fonts: the player is given all of them once [rest] has them. */
    private fun fontsFollow(sourceId: String, with: String, rest: kotlinx.coroutines.Deferred<java.io.File?>) {
        fontsRest = rest
        scope.launch {
            val all = rest.await()?.path ?: return@launch
            if (destroyed || this@PlayerSession.sourceId != sourceId || itemFonts != with) return@launch
            itemFonts = all // a reload from here on opens with them all
            player.fontsCame(with, all)
        }
    }

    /** What the server says of the file's picture and length that the player goes by (see the fields they set). */
    private fun noteVideoFacts(src: tv.roxy.tv.api.MediaSource?) {
        val video = src?.streams?.firstOrNull { it.type == "video" }
        itemSoftware = needsSoftwareDecoding(video)
        if (itemSoftware) Timber.i("video %s %s: decoded in software (no hardware decoder can be named for it)", video?.codec, video?.profile)
        itemDisplayRate = video?.displayRate
        itemVariableRate = video?.variableRate == true
        itemStandIn = interlacedStandIn(video, QualityOption.Original, QualityOption.classHeight(src?.streams))
        playableSec = src?.takeIf { it.incomplete }?.playableMs?.let { it / 1000.0 }
        fileKbps = src?.let { sourceKbps(it) }?.toInt() ?: 0
        fileSize = src?.size ?: 0
    }

    /**
     * The sniffed subtitle languages, keyed as the stream about to be opened numbers its
     * tracks: the file, or a transcode of it, which can leave a track out (see [languageOverrides]).
     */
    private fun applyLanguageOverrides() {
        player.subtitleLanguageOverrides = languageOverrides(itemSubs, transcoding, itemContainer)
    }

    /** The tracks to open this item's file on, from the server's stream list (see [preloadSid], [preloadAid]). */
    private fun preloadTracks(streams: List<tv.roxy.tv.api.MediaStream>): TrackIds {
        // The original file's numbering (a transcode is never preselected, see MpvPlayer.play).
        val start = subtitleStart(subPick != null, savedSubsOff, savedSubIndex)
        val plan = sidecarPlan(itemSubs, itemSidecars, subPick, savedSubsOff, savedSubIndex)
        return loadTracks(start, plan, streams, subPick, savedAudioIndex, audioPick, params)
            .also { Timber.i("tracks before the load: sid=%s aid=%s (%s%s)", it.sid ?: "auto", it.aid ?: "auto", start, if (it.byPolicy) ", the policy's" else "") }
    }

    /** A reload of this item (reconnect, quality, passthrough): the tracks it plays on, else those it was opened on. */
    private fun reloadTracks(): TrackIds = itemTracks ?: itemPreload

    /**
     * The picture moves: this start is over, and said to the server (its log, "player start")
     * with how the file was opened, over which address and on what. Once an item.
     */
    private fun sayStart() {
        val tl = timeline ?: return
        timeline = null
        timelineProbe = null
        tl.mark("playing")
        val id = itemId ?: return
        if (!app.prefs.session.value.isLoggedIn) return
        val device = (if (host.fullscreen == null) "tv " else "phone ") + android.os.Build.MODEL
        val r = tl.report(id, StartTimeline.wayOf(timelineLocal, transcoding, itemFonts != null), StartTimeline.viaOf(app.api.baseUrl), device, timelineResume) ?: return
        Timber.i("start: %s", r)
        app.scope.launch { runCatching { app.api.startReport(r) }.onFailure { Timber.i("start not said: %s", it.message) } }
    }

    /**
     * The start did not get to a moving picture: said to the server once, with the refusal's
     * code (or the app's own word for why, "http 503", "away", "local") and its reference, so
     * the owner finds it beside the server's "play refused" line (error audit EC-9).
     */
    private fun sayFailedStart(failed: String, ref: String?) {
        val tl = timeline ?: return
        timeline = null
        timelineProbe = null
        val id = itemId ?: return
        if (!app.prefs.session.value.isLoggedIn) return
        val device = (if (host.fullscreen == null) "tv " else "phone ") + android.os.Build.MODEL
        val r = tl.report(id, StartTimeline.wayOf(timelineLocal, transcoding, itemFonts != null), StartTimeline.viaOf(app.api.baseUrl), device, timelineResume, failed = failed, ref = ref) ?: return
        Timber.i("start failed: %s", r)
        app.scope.launch { runCatching { app.api.startReport(r) }.onFailure { Timber.i("failed start not said: %s", it.message) } }
    }

    /**
     * An open failed at [at] with the server's [status] (mpv's word of its answer), or with
     * none (the connection: nothing answered, or the stream broke). With a status the server
     * is asked why (RoxyApi.whyRefused: a HEAD of the file), and the player does what that
     * says ([afterRefusedOpen]): a refusal is said at once, in words, and never taken for a
     * lost connection; only a server that does not answer is reconnected to and waited for.
     */
    private fun openFailed(at: Double, status: Int?) {
        if (destroyed) return
        letGoOfThePhone()
        if (status == null) { reconnect(at); return }
        // A download playing a lower quality from the server: its own file is right here.
        if (local && transcoding) { backToDownload(at); return }
        refusalJob?.cancel()
        reconnectJob?.cancel()
        waitJob?.cancel()
        val sid = sourceId
        val mine = decided
        refusalJob = scope.launch {
            val asked = if (sid == null) Asked.FileFine else try {
                app.api.whyRefused(sid)?.let { Asked.Refused(it) } ?: Asked.FileFine
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: java.io.IOException) { Asked.Away }
            if (destroyed || mine != decided) return@launch // (another stream was asked for meanwhile: this one is nobody's any more)
            val step = afterRefusedOpen(status, asked, transcoding, refusedTries)
            Timber.w("open refused (http %d) at %.1f s: %s -> %s", status, at, asked, step)
            // A quality asked of a video that was playing, refused for want of a conversion
            // place: the file it played goes on where it was, and says so. It used to stop the
            // video that was playing for a minute of reconnects and a bare "error 503" (PV-23).
            // Auto's first choice is not the viewer's: the file itself plays, and nothing is said.
            if (transcoding && (life.finishedByMovingOn || (auto && !interlacedStandInUsed)) && conversionRefused(step)) {
                val said = !auto || life.finishedByMovingOn
                if (auto) up.failed() else autoQuality = false
                quality = QualityOption.Original
                transcoding = false
                applyLanguageOverrides()
                if (sid != null) app.api.forgetMediaToken(sid)
                val url = if (sid != null) runCatching { app.api.streamUrl(sid, app.api.mediaToken(sid)) }.getOrNull() else null
                if (destroyed || mine != decided) return@launch
                if (url != null) directUrl = url
                reopenSameItem(begins(at))
                if (said) flashOsd(PLAYING_THE_ORIGINAL, 6000)
                refreshUi()
                return@launch
            }
            val stands = begins(at) // (where the viewer went while the server was asked)
            when (step) {
                OpenStep.Away -> reconnect(stands, failedHttp = status)
                is OpenStep.Reopen -> {
                    refusedTries++
                    if (step.freshToken && life.finishedByMovingOn && anotherFileByNow(stands)) return@launch
                    if (!destroyed && mine == decided) reopenAfterRefusal(begins(stands), freshToken = step.freshToken)
                }
                is OpenStep.Wait -> {
                    refusedTries++
                    val waits = opensAt(stands)
                    if (step.words != null) flashOsd(step.words, 0)
                    delay(step.ms)
                    if (destroyed) return@launch
                    if (step.words != null && osd == step.words) flashOsd(null)
                    if (waits != decided) return@launch
                    reopenAfterRefusal(begins(stands), freshToken = false)
                }
                is OpenStep.Refuse -> if (step.refusal.code == "file_gone") lookForTheNewFile(stands, step.refusal) else refuse(stands, step.refusal)
            }
        }
    }

    // ---- the file goes while it plays ----

    /**
     * The server does not have the file any more: this video goes on in the one that took its
     * place (a better copy imported, a file renamed), where it was. An import takes the old
     * file away before the library has the new one, so it is asked for a few times when the
     * video was playing; then [refusal] is what is said.
     */
    private suspend fun lookForTheNewFile(at: Double, refusal: Refusal) {
        val id = itemId
        val gone = sourceId
        if (id == null || !app.prefs.session.value.isLoggedIn) { refuse(at, refusal); return }
        var waits = opensAt(at)
        /** True: it goes on in the new file, or something else was decided on meanwhile. */
        suspend fun found(): Boolean {
            val item = runCatching { app.api.item(id) }.getOrNull()
            if (destroyed || waits != decided) return true // (Next, or another quality, meanwhile)
            val new = item?.primarySource?.takeIf { it.id != gone } ?: return false
            goOnIn(new, item)
            return true
        }
        val played = life.finishedByMovingOn
        for (wait in if (played) NEW_FILE_LOOKS_MS else longArrayOf(0)) {
            if (wait > 0) { flashOsd(LOOKING_FOR_NEW_FILE, 0); delay(wait) }
            if (found()) return
        }
        if (osd == LOOKING_FOR_NEW_FILE) flashOsd(null)
        refuse(begins(at), refusal)
        if (!played) return
        waits = decided
        repeat(NEW_FILE_LATER_LOOKS) {
            delay(NEW_FILE_LATER_MS)
            if (found()) return
        }
    }

    /**
     * The server would not take the media token. It ends one when the file it was for is
     * another one by now (written over, under the same name): that one is read anew, for the
     * tracks and the length known here are the old one's. False: it is the same file.
     */
    private suspend fun anotherFileByNow(at: Double): Boolean {
        val id = itemId ?: return false
        val sid = sourceId ?: return false
        val was = fileSize.takeIf { it > 0 } ?: return false
        val mine = decided
        val item = runCatching { app.api.item(id) }.getOrNull() ?: return false
        if (destroyed || mine != decided) return false
        val now = item.mediaSources.firstOrNull { it.id == sid } ?: return false
        if (now.size == was || now.size == 0L) return false
        opensAt(at)
        app.api.forgetMediaToken(sid)
        goOnIn(now, item)
        return true
    }

    /** This video from [file], another one of it on the server ([item]: as the server has it now), where it is. */
    private suspend fun goOnIn(file: tv.roxy.tv.api.Item.Source, item: tv.roxy.tv.api.Item) {
        Timber.i("the file was replaced on the server: %s (%d bytes) -> %s (%d bytes)", sourceId, fileSize, file.id, file.size)
        val mine = decided
        val token = runCatching { app.api.mediaToken(file.id) }.getOrNull()
        if (destroyed || mine != decided) return
        app.fetchedSources.put(file.asMediaSource())
        // The sound goes on in the language it was in. Not by what is saved: the reports from the
        // old file were read as the new one's numbers (a dub went on in Japanese, 2026-12-28), and
        // the settings may prefer a language the old file had no track of.
        val sameSound = heard?.takeIf { it.first == itemId }?.let { soundLike(it.second, file.streams) }
        sourceId = file.id
        // The choices saved for this video, as the server has carried them over to this file's tracks.
        savedSubsOff = item.userData?.subtitleIndex == -1
        savedSubIndex = item.userData?.subtitleIndex?.takeIf { it > 0 }
        savedAudioIndex = sameSound ?: item.userData?.audioIndex?.takeIf { it > 0 }
        fromTheServer(token, IN_THE_NEW_FILE)
    }

    /** This item's file is prepared and opened from the server as if it were played from here on, where it is. */
    private fun fromTheServer(token: String?, words: String?) {
        val sid = sourceId ?: return
        val at = begins(position.positionSec)
        reconnectJob?.cancel()
        waitJob?.cancel()
        stallWatch.reset()
        stallShown = false
        letComingGo()
        local = false
        segments = emptyList()
        chapters = emptyList()
        previewsOf(null)
        life.reloadStarted(at)
        prepareAndPlay(app.api.streamUrl(sid, token.orEmpty()), sid, false, at.toInt())
        // Said while it opens, and for a moment once it plays.
        flashOsd(words, 0)
        saidAsItOpens = words
        refreshUi(forceGlue = true)
    }

    /** What plays was deleted from the phone. mpv has the file open and plays on; it cannot be opened again. */
    private val leftThePhone: Boolean get() = local && itemId?.let { app.downloads.localFile(it) == null } == true

    /** A download that was deleted, and of which a conversion plays: from here on it is a video of the server's like any other. */
    private fun letGoOfThePhone(): Boolean {
        if (!transcoding || !leftThePhone) return false
        local = false
        // (With no token at hand, or an old one, the first open is refused and gets a fresh one.)
        sourceId?.let { directUrl = app.api.streamUrl(it, app.api.cachedMediaToken(it).orEmpty()) }
        return true
    }

    /** The server's copy in place of a download that is gone or cannot be played ([words]: what is said of it). */
    private fun theServersCopy(at: Double, words: String?) {
        val sid = sourceId ?: return
        life.reloadStarted(at)
        val mine = opensAt(at)
        scope.launch {
            val token = runCatching { app.api.mediaToken(sid) }.getOrNull()
            if (destroyed || mine != decided) return@launch
            fromTheServer(token, words)
        }
    }

    /**
     * mpv could not open the download. The server's copy plays where it can be had (deleted a
     * moment ago, or damaged); it used to be said that it could not be played, over a spinner
     * for ever.
     */
    private fun downloadDidNotOpen(at: Double) {
        life.localFileFailed()
        val gone = leftThePhone
        Timber.w("download did not open at %.1f s (%s)", at, if (gone) "deleted" else "its file is there")
        sayFailedStart("local", null)
        if (gone || (!serverAway && sourceId != null && app.prefs.session.value.isLoggedIn)) { theServersCopy(at, DOWNLOAD_NOT_PLAYED.takeUnless { gone }); return }
        refuse(at, Refusal(tv.roxy.tv.api.ErrorWords(DOWNLOAD_NOT_PLAYED_AWAY), RefusalAction.TryAgain, "local"))
        showControls()
    }

    /** Stopped on [at], saying why ([r]): the controls give way to the words and their button. */
    private fun refuse(at: Double, r: Refusal) {
        reloadTarget = null
        decided++
        life.refused(at)
        cancelScrub()
        player.standStill()
        flashOsd(null)
        refused = r
        sayFailedStart(r.code, r.words.ref)
        refreshUi(forceGlue = true)
    }

    /** The refusal's button: Try again, Sign in (the sign-in page, which says why), or back out of the player. */
    fun refusalAction() {
        val r = refused ?: return
        when (r.action) {
            RefusalAction.TryAgain -> retryRefused()
            RefusalAction.Back -> host.back()
            RefusalAction.SignIn -> {
                // The server's answer has already sent the app to its sign-in as a rule
                // (RoxyApp.onSignedOut); an older server's bare 401 is sent there from here.
                app.scope.launch { if (app.prefs.session.value.isLoggedIn) app.prefs.clearSession(signedOutWhy = r.words.text) }
                host.back()
            }
        }
    }

    /** Try again after a refusal: asked again at once, with a fresh media token. False when nothing was refused. */
    fun retryRefused(): Boolean {
        val r = refused ?: return false
        val at = life.refusedAt ?: return false
        if (r.action != RefusalAction.TryAgain) return true // nothing to ask again: the button goes back or signs in
        refused = null
        refusedTries = 0
        player.setPaused(false) // (asked for by the viewer)
        // (A download that would not open: from the server, or once that is there.)
        if (r.code == "local") theServersCopy(at, null) else reopenAfterRefusal(at, freshToken = true)
        refreshUi(forceGlue = true)
        return true
    }

    /** The refused stream opened again at [at]: the reconnect's way, but no "Lost connection": the server is there. */
    private fun reopenAfterRefusal(at: Double, freshToken: Boolean) {
        if (destroyed) return
        val sid = sourceId
        if (freshToken && sid != null) app.api.forgetMediaToken(sid)
        life.reconnectScheduled(at)
        val mine = opensAt(at)
        player.goOn()
        scope.launch {
            if (destroyed || mine != decided || !life.reopening()) return@launch
            if (transcoding) { restartTranscode(begins(at)); return@launch }
            val url = if (sid != null && !local) runCatching { app.api.streamUrl(sid, app.api.mediaToken(sid)) }.getOrNull() ?: directUrl else directUrl
            if (destroyed || mine != decided) return@launch
            directUrl = url
            playFile(url, begins(at).toInt())
        }
    }

    /**
     * What comes after [id]. What the app knows by itself is taken at once ([atHand]: the
     * show's order as last read, the downloads), so Next is there and works while the server
     * is asked; the server's answer then replaces it. (Next was nothing until the server had
     * sent the whole show again: its button went away at each press of it, for seconds on a
     * slow line, and for episodes on the phone too.) Not answered, it is asked again: a
     * moment without the server at the start was an episode without Next.
     */
    private fun lookUpNext(id: String, asked: Int = 0) {
        life.lookupStarted()
        lookupJob?.cancel()
        atHand = tv.roxy.tv.ui.followingAtHand(app, id)
        lookupJob = scope.launch {
            val known = atHand?.takeIf { it.sure }
            // (The one that follows already, but from the server, where it has come to the phone since: from there.)
            if (known != null && (next?.item?.id != known.item.id || (next?.local != true && app.downloads.localFile(known.item.id) != null))) {
                playRequest(context, known.item, askServer = false).onSuccess { if (itemId == id && !destroyed) nextIs(it.copy(skipped = known.skipped)) }
            }
            val r = nextEpisodeLookup(context, id, have = { next })
            if (itemId != id || destroyed) return@launch
            r.onSuccess { nextIs(it) }.onFailure {
                Timber.w(it, "next episode: could not find out; asking again")
                if (next == null) life.lookupFailed() else life.lookupAnswered()
                if (nextWanted != null && !goWithWhatIsHere()) { stopWantingNext(); flashOsd(NEXT_NOT_KNOWN, 4_000) }
                refreshUi()
                delay(NEXT_ASKED_AGAIN_MS[asked.coerceAtMost(NEXT_ASKED_AGAIN_MS.size - 1)])
                if (!onScreen.value) onScreen.first { it }
                if (itemId == id && !destroyed && !life.ended) lookUpNext(id, asked + 1)
            }
        }
    }

    private fun lookUpNextAgain() {
        val id = itemId ?: return
        // (Also while this one opens: a download done in those seconds was not heard of again.)
        if (!destroyed && !life.ended) lookUpNext(id)
    }

    /** What follows is known: [n], or nothing. */
    private fun nextIs(n: PlayRequest?) {
        val was = next
        next = n
        if (n == null) atHand = null
        life.lookupAnswered()
        if (was?.item?.id != n?.item?.id || was?.local != n?.local) {
            Timber.i("next episode: %s", n?.item?.displayLabel ?: "none")
            // Its fonts fetched while this one plays (when it has read far enough ahead: FontRoom): it then opens at once (Fonts.kt).
            n?.takeIf { !it.local }?.let { req ->
                val s = req.item.mediaSources.firstOrNull { it.id == req.sourceId }
                if (s != null && fontsApartWanted(s.container, s.attachments.size, local = false)) app.scope.launch { app.fonts.fetchAhead(req.sourceId) }
            }
            if (nextCard != null) { if (n == null) { countdownJob?.cancel(); nextCard = null } else nextCard = nextCard?.let { up -> cardOf(n, up.secondsLeft).copy(of = up.of) } }
        }
        refreshUi(forceGlue = true)
        if (nextWanted != null) {
            when {
                n == null -> { stopWantingNext(); flashOsd(NOTHING_FOLLOWS) }
                stillWanted() -> playNext()
                else -> stopWantingNext()
            }
            return
        }
        if (life.stopWaitingForNext()) { endWaitJob?.cancel(); if (stillAtEnd()) atFileEnd() }
    }

    /**
     * Next pressed before there is anything to open: it is gone to as soon as there is, and
     * the player says so meanwhile. A server that does not answer is not waited for past
     * [NEXT_WANTED_MS] where a later episode is on the phone.
     */
    private fun wantNext() {
        if (nextWanted != null || atHand == null) return
        flashOsd(FINDING_NEXT, 0)
        pausedWhenWanted = player.isPaused()
        nextWanted = scope.launch { delay(NEXT_WANTED_MS); if (stillWanted()) goWithWhatIsHere() else stopWantingNext() }
        // (Known to have failed, it is asked again now, not at its next turn.)
        if (life.nextLookup == PlaybackLifecycle.NextLookup.Failed) itemId?.let { lookUpNext(it) }
    }

    private fun stillWanted() = pausedWhenWanted || !player.isPaused()

    private fun stopWantingNext() {
        nextWanted?.cancel(); nextWanted = null
        if (osd == FINDING_NEXT) flashOsd(null)
    }

    /** Goes on to the next episode on the phone, whatever the server may have before it. False: there is none. */
    private fun goWithWhatIsHere(): Boolean {
        val here = atHand?.takeIf { app.downloads.localFile(it.item.id) != null } ?: return false
        val id = itemId
        scope.launch {
            playRequest(context, here.item, askServer = false).onSuccess {
                if (itemId != id || destroyed) return@onSuccess
                next = it.copy(skipped = here.skipped)
                life.lookupAnswered()
                playNext()
            }
        }
        return true
    }

    /** Switch to the resolved next episode on the same player (no restart, no black gap). */
    fun playNext() {
        // On its way to it already: a press that came twice. One that comes later is meant,
        // and goes on to the one after, whether or not this one is open yet. (This episode's
        // own stream being opened again, at another quality or after it was lost, is no reason
        // to stay with it: Next did nothing for as long as that took, and the card stood at 0.)
        if (changingItem && SystemClock.elapsedRealtime() - wentOnAt < NEXT_AGAIN_MS) return
        val req = next ?: return wantNext()
        wentOnAt = SystemClock.elapsedRealtime()
        stopWantingNext()
        cancelScrub()
        countdownJob?.cancel()
        val cardWasUp = nextCard != null
        nextCard = null
        nextCardDismissed = false
        // Moving on from the card or the end, or past where it counts as watched anyway,
        // finishes this one (Netflix): report the last position and mark it watched. Earlier
        // (a skip), it reports where it was left. Not one that never opened (a switch that
        // failed and gave up): skipping past it marked an unwatched episode watched.
        if (life.finishedByMovingOn) {
            val pos = place()
            val outros = segments.filter { it.type == "outro" }.map { it.startSec }
            if (movingOnFinishes(pos, knownDuration(), outros, cardUp = cardWasUp, atEnd = endReported || atEnd())) {
                if (!endReported) reportProgress("end")
                itemId?.let { finished -> markWatched(finished) }
            } else {
                reportProgress("skip")
                // Its launcher row (Watch Next) goes as when it was finished: the next one takes its place.
                itemId?.let { left -> app.scope.launch { WatchNext.remove(app, left) } }
            }
        }
        player.nextFilePlays()
        // A wait for the server or a reconnect belongs to the item being left: resumed later
        // it reopened the NEW episode at the old one's position (and saved it there).
        reconnectJob?.cancel(); waitJob?.cancel()
        flashOsd(null)
        reporter.newItem()
        seekReportJob?.cancel()
        Timber.i("next: %s start=%ds local=%s", req.item.displayLabel, req.startSeconds, req.local)
        life.startNext() // ends any reconnect or wait: they belonged to the item left behind
        reconnects.reset() // a new item starts afresh
        next = null
        atHand = null
        itemId = req.item.id
        sourceId = req.sourceId
        local = req.local
        title = req.title
        subtitleLine = req.subtitleLine
        savedSubsOff = req.item.userData?.subtitleIndex == -1
        savedSubIndex = req.item.userData?.subtitleIndex?.takeIf { it > 0 }
        savedAudioIndex = req.item.userData?.audioIndex?.takeIf { it > 0 }
        skipped.clear()
        segments = emptyList()
        chapters = emptyList()
        previewsOf(null)
        flashOsd(null)
        // (Of the address in use: the request was made when the last one began, at home perhaps.)
        val url = if (req.local) req.url else app.api.cachedMediaToken(req.sourceId)?.let { app.api.streamUrl(req.sourceId, it) } ?: req.url
        prepareAndPlay(url, req.sourceId, req.local, req.startSeconds)
        // Its file waits for what the server says of it: the old one played on under the new
        // one's name for as long as that took, and the press looked lost.
        scope.launch {
            delay(NEXT_COMES_MS)
            if (!destroyed && itemId == req.item.id && changingItem && (life.oldFileOnItsWay || !player.lastAskedTold)) { player.standForNext(); refreshUi(forceGlue = true) }
        }
        showAdvisory(req.item.id)
        // Episodes passed over for not being on the phone are said as it starts (OV-11), whether the card was up or not.
        tv.roxy.tv.ui.skippedWords(req.skipped)?.let { flashOsd(it, 4000) }
        refreshUi(forceGlue = true)
        host.nowPlaying(req)
    }

    private fun markWatched(id: String) {
        if (!app.prefs.session.value.isLoggedIn) return
        app.scope.launch { WatchNext.remove(app, id) }
        reporter.markWatched(id)
    }

    // ---- the end, and connections that end early ----

    /** The length the file really has: the server's for a transcode (the stream has none of its own). */
    private fun knownDuration(): Double? =
        ((if (transcoding) sourceDurationSec else null) ?: player.durationSeconds() ?: sourceDurationSec ?: itemDurationSec())?.takeIf { it > 0 }

    /** The item's own length, when the source lookup failed and the stream gives none (a transcode). */
    private fun itemDurationSec(): Double? = itemId?.let { app.items[it] }?.let { it.primarySource?.durationMs ?: it.runtimeMs }?.let { it / 1000.0 }

    /** Where the file ends: where a cut file was read to its end, else where the server says it plays to, else its length. */
    private fun endOfFile(): Double? = cutEnd ?: playableSec ?: knownDuration()

    private fun stillAtEnd(): Boolean = stillAtEnd(player.timePosSeconds(), endOfFile())

    private fun atEnd(): Boolean {
        val d = endOfFile() ?: return false
        val p = player.timePosSeconds() ?: return false
        return p >= d - 2.0
    }

    /**
     * mpv ran out of data. Near the end that is the end of the episode. Well before it, the
     * server went away (restart, Wi-Fi drop) after ffmpeg's own reconnects gave up: do not
     * mark the episode watched or jump to the next one; reopen where it stopped.
     */
    private fun handleEof() {
        val dur = knownDuration()
        val bytes = player.streamBytes()
        val pos = ranOutAt(place() ?: position.positionSec, bytes)
        if (droppedStream(pos, playableSec ?: dur, fromDisk, bytes)) {
            Timber.w("stream ended at %.1f of %.1f s (bytes %s): reconnecting", pos, dur, bytes)
            reconnect(pos)
            return
        }
        // Ended well before the length its header says, read to its last byte: a file cut
        // short. That is its end (and the end the next-episode wait looks for), and it counts
        // as watched: there is no more of it to watch.
        val cut = dur != null && pos < dur - END_MARGIN_S
        if (cut) { cutEnd = pos; Timber.w("the file ends at %.1f s, before the %.1f s its header says (bytes %s): taken as its end", pos, dur, bytes) }
        Timber.i("reached the end at %.1f of %s s (mpv %s, bytes %s)", pos, dur, player.timePosSeconds(), bytes)
        if (life.fileEnded()) {
            reportProgress("end")
            if (cut) itemId?.let { markWatched(it) }
        }
        atFileEnd()
    }

    /** The file is over: go on to the next episode, close, or wait (see [endAction]). */
    private fun atFileEnd(waitedOut: Boolean = false) {
        if (destroyed || switching) return
        when (endAction(autoplay, life.nextKnown || next != null, next != null, waitedOut, cardUp = nextCard != null)) {
            // Ran out while the card was up (or with no outro marker): go on now.
            EndAction.PlayNext -> playNext()
            EndAction.Close -> { Timber.i("nothing follows: closing the player"); host.ended() }
            EndAction.WaitForNext -> {
                if (!life.startWaitingForNext()) return // already waiting (eof-reached after an end-file)
                endWaitJob?.cancel()
                val id = itemId
                // The lookup failed earlier (server away then): ask again now.
                if (life.nextLookup == PlaybackLifecycle.NextLookup.Failed && id != null) lookUpNext(id)
                endWaitJob = scope.launch {
                    delay(END_WAIT_MS)
                    // Still the same item, still at its end, and the lookup never answered.
                    if (itemId == id && life.waitingForNext && stillAtEnd()) {
                        life.stopWaitingForNext()
                        // (One that is on the phone needs no answer.)
                        if (autoplay && goWithWhatIsHere()) return@launch
                        Timber.w("next-episode lookup did not answer in %d ms: closing", END_WAIT_MS)
                        atFileEnd(waitedOut = true)
                    }
                }
            }
            // It stands there for good now, and says so; on the TV the card has the screen to itself.
            EndAction.Stay -> { refreshUi(forceGlue = true); if (!onTv) showControls() }
        }
    }

    /**
     * Reopen the stream at [at] after a short wait, a few times (about a minute in all, enough
     * for a server restart). Then pause, say so, and wait for the server to answer again,
     * however long that takes; it picks up at [at] by itself, or at once on play.
     */
    /**
     * Reopen the stream at [at] after it dropped or would not open. [failedHttp]: the HTTP
     * error the server answered the failed open with, when that is what happened.
     */
    private fun reconnect(at: Double, failedHttp: Int? = null) {
        if (destroyed) return
        takeComing() // (what is opened again is what was chosen last)
        letGoOfThePhone()
        // A download playing a lower quality from the server: its own file is right here.
        if (local && transcoding) { backToDownload(at); return }
        reconnectJob?.cancel()
        waitJob?.cancel()
        // The server did not take the media token: the next open asks for a new one (see
        // tokenRefused). So does one after an open that failed without a word: FFmpeg says
        // nothing of a 401, which looked like nobody there, again and again.
        if (tokenRefused(failedHttp) || (failedHttp == null && reconnects.used > 0)) sourceId?.let { app.api.forgetMediaToken(it) }
        if (reconnects.used >= RECONNECT_DELAYS_MS.size) {
            Timber.w("reconnects used up at %.1f s; waiting for the server", at)
            reloadTarget = null
            reconnects.attemptsUsedUp()
            waitForServer(at, usedUp = true, failedHttp = failedHttp)
            return
        }
        val wait = RECONNECT_DELAYS_MS[reconnects.used]
        reconnects.reconnected(at)
        life.reconnectScheduled(at) // the dropped stream's end events are not the end of the episode
        val mine = opensAt(at)
        flashOsd(LOST_CONNECTION, 0)
        refreshUi(forceGlue = true)
        // The last position goes in now (kept locally if the server is away), so leaving
        // the player while it reconnects still resumes here.
        reportProgress("reconnect", at)
        reconnectJob = scope.launch {
            delay(wait)
            if (destroyed) return@launch
            // Something else took over meanwhile (the stream came back, a reload): nothing to reopen.
            if (life.phase !is PlaybackLifecycle.Phase.Reconnecting) { Timber.i("reconnect at %.1f s no longer needed", at); return@launch }
            Timber.i("reconnect %d at %.1f s", reconnects.used, place() ?: at)
            if (transcoding) { restartTranscode(begins(at)); return@launch }
            // A fresh media token: a long session can outlive the one in the old URL, and a
            // restarted server has forgotten the old one.
            val sid = sourceId
            val url = if (sid != null && !local) runCatching { app.api.streamUrl(sid, app.api.mediaToken(sid)) }.getOrNull() ?: directUrl else directUrl
            if (destroyed || mine != decided) return@launch
            directUrl = url
            if (!life.reopening()) return@launch
            // On the tracks it played on: opened on mpv's choice, the session's picks then
            // switched after the load, and each switch is one of mpv's refresh seeks.
            playFile(url, begins(at).toInt())
        }
    }

    /**
     * Paused on [at] until the server answers (checked every 5 s, then less often: see
     * [serverWaitMs]; not while off screen), then reopened there.
     * After a used-up round of reconnects ([usedUp]) the server is asked first: if it is
     * there and it is this stream that fails ([failedHttp], or a second round in a row), the
     * player stops and says so instead of reopening it for ever (see afterAttemptsUsedUp).
     * Play still tries again by hand.
     */
    private fun waitForServer(at: Double, usedUp: Boolean = false, failedHttp: Int? = null) {
        waitJob?.cancel()
        seekOnOpen = false
        decided++ // (whatever was on its way before is not waited for)
        life.waitForServer(at)
        player.standStill()
        // After a used-up round the "reconnecting" line stays until the server has been asked.
        if (!usedUp) flashOsd(WAITING_FOR_SERVER, 0)
        showControls()
        waitJob = scope.launch {
            if (usedUp) {
                val up = app.api.reachable()
                if (destroyed || waitingAt == null) return@launch
                reconnects.roundFailed(up)
                if (afterAttemptsUsedUp(up, failedHttp, reconnects.failedRounds) == AfterAttempts.GiveUp) {
                    Timber.w("the server answers but the stream does not open (http %s, round %d): giving up at %.1f s", failedHttp, reconnects.failedRounds, waitingAt)
                    flashOsd(cannotOpenMessage(failedHttp), 0)
                    sayFailedStart(failedHttp?.let { "http $it" } ?: "broken", null)
                    return@launch
                }
                flashOsd(WAITING_FOR_SERVER, 0)
            }
            var looks = 0
            while (!destroyed) {
                delay(serverWaitMs(looks++))
                // Off screen it waits for the page, then looks at once.
                if (!onScreen.value) onScreen.first { it }
                if (app.api.reachable()) {
                    Timber.i("server back; resuming at %.1f s", waitingAt)
                    resumeAfterWaiting()
                    return@launch
                }
            }
        }
    }

    private fun resumeAfterWaiting() {
        val at = life.resumeFromWait() ?: return
        waitJob?.cancel()
        flashOsd(null)
        player.goOn()
        reconnect(at)
    }

    /** Play pressed while waiting for the server: try at once. */
    private fun retryAfterGivingUp(): Boolean {
        if (reconnecting || waitingAt == null) return false
        player.setPaused(false) // (Play was pressed)
        resumeAfterWaiting()
        return true
    }

    /**
     * A stream that sits buffering: mpv's ffmpeg retries a dead server quietly for minutes.
     * When and whether to ask the server and to open the stream again is [StallWatch]'s: after
     * 8 s the server is asked; away, it is asked again every 2 s and the stream opened again
     * the moment it answers; there and nothing coming in, opened again then.
     */
    private fun watchStall() {
        val stalled = !fromDisk && !reconnecting && !switching && waitingAt == null && !player.isPaused() && player.isBuffering() && player.timePosSeconds() != null
        if (!stalled) {
            if (stallShown) { stallShown = false; if (osd == LOST_CONNECTION) flashOsd(null) }
            stallWatch.reset()
            stallCacheEnd = player.cacheEndSeconds()
            stallBytes = -1
            return
        }
        // Something came in: the read-ahead's end moved since the last look, or the app was sent
        // enough bytes. The end stands while mpv reads what lies before the place it was sent to
        // and throws it away: 8-9 s of a heavy file at 3 Mbit/s, which was taken for a dead
        // stream and opened again, from the start of the same reading, for ever. (mpv's own
        // cache-speed does not tell: it is worked out when a read returns, and stood for 4 s on
        // end in that reading, as it stands on a dead connection.)
        val end = player.cacheEndSeconds()
        val bytes = receivedBytes()
        val receiving = (end != null && end != stallCacheEnd) || (stallBytes >= 0 && bytes - stallBytes >= StallWatch.RECEIVING_BYTES)
        stallCacheEnd = end
        stallBytes = bytes
        if (stallWatch.tick(receiving) != StallWatch.Act.Ask) return
        scope.launch {
            val up = app.api.reachable()
            if (destroyed) return@launch
            val standing = !fromDisk && !reconnecting && !switching && waitingAt == null && !player.isPaused() && player.isBuffering()
            if (!up && standing) {
                Timber.w("stream stalled and the server is unreachable")
                // A download does not wait for it: mpv would retry the dead stream for minutes.
                if (local && transcoding) { stallWatch.reset(); backToDownload(place() ?: position.positionSec); return@launch }
                stallShown = true
                flashOsd(LOST_CONNECTION, 0)
            }
            if (stallWatch.answered(up, standing) == StallWatch.Act.Reopen) {
                val at = place() ?: return@launch
                Timber.w("stream stuck at %.1f s with the server up and nothing coming in: reopening", at)
                reconnect(at)
            }
        }
    }

    /**
     * A stream from the server that the link cannot keep up with (the second stall within
     * five minutes, or the link slower than the stream for 20 s, 5 s where it is far slower: [SlowLink]) steps down to the
     * best quality the link was measured to have room for, and the player says so. It holds for the rest
     * of this playback (the link is the same for the next episode); a quality the viewer
     * picks in the menu is played as picked, and nothing steps down after it.
     */
    private fun watchLink() {
        val now = SystemClock.elapsedRealtime()
        if (coming != null) { lineRate.rest(); slowLink.notLooking(player.starved()); return } // (two streams on the line)
        val looking = !fromDisk && sourceId != null && app.prefs.session.value.isLoggedIn && !serverAway &&
            life.phase == PlaybackLifecycle.Phase.Playing && !switching && !reconnecting && waitingAt == null &&
            !player.isPaused()
        // (What the line brings is seen best while a stream just opened fills up.)
        if (!looking || player.readerIdle()) lineRate.rest() else lineRate.look(now, receivedBytes())
        // What it carried is what Auto begins the next film with, whatever plays now.
        lineRate.best?.let { if (it > lineNoted * 1.1) { lineNoted = it; lines.note(lineWay(), it, short = false) } }
        if (!looking || !autoQuality || local || now < settlingUntil) { slowLink.notLooking(player.starved()); return }
        // What this stream needs: a conversion's rate as asked (and its sound), the file's own; at twice the speed twice that.
        val speed = player.speed().coerceAtLeast(0.1)
        val takes = if (transcoding) asked.streamKbps else (fileBytesPerSec * 8 / 1000).toInt()
        val lately = lineRate.lately(now, LATELY_MS)
        // (Of a stream only just opened there is no more than those last moments.)
        val line = lineRate.lately(now, LINE_MS) ?: lineRate.kbps() ?: lately
        if (!slowLink.look(now, player.starved(), player.cacheSpeed(), (takes * 1000L / 8 * speed).toLong(), player.readAhead(), player.readerIdle(), line, lately)) {
            if (auto) lookUp(now, takes, speed)
            return
        }
        if (line != null) lines.note(lineWay(), line, short = true)
        measureAnew()
        val to = SlowLink.stepDown(if (transcoding) asked else QualityOption.Original, sourceHeight, fileKbps, line?.let { (it / speed).toInt() })
        if (to == null) {
            // (Auto's next look at it begins anew: the line may get better, and worse again.)
            if (auto) slowLink.reset() else autoQuality = false
            Timber.i("the link is slow, and there is no lower quality to go to")
            return
        }
        up.slowed()
        val at = place() ?: return
        Timber.w("the link (%s kb/s) is too slow for %s: %s at %d kb/s from %.1f s", line ?: "?", if (transcoding) quality.key else "the file", to.key, to.streamKbps, at)
        qualityFromSettings = false // (measured: the next episode is held to it as to a pick)
        slowLink.reset()
        val words = "Slow connection: playing at ${to.label}"
        if (!goesOver(Coming(to, words, down = true))) {
            quality = to
            stallWatch.reset()
            restartTranscode(at)
            flashOsd(words, 6000)
        }
        refreshUi()
    }

    // ---- Auto (see AutoQuality) ----

    private fun measureAnew() { lineRate.begin(); lineNoted = 0 }

    /** What Auto begins this file with, by what is known of the line ([standIn]: see [interlacedStandIn]). */
    private fun autoBegins(height: Int, kbps: Int, standIn: QualityOption?): AutoQuality.First {
        autoAll = AutoQuality.choices(height, kbps, standIn)
        val way = lineWay()
        val line = lines.known(way)
        val first = AutoQuality.firstChoice(autoAll, line, home = way.startsWith("home"))
        up = AutoUp(first.guess)
        Timber.i("auto: %s at %d kb/s (%s: %s)", first.quality.key, if (first.quality.isOriginal) kbps else first.quality.streamKbps, way, line?.let { "${it.kbps} kb/s${if (it.sure) "" else " at least"}" } ?: "nothing known of the line")
        return first
    }

    /** The film has played well for a while: something better is tried, if the line may carry it. */
    private fun lookUp(now: Long, takes: Int, speed: Double) {
        val starved = player.starved()
        val easy = !starved && !player.isBuffering() && (player.readerIdle() || (player.readAhead() ?: 0.0) >= AutoQuality.EASY_AHEAD_SEC * speed)
        val better = up.look(now, easy, starved, autoAll, takes, lineRate.best?.let { (it / speed).toInt() }) ?: return
        up.began() // (given up for the viewer's sake, a seek or a pause: tried again after as long)
        Timber.i("auto: %s at %d kb/s is tried (the line carried %s kb/s)", better.quality.key, better.kbps, lineRate.best ?: "?")
        goesOver(Coming(better.quality, words = null, trial = Trial()))
    }

    /** What was tried is let go of; [short]: the line does not carry it. Nobody has seen anything. */
    private fun triedInVain(c: Coming, why: String, short: Boolean) {
        val trial = c.trial ?: return
        Timber.i("auto: %s is let go of (%s): it came in at %.1f times its speed, the line at %s kb/s", c.quality.key, why, trial.pace ?: 0.0, trial.kbps ?: "?")
        letComingGo()
        up.failed()
        trial.kbps?.takeIf { short }?.let { lines.note(lineWay(), it, short = true); measureAnew() }
    }

    // ---- the viewer's track picks, across episodes ----

    private fun pickOf(id: Int, type: String): TrackPick? {
        if (id <= 0) return if (type == "sub") TrackPick(off = true, lang = "", kind = "", title = "") else null
        val t = player.tracksWithOverrides().firstOrNull { it.type == type && it.id == id } ?: return null
        return TrackPick(off = false, lang = t.lang, kind = if (type == "sub") player.subtitleClass(t) else "", title = t.title,
            sidecar = if (type == "sub") player.sidecarIndex(id) else null)
    }

    /** The viewer's subtitle pick, on this file's track of the same language and kind (the same title first); false when it has none. */
    private fun carrySubtitlePick(p: TrackPick, tracks: List<MpvPlayer.Track>): Boolean {
        val subs = tracks.filter { it.type == "sub" && it.lang == p.lang && player.subtitleClass(it) == p.kind }
        val t = subs.firstOrNull { it.title == p.title } ?: subs.firstOrNull() ?: return false
        Timber.i("subtitle pick carried over -> %d", t.id)
        player.setSubtitleTrack(t.id)
        lastSid = t.id
        return true
    }

    /**
     * The subtitle files beside the video are not in the stream: mpv is given them once the
     * file has loaded (on every load: it drops them with the file), off the main thread,
     * and then the one the viewer's pick, the item's saved choice or the policy asks for is shown.
     * So are the server's copies of an MP4's own text subtitles (see [streamCopies]): the file's
     * track chosen meanwhile is shown from its copy then (MpvPlayer.copiesAdded).
     */
    private fun addSidecars() {
        val files = itemSidecars
        if (files.isEmpty() && itemCopies.isEmpty()) return
        val shown = besideShown.also { besideShown = null }
        val plan = sidecarPlan(itemSubs, files, subPick, savedSubsOff, savedSubIndex)
        // The one that was shown when the stream changed under it, before the others are here.
        val first = files.firstOrNull { it.streamIndex == shown }?.takeIf { plan == SidecarPlan.Policy || plan == SidecarPlan.Select(it.streamIndex) }
        val addFirst = first?.let { player.sidecarAdder(listOf(it)) }
        val add = player.sidecarAdder(files + itemCopies)
        val choices = trackChoices
        scope.launch {
            if (first != null && addFirst != null) {
                val here = withContext(Dispatchers.IO) { addFirst() }
                if (destroyed || player.destroyed) return@launch
                if (here && choices == trackChoices) player.sidecarTrackId(first.streamIndex)?.let { player.setSubtitleTrack(it); lastSid = it }
            }
            val added = withContext(Dispatchers.IO) { add() }
            if (destroyed || player.destroyed || !added) return@launch
            player.copiesAdded()
            // A track the viewer chose while they were being added stands.
            if (choices == trackChoices) when (plan) {
                is SidecarPlan.Select -> {
                    val id = player.sidecarTrackId(plan.streamIndex)
                    if (id != null) {
                        Timber.i("subtitle file %d -> %d (%s)", plan.streamIndex, id, if (subPick != null) "picked" else "saved for this item")
                        player.setSubtitleTrack(id)
                        lastSid = id
                    } else {
                        // The file was opened on no subtitles, for this one: what it has without it.
                        Timber.w("subtitle file %d could not be added", plan.streamIndex)
                        val carried = subPick?.let { carrySubtitlePick(it, player.tracksWithOverrides()) } ?: false
                        if (!carried) player.subtitlePolicyAfterAdds(sidecarOnly = false)
                    }
                }
                SidecarPlan.Policy -> player.subtitlePolicyAfterAdds(sidecarOnly = true)
                SidecarPlan.Leave -> {}
            }
            refreshUi() // the menu lists them
        }
    }

    /** On a new file: the viewer's earlier picks, matched by language and kind (title first). */
    private fun applyTrackPicks() {
        val tracks = player.tracksWithOverrides()
        val start = subtitleStart(subPick != null, savedSubsOff, savedSubIndex)
        // Normally the file was opened on these tracks and nothing below switches. When it
        // was not (no server list), the audio goes first; the subtitle policy follows it only
        // when nothing below sets the subtitle itself (re-running it there was two switches).
        val savedSid = (start as? SubtitleStart.Saved)?.let { player.trackIdForStreamIndex("sub", it.streamIndex) }
        // Subtitles that come from a file beside the video are shown once it is added (see addSidecars).
        val fromSidecar = sidecarPlan(itemSubs, itemSidecars, subPick, savedSubsOff, savedSubIndex) is SidecarPlan.Select
        val follow = !fromSidecar && (start == SubtitleStart.Policy || (start is SubtitleStart.Saved && savedSid == null))
        // The item's saved audio (no pick in this session).
        savedAudioIndex.takeIf { audioPick == null }?.let { idx ->
            player.trackIdForStreamIndex("audio", idx)?.takeIf { it != player.currentTrackId("audio") }?.let { id ->
                Timber.i("audio saved for this item: stream %d -> %d", idx, id); player.setAudioTrack(id, followSubtitles = follow)
            }
        }
        audioPick?.let { p ->
            val audio = tracks.filter { it.type == "audio" && it.lang == p.lang }
            val t = audio.firstOrNull { it.title == p.title } ?: audio.firstOrNull()
            if (t != null && t.id != player.currentTrackId("audio")) { Timber.i("audio pick carried over -> %d", t.id); player.setAudioTrack(t.id, followSubtitles = follow) }
        }
        if (fromSidecar) return
        when (start) {
            SubtitleStart.Policy -> {}
            SubtitleStart.Off -> { Timber.i("subtitles off (saved for this item)"); player.setSubtitleTrack(0) }
            is SubtitleStart.Saved -> savedSid?.let { id ->
                // Found on the TV: Alya resumed on "Signs & Songs" (the policy's pick for a
                // dub) although "Dialogue" was saved for the episode: only a saved "off" was
                // honoured. Now the saved track is, as the server stores it per item.
                Timber.i("subtitle saved for this item: stream %d -> %d", start.streamIndex, id)
                player.setSubtitleTrack(id)
                lastSid = id
            }
            SubtitleStart.CarryPick -> subPick?.let { p -> if (p.off) player.setSubtitleTrack(0) else carrySubtitlePick(p, tracks) }
        }
    }

    /**
     * Put the card up; with autoplay the countdown runs (pausing while the video is paused)
     * and then plays: [NEXT_COUNTDOWN_S], or what is left of the video where that is less (its
     * last moments were cut off by a count that did not look). It has the screen to itself: the
     * controls make way for it (it lay on their buttons), but not from under a finger on the
     * phone's bar. A tap there has both, the card over the bar.
     */
    private fun showNextCard(req: PlayRequest, leftSec: Double) {
        val count = kotlin.math.ceil(leftSec).toInt().coerceIn(1, NEXT_COUNTDOWN_S)
        nextCard = cardOf(req, if (autoplay) count else null).copy(of = count)
        if (sheet == Sheet.None && !scrubbing && !sliding.value) hideControls()
        if (!autoplay) return
        countdownJob?.cancel()
        countdownJob = scope.launch {
            for (s in count - 1 downTo 0) {
                delay(1000)
                while (ui.paused && !destroyed) delay(250)
                nextCard = nextCard?.copy(secondsLeft = s) ?: return@launch
            }
            playNext()
        }
    }

    private fun cardOf(req: PlayRequest, secondsLeft: Int?): NextCard {
        val ep = req.item
        return NextCard(
            title = listOf(ep.episodeCode, ep.title).filter { it.isNotEmpty() }.joinToString("  "),
            thumbUrl = app.downloads.image(app.api, ep, "thumb", 448),
            secondsLeft = secondsLeft,
            note = tv.roxy.tv.ui.skippedWords(req.skipped),
        )
    }

    /** "Watch credits" (and Back on the TV): the card is gone, and Skip does not take its place. */
    fun dismissNextCard() {
        countdownJob?.cancel(); nextCard = null; nextCardDismissed = true
        putSkipAway()
        // (Paused under the card, the controls are there now to go on with.)
        if (onTv && !ui.paused && sheet == Sheet.None) hideControls()
        // The video is over, and stood on its last picture for the card alone.
        if (life.ended) atFileEnd()
    }

    /** The viewer is on "Watch credits", thinking about it: nothing counts down under them. */
    fun holdNextCard() { countdownJob?.cancel(); nextCard?.let { if (it.secondsLeft != null) nextCard = it.copy(secondsLeft = null) } }

    /** Back over a Skip button that stands there by itself: away with it. It is there again with the controls. */
    fun putSkipAway() {
        skipPutAway = ui.activeSegment(position.positionSec)?.startSec
        ui = ui.copy(skipPutAway = skipPutAway)
    }

    /**
     * The subtitle track showing, as its offset is kept (see [Offsets.subtitleKey]): a file
     * beside the video by the server's number, a track of the file by language and title.
     * Null with none showing.
     */
    private fun subtitleOffsetTrack(): String? {
        val sid = player.currentTrackId("sub").takeIf { it > 0 } ?: return null
        val t = player.tracksWithOverrides().firstOrNull { it.type == "sub" && it.id == sid } ?: return null
        return Offsets.subtitleKey(player.sidecarIndex(sid), t.lang, t.title)
    }

    /**
     * mpv's `sub-delay` follows the title and the subtitle track showing: the offset kept for
     * them, 0 for any other (an offset belongs to the subtitle it was set for, and mpv keeps
     * the value from file to file). Looked at with the controls, twice a second.
     */
    private fun followSubtitleOffset() {
        if (changingItem) return
        val id = itemId
        val track = subtitleOffsetTrack()
        val at = if (id == null || track == null) null else "$id\u001f$track"
        if (at == subOffsetFor) return
        subOffsetFor = at
        val ms = if (id == null || track == null) 0 else offsets.subtitle(id, track)
        if (ms != subOffsetMs) { subOffsetMs = ms; player.setSubtitleDelay(ms) }
    }

    /** The subtitles showing [byMs] later (earlier when negative), or back to 0 (null), kept for this title and track. */
    private fun moveSubtitles(byMs: Int?) {
        val id = itemId ?: return
        val track = subtitleOffsetTrack() ?: return
        offsets.setSubtitle(id, track, if (byMs == null) 0 else Offsets.stepped(offsets.subtitle(id, track), byMs, Offsets.SUB_MAX_MS))
        subOffsetFor = null
        followSubtitleOffset()
    }

    /**
     * Whether the viewer is shown a paused video. One that ran out ([MpvPlayer.pauseAsked]) is
     * going on by itself, to the next episode or to a stream that was lost; it stands only
     * where nothing follows by itself (its end with autoplay off, the card offering the next).
     */
    private fun standsStill(): Boolean = player.isPaused() && (player.pauseAsked() || (life.ended && !life.waitingForNext && !(autoplay && next != null)))

    /** Pulls position, tracks and state from mpv into the controls' state. */
    fun refreshUi(forceGlue: Boolean = false) {
        // Callbacks posted by mpv (e.g. the pause from onStop) can land after destroy.
        if (player.destroyed || destroyed) return
        followSubtitleOffset()
        val tracks = runCatching { player.tracks() }.getOrDefault(emptyList())
        val wasPaused = ui.paused
        val timePos = player.timePosSeconds()
        if (!changingItem) place()?.let { notePosition(it); if (!life.ended) hears(it) }
        // (One the viewer has moved on from before it was open begins where it was asked for first.)
        if (timePos != null && !switching && !seekOnOpen && mpvHasIt) {
            reloadTarget?.let { if (begunThere(it, timePos)) reloadTarget = null }
            pendingStart?.let { if (begunThere(it, timePos)) pendingStart = null }
        }
        // (The stream before it plays on while a token is waited for: another quality goes on from there.)
        if (timePos != null && !changingItem && !mpvHasIt) reloadTarget?.let { if (kotlin.math.abs(timePos - it) < 2.0) reloadTarget = timePos }
        soughtTo?.let { if ((timePos != null && kotlin.math.abs(timePos - it) <= SOUGHT_WITHIN_S) || SystemClock.elapsedRealtime() - soughtAt > SOUGHT_MS) soughtTo = null }
        val settling = pendingStart != null
        // A download plays from the phone; while the server is reachable the lower qualities
        // stream a transcode from it, and the top entry goes back to the file here.
        val menu = qualityMenu(sourceHeight, hasSource = sourceId != null, signedIn = app.prefs.session.value.isLoggedIn, local = local, serverOnline = !serverAway,
            fileKbps = fileKbps, playing = if (transcoding) asked else null, auto = auto)
        // A transcode stream has no length of its own; the source knows it.
        // (Nor what mpv says while it still has the episode before this one.)
        val durationSec = (if (transcoding) sourceDurationSec else null) ?: (if (changingItem) null else player.durationSeconds()) ?: sourceDurationSec ?: (if (changingItem) itemDurationSec() else null) ?: 0.0
        position = PlayerPosition(
            positionSec = place() ?: 0.0,
            // A download playing from this device is all there: the band reaches the end.
            bufferedSec = loadedToSec(fromDisk, durationSec, if (changingItem) null else player.cacheEndSeconds()),
            scrubSec = scrubTarget,
        )
        val paused = standsStill()
        ui = PlayerUiState(
            title = title,
            subtitle = subtitleLine,
            durationSec = durationSec,
            qualityOptions = menu.options,
            // (One on its way is what was chosen: marked as such, while the film plays on at the other.)
            qualityKey = if (auto && menu.options.first().isAuto) QualityOption.AUTO else chosenComing?.quality?.key ?: if (transcoding) quality.key else QualityOption.Original.key,
            qualityNote = menu.note,
            castAvailable = !(local && serverAway),
            paused = paused,
            buffering = (player.isBuffering() || player.betweenVideos || reconnecting || life.waitingForNext || (switching && reloadTarget != null)) && !paused && SystemClock.elapsedRealtime() >= quietUntil,
            muted = player.isMuted(),
            speed = player.speed(),
            fillScreen = player.isFill(),
            pipSupported = host.pipSupported,
            hasNext = next != null || atHand != null,
            nextCardShown = nextCard != null,
            advisory = if (advisoryUp) advisory else null,
            segments = if (settling) emptyList() else segments,
            chapters = chapters,
            autoSkip = autoSkip,
            autoplay = autoplay,
            skipWindowSec = skipWindowSec,
            skipPutAway = skipPutAway,
            subtitleTracks = tracks.filter { it.type == "sub" },
            audioTracks = tracks.filter { it.type == "audio" },
            currentSid = player.currentTrackId("sub"),
            currentAid = player.currentTrackId("audio"),
            quality = runCatching { player.videoSummary() }.getOrDefault(""),
            fullscreen = host.fullscreen,
            audioDelayMs = player.audioDelayMs(),
            audioDelayFor = player.audioDelayFor(),
            subtitleDelayMs = subOffsetMs,
        )
        // The tracks this item's own file plays on, for a reload of it (mpv's current-tracks
        // are gone once a dropped stream has ended, so they are kept from while it played).
        if (!transcoding && !changingItem && life.phase == PlaybackLifecycle.Phase.Playing && timePos != null) {
            // An added subtitle file has no id before the load: a reload opens on none and is given it again.
            itemTracks = TrackIds(if (player.sidecarIndex(ui.currentSid) != null) 0 else ui.currentSid, ui.currentAid.takeIf { it > 0 })
        }
        // The segment is behind (or a seek away): its Skip may offer itself the next time.
        skipPutAway?.let { at -> if (timePos != null && ui.activeSegment(position.positionSec)?.startSec != at) skipPutAway = null }
        if (wasPaused != ui.paused) host.playingChanged(!ui.paused)
        // The system's now-playing state: on changes, and every few seconds to keep it honest.
        val now = android.os.SystemClock.elapsedRealtime()
        if (forceGlue || wasPaused != ui.paused || now - lastGlueUpdate > 5_000) {
            lastGlueUpdate = now
            glue.update(title, subtitleLine, ui.durationSec, position.positionSec, !ui.paused, ui.buffering, ui.speed, ui.hasNext)
        }
        // Auto-skip: jump to the end of a segment the first time the playhead reaches it, a
        // picture's time before its start; a start sooner than the next look (twice a second)
        // gets a timer of its own, set again at every look (a seek, a pause, another speed).
        main.removeCallbacks(skipAtStart)
        if (autoSkip && !player.isPaused()) {
            val done = { seg: MediaSegment -> segKey(seg) in skipped }
            val seg = AutoSkip.due(position.positionSec, ui.segments, done)
            if (seg != null) {
                skipped.add(segKey(seg))
                Timber.i("auto-skip %s -> %.1f s", seg.type, seg.endSec)
                seek(seg.endSec)
                flashOsd("Skipped ${seg.type}")
            } else {
                AutoSkip.msUntilNext(position.positionSec, ui.speed, ui.paused, ui.segments, done)?.let { main.postDelayed(skipAtStart, it) }
            }
        }
        // Next-episode card. Where it appears depends on what follows the credits:
        //  - outro running to the end of the file: at the outro's start (Play now = skip credits);
        //  - something after the outro (post-credits scene, season-ender epilogue): the Skip
        //    outro button handles the credits and the card waits for the next-episode
        //    `preview` segment, or the last 15 s when there is none;
        //  - no markers at all: the last 15 s.
        // An auto-skipped outro that ends the file simply reaches EOF and onEofReached moves on.
        // The card is opt-in (settings): without it, autoplay still moves on at the end of the file.
        val n = next
        if (!switching && ui.durationSec > 0) {
            val outro = segments.firstOrNull { it.type == "outro" }
            val triggerAt = nextCardTrigger(outro?.startSec, outro?.endSec, segments.firstOrNull { it.type == "preview" }?.startSec, ui.durationSec, autoSkip)
            // A card that is up: gone again after a seek back to before it, and no countdown
            // once autoplay is off (only with a position mpv really reported).
            if (timePos != null) when (nextCardStep(nextCard != null, nextCard?.secondsLeft != null, autoplay, position.positionSec, triggerAt)) {
                NextCardStep.Hide -> { countdownJob?.cancel(); nextCard = null }
                NextCardStep.StopCountdown -> { countdownJob?.cancel(); nextCard = nextCard?.copy(secondsLeft = null) }
                NextCardStep.Keep -> {}
            }
            if (nextCardEnabled && n != null && nextCard == null && !nextCardDismissed && !player.isPaused() && !host.inPip && position.positionSec >= triggerAt) showNextCard(n, ui.durationSec - position.positionSec)
        }
    }

    // ---- seeking and quality ----

    /**
     * Report the new position once the seeking settles (Jellyfin's clients do this too): a
     * skip ahead was only saved at the next 10 s tick, so leaving (or the app being killed)
     * right after it resumed from before the skip. One report after the last of a run of
     * presses, not one per press.
     */
    private fun reportAfterSeek() {
        seekReportJob?.cancel()
        seekReportJob = scope.launch { delay(1_500); if (!destroyed && !switching) reportProgress("seek") }
    }

    /** Every seek goes through here: a transcode restarts when the target is not buffered. */
    private fun seek(target: Double) {
        settlingUntil = SystemClock.elapsedRealtime() + SETTLE_MS
        var t = target.coerceAtLeast(0.0)
        sourceDurationSec?.let { d -> t = t.coerceAtMost((d - 1.0).coerceAtLeast(0.0)) }
        if (coming?.trial != null) letComingGo() // (what plays goes there, and another is tried later)
        when {
            life.phase == PlaybackLifecycle.Phase.Failed -> return // (a download that would not open)
            // The quality on its way begins near the old place: it is asked for at the new one.
            chosenComing != null -> { takeComing(); openInPlace(t) }
            // No stream, or a file still on its way: that is where it opens, or goes at once when it has.
            // (Overdue, the player no longer counts on it, and it can still come.)
            life.standsAt != null || (!transcoding && (life.opening || player.fileComing)) -> moveOpening(t)
            transcoding && !buffered(t) -> restartTranscode(t)
            else -> seekOpen(t)
        }
        reportAfterSeek()
    }

    /** To [t] in the stream that is open: shown there from now on (see [soughtTo]). */
    private fun seekOpen(t: Double) {
        if (life.ended && t < (endOfFile() ?: Double.MAX_VALUE) - 2.0) {
            // Back from the end: it plays again, looked after as before (its end is told again,
            // a lost stream is opened again), and nothing waits for the episode after it.
            life.wentBack()
            endWaitJob?.cancel()
            if (player.nothingOpen()) { reopenSameItem(t); return }
        }
        // Not there yet, with its file open: it begins there now.
        if (reloadTarget != null) reloadTarget = t
        if (pendingStart != null) pendingStart = t
        soughtTo = t
        soughtAt = SystemClock.elapsedRealtime()
        known(t)
        player.seekTo(t)
    }

    /**
     * To [t] while there is nothing to seek in: the file is still on its way, or the stream is
     * lost, waited for or refused. The seek was dropped then, and the video went on where it
     * had been, seconds after the bar was let go of somewhere else.
     */
    private fun moveOpening(t: Double) {
        life.movedTo(t)
        known(t)
        if (reloadTarget != null) reloadTarget = t else if (life.standsAt == null) pendingStart = t
        seekOnOpen = true
    }

    /** From where the video is shown, or was just sent: a run of presses adds up. */
    private fun seekRelative(seconds: Int) { place()?.let { seek(it + seconds) } }

    /**
     * Whether mpv can reach [t] in what it holds of the conversion that is open: ahead up to
     * the end of the cache, behind as far as mpv says it still holds (its back buffer goes by
     * size: 16-32 MiB, half a minute of an 8 Mb/s conversion), or 15 s where it has not said.
     * Never before where the conversion began: mpv takes any such place for its first
     * picture, so "Back 10 seconds" at 0:20 of one asked for at 0:18 went to 0:18, every time
     * (2026-12-26).
     */
    private fun buffered(t: Double): Boolean {
        if (reloadTarget != null || pendingStart != null) return false // (it is not there yet)
        val pos = player.timePosSeconds() ?: return false
        val end = player.cacheEndSeconds() ?: return false
        return t <= end - 1.0 && conversionHolds(t, conversionBegins, player.heldFromSeconds() ?: (pos - 15.0))
    }

    /**
     * Every conversion is asked for here: of [sid] at the quality chosen, beginning at [at].
     * The item's fonts, when they are had apart: the conversion carries none and mpv reads
     * them from their folder (N1), at every restart as at the first open. (Its tracks and its
     * sound are what the server made of them: looked at once it is open.)
     */
    private fun askConversion(sid: String, at: Double, mediaToken: String) {
        conversionBegins = at
        player.play(conversionUrl(sid, quality, at, mediaToken), 0, transcoded = true, fontsDir = itemFonts)
    }

    private fun conversionUrl(sid: String, chosen: QualityOption, at: Double, mediaToken: String): String {
        val q = chosen.forFile(fileKbps)
        return app.api.transcodeUrl(sid, q.height, q.kbps, at, mediaToken, fontsApart = itemFonts != null, light = q.light)
    }

    /** [quality] as it is asked for of this file: a light stream is held under the file's own rate. */
    private val asked: QualityOption get() = quality.forFile(fileKbps)

    /** Ask the server for a new stream beginning at [at] (the old one is dropped; the server stops its ffmpeg). */
    private fun restartTranscode(at: Double) {
        if (takeComing() && !transcoding) { reopenSameItem(at); return }
        val sid = sourceId ?: return
        Timber.i("transcode %s from %.1f s", quality.key, at)
        transcoding = true
        applyLanguageOverrides()
        val mine = opensAt(at)
        life.reloadStarted(at) // the replaced stream's end is not the end of the episode
        openAskedMs = SystemClock.elapsedRealtime()
        val cached = app.api.cachedMediaToken(sid)
        if (cached != null) {
            askConversion(sid, at, cached)
        } else {
            // A download playing offline-first has no media token yet: fetch one, then switch.
            scope.launch {
                val token = runCatching { app.api.mediaToken(sid) }
                if (destroyed || mine != decided) return@launch // (back to the file, or on to another place, meanwhile)
                val from = begins(at)
                token.onSuccess { askConversion(sid, from, it) }
                    .onFailure {
                        Timber.w(it, "media token")
                        // A download goes back to its own file. For a stream it is an open that
                        // failed, whatever it was for: a change of quality with no token sat
                        // under a spinner for the reload's 20 s, and then the menu named a
                        // quality that was never asked for.
                        if (local) backToDownload(from) else openFailed(from, (it as? tv.roxy.tv.api.ApiException)?.code)
                    }
            }
        }
        watchReload()
    }

    /**
     * A stream that never loads (server busy: 503, or gone) must not leave the player stuck
     * switching. Counted for the stream asked for last only, and not while it waits for a
     * surface (the app was left): nothing is asked of the server then. The place stays where
     * the stream was asked to begin: a conversion over a slow line can still be on its way
     * (the server gives one 30 s to begin), and the bar went to 0:00 under it, with whatever
     * was asked for next beginning there.
     */
    private fun watchReload() {
        reloadWatch?.cancel()
        reloadWatch = scope.launch {
            var waited = 0L
            while (waited < RELOAD_WAIT_MS) { delay(500); if (!player.waitsForSurface) waited += 500 }
            if (destroyed || !life.reloadTimedOut()) return@launch
            val at = place() ?: 0.0
            Timber.w("reload at %.1f s did not start", at)
            if (local && transcoding) { backToDownload(at); return@launch }
            // Started while waiting for the server: wait again (and ask it again).
            waitingAt?.let { w -> reloadTarget = null; waitForServer(w); return@launch }
            flashOsd("Still waiting for the server to start the video", 4000)
        }
    }

    /**
     * Called twice a second while the session lives: keeps the player's sound on the output
     * that is in use. When and whether to act is [SoundOutputWatch]'s; this asks the device
     * and does what it says.
     */
    private fun followSoundOutput(tick: Long) {
        val now = SystemClock.elapsedRealtime()
        if (tick % 4 == 0L) {
            val route = AudioPassthrough.route(context)
            if (route != soundRoute) {
                if (soundRoute != null) soundWatch.reported(now)
                soundRoute = route
            }
        }
        if (soundWatch.lookDue(now) && player.soundOutputChanged(AudioPassthrough.forSetting(context, settings.passthrough).output())) soundWatch.changed()
        if (soundWatch.reloadNow(paused = player.isPaused(), canReload = life.canReloadForSound)) {
            val at = positionMs() / 1000.0
            if (life.audioOutputReload()) { Timber.i("sound output changed: reopening at %.1f s", at); reopenSameItem(at) } else soundWatch.changed()
        }
    }

    /**
     * The session's address changed under a stream from the server: reopened there now, where
     * it is, on its tracks and with its fonts folder, paused if it was paused. mpv would go on
     * reading the old address (and reconnecting to it) until its cache ran dry and the stall
     * watch gave up on it, 45 s of spinner later.
     */
    private fun followAddress() {
        if (destroyed) return
        measureAnew() // (another way to the server, another line)
        val now = app.api.baseUrl
        val settled = life.phase == PlaybackLifecycle.Phase.Playing && !switching && !reconnecting && waitingAt == null
        if (!AddressFollow.reopens(player.openUrl, now, streaming = !fromDisk, settled = settled)) return
        val at = place() ?: return
        Timber.i("server address changed: the stream reopens there at %.1f s", at)
        stallWatch.reset()
        if (transcoding) { restartTranscode(at); return }
        val sid = sourceId ?: return
        val mine = decided
        fun reopenWith(token: String) {
            if (destroyed || mine != decided || life.phase != PlaybackLifecycle.Phase.Playing) return
            directUrl = app.api.streamUrl(sid, token)
            reopenSameItem(place() ?: at) // (a seek made while the token was asked for is kept)
        }
        app.api.cachedMediaToken(sid)?.let { reopenWith(it); return }
        scope.launch { runCatching { app.api.mediaToken(sid) }.onSuccess { reopenWith(it) }.onFailure { Timber.w("server address changed: no media token (%s); the stream stays", it.message) } }
    }

    /**
     * The app is back on screen with a conversion open (see [MpvPlayer.Listener.onConversionPictureBack]):
     * asked for again where it is, paused if it was paused. One that is being opened again
     * now (a seek, a reconnect, the next episode) comes with its picture.
     */
    private fun reopenConversionForItsPicture() {
        if (destroyed || !transcoding || switching || reconnecting || waitingAt != null) return
        if (life.phase != PlaybackLifecycle.Phase.Playing) return
        val at = place() ?: return
        Timber.i("back on screen: the conversion is asked for again, with its picture, from %.1f s", at)
        stallWatch.reset()
        restartTranscode(at)
    }

    /** This item's stream reopened at [at] (a reload: its old stream's end is not the end). */
    private fun reopenSameItem(at: Double) {
        takeComing()
        if (transcoding) { restartTranscode(at); return }
        if (leftThePhone) { theServersCopy(at, null); return }
        opensAt(at)
        life.reloadStarted(at)
        openAskedMs = SystemClock.elapsedRealtime()
        playFile(directUrl, at.toInt())
        watchReload()
    }

    /** The item's own file at [url], on its tracks, from [start] ([goOnFrom]: opened beside what plays, see [goOnWith]). */
    private fun playFile(url: String, start: Int, goOnFrom: Double? = null) {
        val tracks = reloadTracks()
        // Come back to from a conversion, the file is a new one to the player: told what its sound
        // is, that goes out the right way at once. Opened as if nothing were known, surround
        // began decoded and was opened again as Dolby Digital: a second gap in it on a soundbar.
        val known = itemStreams.takeIf { player.lastWasConversion }
        val opensOn = known?.let { Sound.expected(it, tracks.aid, params.audioLangs) }
        player.play(url, start, transcoded = false, sid = tracks.sid, aid = tracks.aid, sidByPolicy = tracks.byPolicy, picture = itemPicture, audio = opensOn, audioTracks = known?.let { Sound.tracks(it) }, fontsDir = itemFonts, softwareVideo = itemSoftware, apart = itemApart, bytesPerSec = fileBytesPerSec, goOnFrom = goOnFrom)
    }

    /**
     * A download's lower-quality stream from the server failed, dropped or never started:
     * the file on this device takes over at [at], instead of "reconnecting" to a server
     * that may be a flight away. The chosen quality stays for streamed episodes after it.
     */
    private fun backToDownload(at: Double) {
        if (destroyed) return
        if (letGoOfThePhone()) { reconnect(at); return }
        Timber.w("download: the %s stream from the server is gone at %.1f s; playing the file", quality.key, at)
        reconnectJob?.cancel()
        waitJob?.cancel()
        stallWatch.reset()
        stallShown = false
        letComingGo()
        transcoding = false
        applyLanguageOverrides()
        reopenSameItem(at)
        flashOsd("That quality needs the server. Playing your download.", 5000)
        refreshUi(forceGlue = true)
    }

    private fun changeQuality(q: QualityOption) {
        if (sourceId == null || !app.prefs.session.value.isLoggedIn) return
        letGoOfThePhone()
        val shown = if (transcoding) quality else QualityOption.Original
        if (q.isAuto && (auto || local)) return
        if (!auto && q.key == (coming?.quality ?: shown).key) {
            // It plays already, and from here on because it was picked: what the settings ask for
            // had only not been worth it for this file, and came back with the next one.
            if (coming == null) { quality = shown; qualityFromSettings = false; autoQuality = false; interlacedStandInUsed = false }
            return
        }
        // A download with the server away has nothing else to play (the menu no longer
        // lists the others; this is a tap that raced the server going away).
        if (local && serverAway && !q.isOriginal) { flashOsd("Not connected to Roxy: playing your download", 4000); return }
        val pos = place() ?: position.positionSec
        qualityFromSettings = false
        auto = q.isAuto
        autoQuality = auto // picked by the viewer: no step down from here on
        interlacedStandInUsed = false // and the interlaced stand-in is theirs now
        Timber.i("quality -> %s at %.1f s", q.key, pos)
        letComingGo()
        // (Auto leaves what plays where nothing is known of the line: it looks from here on.)
        val to = if (!auto) q else autoBegins(sourceHeight, fileKbps, itemStandIn).let { if (it.guess) shown else it.quality }
        // (Back to what plays, before the other one was there: it plays on.)
        if (to.key == shown.key) quality = shown
        else if (!goesOver(Coming(to, "Changing to ${ui.qualityOptions.firstOrNull { it.key == to.key }?.label ?: to.label}…"))) {
            quality = to
            transcoding = !to.isOriginal
            applyLanguageOverrides()
            openInPlace(pos)
        }
        refreshUi()
    }

    /** What was chosen is opened in the place of what plays: nothing is seen or heard until it is there. */
    private fun openInPlace(at: Double) { if (transcoding) restartTranscode(at) else reopenSameItem(at) }

    // ---- another quality while the film plays on (see ChangeOver) ----

    /**
     * [c] is opened beside what plays, which goes on; false when the film cannot go on by
     * itself (paused, waiting, just sent somewhere, nearly over): it is opened in its place then.
     */
    private fun goesOver(c: Coming): Boolean {
        letComingGo()
        if (!ChangeOver.allowed || benchSwitch("debug.roxy.changeover") == "no") return false
        val sid = sourceId ?: return false
        if (life.phase != PlaybackLifecycle.Phase.Playing || waitingAt != null || refused != null || reloadTarget != null || pendingStart != null || soughtTo != null) return false
        if (!player.begunFor(0) || !player.hasSurface || player.isPaused() || player.isBuffering() || player.starved()) return false
        if (c.quality.isOriginal) return openBeside(c, "")
        app.api.cachedMediaToken(sid)?.let { return openBeside(c, it) }
        // (A download that plays from here has not needed one.)
        coming = c
        c.words?.let { flashOsd(it, 0) }
        comingLook = scope.launch {
            val token = runCatching { app.api.mediaToken(sid) }.getOrNull()
            if (!destroyed && coming === c && (token == null || life.phase != PlaybackLifecycle.Phase.Playing || !openBeside(c, token))) instead(c, "no token")
        }
        return true
    }

    private fun openBeside(c: Coming, mediaToken: String): Boolean {
        val sid = sourceId ?: return false
        val at = player.timePosSeconds() ?: return false
        val here = if (fromDisk) null else player.readAhead() ?: 0.0
        val left = endOfFile()?.let { it - at }
        // (What the last one took says nothing of a line that got slow since: the lighter one gets as long as the film lasts.)
        val lead = (if (c.trial == null) ChangeOver.lead(openTookMs.takeUnless { c.down }, here, left, player.speed()) else ChangeOver.tryLead(here, left, player.speed())) ?: return false
        val begins = at + lead
        val file = c.quality.isOriginal
        val url = if (file) directUrl else conversionUrl(sid, c.quality, begins, mediaToken)
        c.url = url
        val over = ChangeOver(begins)
        c.over = over
        c.askedMs = SystemClock.elapsedRealtime()
        coming = c
        Timber.i("%s is opened beside what plays, from %.1f s (%.1f s ahead)", c.quality.key, begins, lead)
        player.openAhead(url, begins.takeIf { file }, transcoded = !file, apart = file && itemApart, bytesPerSec = fileBytesPerSec)
        c.words?.let { flashOsd(it, 0) }
        keepShownSubtitles()
        comingLook = scope.launch {
            while (!destroyed && coming === c) { delay(ChangeOver.LOOK_MS); if (!destroyed && coming === c) lookAtComing(c, over) }
        }
        return true
    }

    private suspend fun lookAtComing(c: Coming, over: ChangeOver) {
        // At the film's end, or with its stream lost, whatever opens next takes the choice along (see takeComing).
        if (life.phase != PlaybackLifecycle.Phase.Playing) { if (c.trial != null) letComingGo() else { player.letGoAhead(); comingLook?.cancel() }; return }
        val place = player.timePosSeconds() ?: return
        val now = SystemClock.elapsedRealtime()
        val held = player.aheadHeld()
        if (!c.came && (held ?: 0.0) >= 1.0) { c.came = true; openTookMs = now - c.askedMs }
        fun plays() = !player.isPaused() && player.hasSurface
        val trial = c.trial
        if (trial != null) {
            if (held != null && held >= 0) trial.look(now, held, receivedBytes())
            when {
                // (Tried again when the film has played well for a while.)
                !plays() -> { letComingGo(); return }
                held != null && held < 0 -> { triedInVain(c, "it could not be opened", short = false); return }
                player.starved() || (player.readAhead() ?: 0.0) < AutoQuality.LEAST_AHEAD_SEC -> { triedInVain(c, "the film ran short", short = true); return }
                !trial.fastEnough(player.speed()) -> { if (place >= over.begins) triedInVain(c, "the film was there", short = true); return }
            }
        }
        when (val act = over.look(ChangeOver.Look(now, place, player.speed(), plays(), player.starved(), held, player.aheadLastKeyframe(), player.aheadNextKeyframe()))) {
            ChangeOver.Act.Wait -> {}
            is ChangeOver.Act.Take -> {
                if (act.inMs > 0) delay(act.inMs)
                // (Paused in that very moment: it goes on when the film does.)
                if (!destroyed && coming === c && life.phase == PlaybackLifecycle.Phase.Playing && plays()) goOnWith(c, over, act.at)
            }
            is ChangeOver.Act.GiveUp -> if (trial != null) triedInVain(c, act.why.name, short = false) else instead(c, act.why.name)
        }
    }

    /** The film is there: it goes on with the other stream from [at], which is here. */
    private fun goOnWith(c: Coming, over: ChangeOver, at: Double) {
        val url = c.url ?: return
        Timber.i("quality: %s goes on from %.2f s, %.1f s of it here", c.quality.key, at, over.begins + (player.aheadHeld() ?: 0.0) - at)
        coming = null // (its look ends by itself, and the stream is mpv's to take)
        comingLook = null
        besideShown = player.sidecarIndex(player.currentTrackId("sub"))
        quality = c.quality
        transcoding = !c.quality.isOriginal
        applyLanguageOverrides()
        opensAt(at)
        life.reloadStarted(at)
        openAskedMs = 0L
        quietUntil = SystemClock.elapsedRealtime() + QUIET_MS
        if (transcoding) {
            conversionBegins = over.begins
            player.play(url, 0, transcoded = true, sid = if (besideShown != null) 0 else null, fontsDir = itemFonts, goOnFrom = at)
        } else playFile(url, 0, goOnFrom = at)
        watchReload()
        slowLink.reset()
        if (c.trial != null) {
            up.had()
            c.trial.kbps?.let { lines.note(lineWay(), it, short = false) }
        }
        if (c.words != null && osd == c.words) { if (c.down) flashOsd(c.words) else flashOsd(null) }
        refreshUi()
        scope.launch { delay(QUIET_MS); if (!destroyed) refreshUi() }
    }

    /** Nothing comes of it that way ([why]): it is opened in the place of what plays. */
    private fun instead(c: Coming, why: String) {
        if (c.trial != null) { letComingGo(); return }
        val at = place() ?: position.positionSec
        Timber.w("quality: %s was not there in time (%s); opened in the film's place at %.1f s", c.quality.key, why, at)
        takeComing()
        openInPlace(at)
        refreshUi()
    }

    /** What was chosen last is what is opened next, whatever for: a change on its way is not waited for. True when there was one. */
    private fun takeComing(): Boolean {
        val c = coming ?: return false
        letComingGo()
        if (c.trial != null) return false // (nobody chose it)
        quality = c.quality
        transcoding = !c.quality.isOriginal
        applyLanguageOverrides()
        return true
    }

    private fun letComingGo() {
        val c = coming ?: return
        coming = null
        comingLook?.cancel()
        comingLook = null
        player.letGoAhead()
        if (c.words != null && osd == c.words) flashOsd(null)
    }

    /**
     * The subtitle file that is shown is kept on this device for the stream that comes: mpv
     * drops it with the old one, and asked for again it came a second or more after the
     * picture on a slow line, with no subtitles until then.
     */
    private fun keepShownSubtitles() {
        val n = player.sidecarIndex(player.currentTrackId("sub")) ?: return
        val f = itemSidecars.firstOrNull { it.streamIndex == n && it.source.startsWith("http") } ?: return
        scope.launch {
            val here = withContext(Dispatchers.IO) { keepSubtitles(f, java.io.File(app.cacheDir, "subtitles-kept"), app.api.http) } ?: return@launch
            if (!destroyed) itemSidecars = itemSidecars.map { if (it == f) here else it }
        }
    }

    /** Mobile data, a metered hotspot: the "on mobile data" default applies. */
    private fun onMeteredNetwork(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /**
     * Whether [q], from the settings or picked for the episode before, is worth a conversion
     * of this file ([QualityOption.worthIt]): the settings' is a round figure and gives way to
     * a file a fifth past it; a pick, and what the link was measured to carry, does not.
     */
    private fun worthTranscoding(q: QualityOption, src: tv.roxy.tv.api.MediaSource?): Boolean =
        src == null || q.worthIt(sourceKbps(src).toInt(), QualityOption.classHeight(src.streams), slack = if (qualityFromSettings) 1.2 else 1.0)

    private fun sourceKbps(src: tv.roxy.tv.api.MediaSource): Double {
        val ms = src.durationMs ?: 0L
        return if (src.size > 0 && ms > 0) src.size * 8.0 / (ms / 1000.0) / 1000.0 else 0.0
    }

    /**
     * Play/pause from a key or button; after a refusal or the reconnects gave up, it tries again
     * instead. Not a Pause ([play] false): that one is for when the video is back.
     */
    fun playPause(play: Boolean? = null) {
        if (play != false && (commitScrub() || retryRefused() || retryAfterGivingUp())) return
        if (play == null) player.togglePause() else player.setPaused(!play)
        showControls()
    }

    fun showControls() {
        if (host.inPip) return
        controlsVisible = true
        scheduleHide()
    }

    /** Left or Right with nothing on the screen: the controls, with the remote on the bar whatever else is there (Skip). */
    fun showBar() { onBar = true; showControls() }

    fun hideControls() {
        cancelScrub()
        onBar = false
        hideJob?.cancel()
        controlsVisible = false
        sheet = Sheet.None
    }

    /**
     * The page's window lost focus with the video playing: it may be about to shrink into the
     * PiP window (see MainActivity.onWindowFocusChanged), so the transport controls go. An
     * open settings sheet stays: on the page it is a window of its own, and opening it is
     * itself what takes the focus from the page.
     */
    fun windowLostFocus() {
        if (sheet == Sheet.None) hideControls()
    }

    /** Auto-hide unless paused or a sheet is open (YouTube behaviour). */
    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(AUTO_HIDE_MS)
            if (!ui.paused && sheet == Sheet.None && scrubTarget == null) { controlsVisible = false; onBar = false }
        }
    }

    /**
     * The app's pages have come into view around the playing video (the phone's player was
     * docked over them): the place reached is sent now, and the pages reload once it has
     * arrived. They used to reload when they were come back to from the player's page; under
     * a player that is a layer over them they are never left, and showed a Resume button and
     * a Continue Watching card as they were before the video was opened.
     */
    fun pagesInView() {
        reportProgress("tick")
        reporter.refreshLists()
    }

    /** POST /v1/me/progress with the current position (see ProgressReporter). Its sending runs on the app scope, so a final report survives the host. */
    fun reportProgress(reason: String, atSec: Double? = null) {
        val id = itemId ?: return
        if (!app.prefs.session.value.isLoggedIn) return
        // Mid-switch the player still holds the previous episode (see changingItem); only a
        // caller that names the position (a reconnect of the new file) may report.
        if (changingItem && atSec == null) return
        val pos = reportPosition(atSec, reloadTarget, pendingStart, soughtTo ?: runCatching { player.timePosSeconds() }.getOrNull(), life.standsAt) ?: return
        // Subtitles the viewer turned off (here or on an earlier watch) are reported as -1,
        // so the next start honours it. No track because the language policy chose none is
        // not a choice: null leaves the saved one unchanged. While another stream opens the
        // tracks are still the old one's, which may be numbered otherwise: none are reported.
        val (audioIndex, subIndex) = runCatching {
            reportedStreams(
                audioStream = if (switching) null else player.currentStreamIndex("audio"),
                subOn = player.currentTrackId("sub") > 0,
                subStream = if (switching) null else player.currentStreamIndex("sub"),
                subOffChosen = subPick?.off == true || (subPick == null && savedSubsOff),
                subSidecar = player.sidecarIndex(player.currentTrackId("sub")),
                savedSub = savedSubIndex.takeIf { subPick == null },
            )
        }.getOrDefault(null to null)
        if (audioIndex != null) itemStreams?.firstOrNull { it.type == "audio" && it.index == audioIndex }?.let { heard = id to it }
        // The version playing and its length: the server decides "watched" by them, and finds
        // the version by its length when an offline copy is sent after the item was recreated.
        // Its size says what file the track numbers are of (it may be another one there by now).
        val r = reporter.report(reason, id, pos, audioIndex, subIndex, sourceId, knownDuration()?.let { (it * 1000).toLong() }, fileSize.takeIf { it > 0 }) ?: return
        app.remote.reportState(id, title, r.positionMs, reason == "pause" || reason == "stop" || (reason != "resume" && ui.paused))
        // A pause or stop is when the launcher's Watch Next row should show this title at this position.
        if (reason == "pause" || reason == "stop") {
            val durationMs = (ui.durationSec * 1000).toLong()
            app.scope.launch { (app.items[id] ?: runCatching { app.api.item(id) }.getOrNull())?.let { WatchNext.publish(app, it, r.positionMs, durationMs) } }
        }
    }

    private fun flashOsd(text: String?, holdMs: Long = 2500) {
        osdJob?.cancel()
        osd = text
        if (text != null && holdMs > 0) {
            osdJob = scope.launch { delay(holdMs); osd = null }
        }
    }

    /**
     * The host went to the background: report and pause so audio does not keep playing.
     * Always, PiP or not: entering PiP only pauses the activity, so a stop is the PiP
     * window closed or the screen turned off in PiP, when isInPictureInPictureMode may
     * still say true; skipping the pause then left audio playing with nothing on screen.
     */
    fun onStop() {
        cancelScrub() // (nobody said to go there)
        reportProgress("stop")
        player.setPaused(true)
    }

    // ---- driven from another device ("Play on") ----
    // (The one there does not see that the bar is being used here: they mean the video as it stands.)
    fun remotePause(paused: Boolean) { main.post { if (!destroyed) { cancelScrub(); if (paused || (!retryRefused() && !retryAfterGivingUp())) player.setPaused(paused); refreshUi(forceGlue = true) } } }
    fun remoteToggle() { main.post { if (!destroyed) { if (cancelScrub()) player.setPaused(false) else if (!retryRefused() && !retryAfterGivingUp()) player.togglePause(); refreshUi(forceGlue = true) } } }
    fun remoteSeekTo(seconds: Int) { main.post { if (!destroyed) actions.seekTo(seconds.toDouble()) } }
    fun remoteSeekBy(seconds: Int) { main.post { if (!destroyed) actions.seekBy(seconds) } }
    fun remoteNext() { main.post { if (!destroyed) playNext() } }
    fun remoteStop() { main.post { if (!destroyed) { reportProgress("stop"); host.back() } } }
    fun positionMs(): Long {
        // While the next episode loads, mpv's clock is still the previous one's.
        // Its own place is where it was asked to begin, or where the viewer has gone in it since.
        if (changingItem) return ((reloadTarget ?: pendingStart ?: life.standsAt ?: 0.0) * 1000).toLong()
        return ((runCatching { place() }.getOrNull() ?: 0.0) * 1000).toLong()
    }

    /** Reports this player's state for "Play on" right away (after a handed-over play is up). */
    fun reportStateNow() { itemId?.let { app.remote.reportState(it, title, positionMs(), ui.paused) } }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        // A replacement session may already be up (the phone page builds the new one before
        // the old one is disposed): only the active session clears the shared state.
        if (app.remote.activePlayer === this) {
            app.remote.activePlayer = null
            app.remote.reportState(null, "", 0, false)
            app.server.playerActive.value = false
        }
        comingLook?.cancel(); countdownJob?.cancel(); hideJob?.cancel(); osdJob?.cancel(); flashJob?.cancel(); reconnectJob?.cancel(); waitJob?.cancel(); reloadWatch?.cancel(); endWaitJob?.cancel(); seekReportJob?.cancel(); statsJob?.cancel()
        main.removeCallbacks(skipAtStart)
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        runCatching { context.getSystemService(android.media.AudioManager::class.java)?.unregisterAudioDeviceCallback(soundDevices) }
        glue.release()
        player.listener = null
        player.destroy()
        if (app.fonts.room === roomForFonts) app.fonts.room = null
        scope.cancel()
        // What a closed session held goes with it: a press handler of its page can outlive
        // it in Compose's accessibility cache (the controls' buttons capture the session), and
        // the session it holds then held its host (the activity, the page), its previews, its
        // lists and lines until the next close (six-area audit L11).
        previewsOf(null)
        host = Closed
        statsLines = emptyList(); fontLog = emptyList()
        segments = emptyList(); chapters = emptyList(); next = null; atHand = null; nextCard = null; advisory = null
        itemSubs = emptyList(); itemSidecars = emptyList(); itemCopies = emptyList()
    }

    /** The host of a closed session: nothing of the page or the activity it was on. */
    private object Closed : Host {
        override fun back() {}
    }
}

/**
 * How long a player waiting for the server waits before its [look]-th look (from 0): 5 s,
 * then half as long again each time up to 30 s. It looked every 5 s however long the server
 * was away, also with the app left (six-area audit L4; the music's wait grows the same way).
 */
internal fun serverWaitMs(look: Int): Long {
    var ms = 5_000.0
    repeat(look.coerceAtMost(10)) { ms *= 1.5 }
    return ms.toLong().coerceAtMost(30_000L)
}

/**
 * A viewer's track pick, carried to the next episode by language, kind (subtitles) and title.
 * [sidecar]: it was a subtitle file beside the video (the server's stream number of it), so
 * it is carried to such a file again (see [sidecarPlan]).
 */
internal data class TrackPick(val off: Boolean, val lang: String, val kind: String, val title: String, val sidecar: Int? = null)

/**
 * Whether a conversion that began at [begins] and is held from [heldFrom] on can be gone back
 * in to [t]. A blink before its first picture is its first picture: not worth another
 * conversion, as long as that one is still held.
 */
internal fun conversionHolds(t: Double, begins: Double, heldFrom: Double): Boolean =
    t >= maxOf(begins, heldFrom) || (t >= begins - 0.3 && heldFrom <= begins + 0.1)

/** mpv track ids to open a file on: null = mpv's own (alang/slang) choice; sid 0 = none. */
/**
 * The tracks a file is opened on (null: mpv's own choice). [byPolicy]: [sid] is the language
 * policy's, worked out from the server's list before the load: the player looks at it again
 * with the file's own list and switches only if that says otherwise (see [loadTracks]).
 */
internal data class TrackIds(val sid: Int?, val aid: Int?, val byPolicy: Boolean = false)

/**
 * The tracks to open a file on, from the server's stream list: the viewer's pick in this
 * session, the item's saved choice, and with neither the language policy itself
 * ([policySidBeforeLoad]). Found on the TV (2026-12-19): with nothing saved the subtitle
 * was left to after the load, so the policy's switch made mpv go back ~11 s for the new
 * track and a resumed episode decoded and dropped that video before its picture (Dress-Up
 * Darling at 5:22: 1.0-1.7 s to the picture, and 4.0-4.8 s once the server let mpv read the
 * file's index only at the first seek, which the switch then landed in). Not for an added
 * file the plan shows ([sidForLoad] opens on none), nor for the adb override.
 */
internal fun loadTracks(start: SubtitleStart, plan: SidecarPlan, streams: List<tv.roxy.tv.api.MediaStream>, subPick: TrackPick?,
                        savedAudioIndex: Int?, audioPick: TrackPick?, params: PlayerSession.Params): TrackIds {
    val aid = preloadAid(savedAudioIndex, audioPick, streams)
    val chosen = preloadSid(start, subtitleInfos(streams), subPick)
    val policy = if (chosen == null && start == SubtitleStart.Policy && plan !is SidecarPlan.Select && params.forceSid <= 0)
        policySidBeforeLoad(streams, aid, params.subMode, params.subLangs, params.audioLangs, params.anime) else null
    return TrackIds(sid = sidForLoad(plan, chosen ?: policy), aid = aid, byPolicy = policy != null && plan !is SidecarPlan.Select)
}

/**
 * The language policy's subtitle track ([MpvTracks.chooseSubtitle]) for a file not open
 * yet: its own subtitle tracks as mpv will number and name them, from the server's list
 * (the sniffed language where there is one, as [languageOverrides] gives mpv), and the
 * language of the audio it will open on ([aid], else mpv's own choice by [audioLangs]).
 * 0 for none; null when the list has no subtitle track of the file's own (nothing to choose).
 */
internal fun policySidBeforeLoad(streams: List<tv.roxy.tv.api.MediaStream>, aid: Int?, mode: String, subLangs: List<String>,
                                 audioLangs: List<String>, anime: Boolean): Int? {
    val subStreams = streams.filter { it.type == "subtitle" }
    val subs = subtitleInfos(streams).zip(subStreams).filter { !it.first.isExternal }.map { (s, m) ->
        MpvPlayer.Track(id = s.mpvId, type = "sub", lang = s.effectiveLanguage, title = s.title, codec = s.codec,
            isDefault = m.isDefault, isForced = s.isForced, isHearingImpaired = s.isHearingImpaired)
    }
    if (subs.isEmpty()) return null
    val audio = streams.filter { it.type == "audio" && !it.isExternal }
    val opened = aid?.let { audio.getOrNull(it - 1) }
        ?: MpvTracks.audioMpvOpens(audio.map { it.language.orEmpty().lowercase() to it.isDefault }, audioLangs)?.let { audio[it] }
    val audioLang = opened?.let { MpvTracks.audioLanguage(it.language.orEmpty().lowercase(), it.title.orEmpty()) }.orEmpty()
    return MpvTracks.chooseSubtitle(subs, mode, subLangs, audioLang, anime)?.id ?: 0
}

/** Which subtitle track a file starts on. */
sealed interface SubtitleStart {
    /** The viewer's pick earlier in this session (carried from episode to episode). */
    data object CarryPick : SubtitleStart
    /** The item's saved "off". */
    data object Off : SubtitleStart
    /** The item's saved track (the server's stream number). */
    data class Saved(val streamIndex: Int) : SubtitleStart
    /** Nothing chosen: the language policy decides. */
    data object Policy : SubtitleStart
}

/**
 * The viewer's pick in this session wins; then the item's saved choice ("off" or a track); then the policy.
 * In a conversion too: which of its tracks is the saved one is known (see [ConversionTracks]). It
 * was left out there, and a stream stepped down over a slow line went on in the settings' language.
 */
internal fun subtitleStart(sessionPick: Boolean, savedOff: Boolean, savedIndex: Int?): SubtitleStart = when {
    sessionPick -> SubtitleStart.CarryPick
    savedOff -> SubtitleStart.Off
    savedIndex != null && savedIndex > 0 -> SubtitleStart.Saved(savedIndex)
    else -> SubtitleStart.Policy
}

/**
 * The (audio, subtitle) stream numbers a progress report saves for the item: the file's
 * own numbering (what the server stores and the next start opens on; of a conversion's
 * tracks too, see [ConversionTracks]), -1 for subtitles the viewer turned off, null to leave
 * the saved one alone.
 *
 * [subSidecar]: the subtitle showing is a file beside the video, with this number at the
 * server. That number is sent (the file is not part of the stream; mpv's own number for it is
 * its place in that file, 0). [savedSub]: the item's saved
 * subtitle, where the viewer chose nothing since. A track that is showing only because
 * the saved one was not found (the policy's) is not sent over it.
 */
internal fun reportedStreams(
    audioStream: Int?, subOn: Boolean, subStream: Int?, subOffChosen: Boolean,
    subSidecar: Int? = null, savedSub: Int? = null,
): Pair<Int?, Int?> {
    val showing = subSidecar ?: subStream
    val sub = when {
        subOn -> showing?.takeIf { savedSub == null || it == savedSub }
        subOffChosen -> -1
        else -> null
    }
    return audioStream to sub
}

/**
 * The mpv subtitle id to open the file on (0 = none), or null to leave it to the policy
 * after the load. Found on the TV: switching tracks once the file was open made mpv go
 * back ~11 s for the new track's subtitles, and a resumed episode then decoded and dropped
 * those 11 s of video first (2.5 s more before the picture). Chosen before the load, from
 * the server's list, there is nothing to switch. The file's own tracks only: an added
 * (external) file's number is not known before the load.
 */
internal fun preloadSid(start: SubtitleStart, subs: List<SubtitleInfo>, pick: TrackPick? = null): Int? = when (start) {
    SubtitleStart.Off -> 0
    is SubtitleStart.Saved -> subs.firstOrNull { !it.isExternal && it.index == start.streamIndex }?.mpvId
    // This session's pick, matched as after the load (language, kind, then title) on the
    // server's list; no match leaves it to after the load, which still has the last word.
    SubtitleStart.CarryPick -> pick?.let { p ->
        if (p.off) 0 else {
            val same = subs.filter { !it.isExternal && it.effectiveLanguage == p.lang && MpvTracks.subtitleKind(it.title, it.isForced) == p.kind }
            (same.firstOrNull { it.title == p.title } ?: same.firstOrNull())?.mpvId
        }
    }
    SubtitleStart.Policy -> null
}

/**
 * The mpv audio id to open the file on, or null for mpv's alang choice: this session's
 * pick (by language, then title, as after the load), else the item's saved stream. mpv
 * numbers audio tracks 1..N in the order the server lists the audio streams. Opened on the
 * right track there is no switch after the load, which re-ran the subtitle policy and moved
 * the subtitle off the track the file was opened on.
 */
internal fun preloadAid(savedIndex: Int?, pick: TrackPick?, streams: List<tv.roxy.tv.api.MediaStream>): Int? {
    val audio = streams.filter { it.type == "audio" }
    fun idOf(i: Int) = if (i < 0 || audio[i].isExternal) null else i + 1
    if (pick != null) {
        val lang = audio.indices.filter { audio[it].language.orEmpty().lowercase() == pick.lang }
        return (lang.firstOrNull { audio[it].title.orEmpty() == pick.title } ?: lang.firstOrNull())?.let { idOf(it) }
    }
    if (savedIndex == null) return null
    return idOf(audio.indexOfFirst { it.index == savedIndex })
}

/**
 * The number of the track among [streams] that is the sound [heard] in another file of the same
 * video: its language and title, else its language (releases name the same dub differently),
 * never a commentary unless that is what was heard. Null: there is none, or its language is
 * not known.
 */
internal fun soundLike(heard: tv.roxy.tv.api.MediaStream, streams: List<tv.roxy.tv.api.MediaStream>): Int? {
    val lang = heard.language.orEmpty().lowercase().takeIf { it.isNotEmpty() && it != "und" } ?: return null
    val same = streams.filter { it.type == "audio" && !it.isExternal && it.language.orEmpty().lowercase() == lang }
    return (same.firstOrNull { it.title.orEmpty() == heard.title.orEmpty() } ?: same.firstOrNull { !besideTheFilm(it.title) })?.index
}

/** A commentary, or a description for the blind: in the language of the film, and not its sound. */
private fun besideTheFilm(title: String?) = title.orEmpty().let { it.contains("comment", ignoreCase = true) || it.contains("descri", ignoreCase = true) }

/**
 * Whether a video opens with its controls up. On a page (the phone: [fullscreen] is not
 * null) it opens with them away and only the spinner over it, as YouTube's does, and a tap
 * brings them: they were up at the start, Pause over the spinner while it loaded (Drew
 * 2026-12-17). The TV's player opens with them, as before.
 */
internal fun controlsAtStart(fullscreen: Boolean?): Boolean = fullscreen == null

