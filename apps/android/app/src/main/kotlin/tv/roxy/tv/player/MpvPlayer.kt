package tv.roxy.tv.player

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import dev.jdtech.mpv.MPVLib
import timber.log.Timber
import tv.roxy.tv.data.Languages
import java.io.File
import java.util.ArrayDeque

/**
 * Thin wrapper over libmpv (dev.jdtech.mpv:libmpv 1.0.0 = mpv 0.41.0, libplacebo 7.360.1);
 * grew out of the Phase 1a player spike.
 *
 * Wiring follows mpv-android's BaseMPVView and Findroid's MPVPlayer:
 *  - options are set before init(); the surface is attached in surfaceCreated and the vo is
 *    (re)enabled there; surfaceDestroyed sets vo=null and detaches.
 *  - the file is loaded only once a surface exists.
 *  - libmpv calls back on its own event thread: what it reports is kept there ([MpvMirror]),
 *    and every [Listener] call is posted to the main thread.
 *  - the main thread never asks mpv anything and never waits for it: what mpv is, is read
 *    from what it last reported; what it is told goes through [MpvCalls], a thread of the
 *    player's own. (The one wait left is for mpv to let go of a surface, and it has an end.)
 *
 * Font setup (fonts.conf + FONTCONFIG_FILE, aliases, colour-emoji rejection) and the
 * track policy were validated on real hardware; change them only with the test matrix.
 * The 2026-10-31 audit (docs/research/tv-player-audit-2026-10-31.md) explains the rest.
 */
class MpvPlayer(
    context: Context,
    private val options: Options,
    private val fontsDir: File,
    private val displayRefreshRate: Float,
) : SurfaceHolder.Callback, MPVLib.EventObserver, MPVLib.LogObserver {

    companion object {
        /** Forget the codecs passthrough failed on, for every sound output (the setting was touched). */
        fun resetPassthroughMemory(context: Context) =
            PassthroughMemory.forgetAll(context.applicationContext.getSharedPreferences("audio", Context.MODE_PRIVATE))

        /** The mpv `hwdec` value for a setting: "auto" = zero-copy MediaCodec, copy mode as the fallback. */
        fun mpvHwdec(setting: String): String = when (setting) {
            "auto", "" -> "mediacodec,mediacodec-copy"
            else -> setting
        }

        /** ?mt= / api_key= / token= (and similar) query values, and auth headers, in a log line. */
        private val SECRET_QUERY = Regex("""(?i)([?&;](?:mt|api_key|apikey|token|access_token|secret)=)[^&\s"'<>]+""")
        private val SECRET_HEADER = Regex("""(?i)((?:X-Roxy-Media-Token|X-Api-Key|Authorization|X-Emby-Token)\s*:\s*)[^\s,"']+""")
        /** ffmpeg / mpv saying the server refused the open with 400/401/403 (e.g. "HTTP error 401 Unauthorized"); not 404. */
        private val HTTP_4XX = Regex("""(?i)(HTTP error 40[013]\b|Server returned 40[013]\b|\b40[013] (?:Unauthorized|Forbidden|Bad Request))""")

        private const val FLAG = MPVLib.MpvFormat.MPV_FORMAT_FLAG
        private const val WHOLE = MPVLib.MpvFormat.MPV_FORMAT_INT64
        private const val NUMBER = MPVLib.MpvFormat.MPV_FORMAT_DOUBLE
        private const val TEXT = MPVLib.MpvFormat.MPV_FORMAT_STRING

        /**
         * What mpv is asked to report, and in which form: libmpv sends each once when it is
         * asked and then at every change (compared in that form), so the player's state is
         * known without one read of mpv (see [MpvMirror]). Everything the controls show and
         * the session watches is here; what is not (the stats overlay's figures) is read
         * off the main thread ([readStats]).
         */
        internal val OBSERVED: List<Pair<String, Int>> = listOf(
            "pause" to FLAG, "paused-for-cache" to FLAG, "seeking" to FLAG, "core-idle" to FLAG, "eof-reached" to FLAG, "idle-active" to FLAG,
            // The picture's time: an event a frame, which is nothing beside a read that waits.
            "time-pos" to NUMBER, "duration" to NUMBER,
            "speed" to NUMBER, "panscan" to NUMBER, "mute" to FLAG,
            "demuxer-cache-time" to NUMBER, "demuxer-cache-duration" to NUMBER, "demuxer-cache-idle" to FLAG, "cache-speed" to WHOLE,
            // As text too (JSON, four times a second at most): read only when somebody seeks in a conversion ([heldFromSeconds]).
            "demuxer-cache-state" to TEXT,
            // As text mpv gives the whole list at once (JSON): MpvMirror reads its parts.
            MpvMirror.TRACKS to TEXT,
            "video-params/gamma" to TEXT, "video-params/w" to WHOLE, "video-params/h" to WHOLE, "video-params/dw" to WHOLE, "video-params/dh" to WHOLE,
            "video-format" to TEXT, "hwdec-current" to TEXT, "container-fps" to NUMBER,
            "audio-out-params/format" to TEXT,
            // A stream opened beside the one that plays (our mpv/0022; see [openAhead]).
            AHEAD to NUMBER, AHEAD_LAST to NUMBER, AHEAD_NEXT to NUMBER,
        )

        private const val AHEAD = "open-ahead"
        private const val AHEAD_LAST = "open-ahead-last"
        private const val AHEAD_NEXT = "open-ahead-next"

        /** libswresample's options for every resampling mpv does (see [start]): 64 taps, cut off at 0.985. */
        internal const val RESAMPLER = "filter_size=64,cutoff=0.985"

        /** mpv's `video-sync-max-audio-change` with Smooth Motion, in percent (see [start]). */
        internal const val SMOOTH_MAX_AUDIO_CHANGE = "0.5"

        /** What is asked of mpv once more when a file has loaded (see [readLoaded]). */
        private val AT_LOAD = listOf(MpvMirror.TRACKS, "time-pos", "duration", "container-fps")

        /** fonts.conf as this run of the app last wrote (or found) it: written again only when it changes. */
        private val FONTS_CONF_LOCK = Any()
        @Volatile private var fontsConfWritten: String? = null

        /** [line] with token values replaced by "***", for logcat, Timber and the subtitle/font diagnostics. */
        fun redactSecrets(line: String): String =
            if (line.isEmpty()) line else line.replace(SECRET_QUERY, "$1***").replace(SECRET_HEADER, "$1***")
    }

    data class Options(
        /** "auto" (mediacodec, then mediacodec-copy) | "mediacodec" | "mediacodec-copy" | "no" */
        val hwdec: String = "auto",
        /** "gpu"; "gpu-next" only from the adb bench extra (its libplacebo leaks GL syncs, see the audit). */
        val vo: String = "gpu",
        /** mpv `ao` list. aaudio freezes video after seeks with libmpv 1.0.0 (Findroid #1246). */
        val ao: String = "audiotrack,opensles",
        /** Start position in seconds (skip intros when checking subtitle rendering). */
        val startSeconds: Int = 0,
        /** Preferred audio languages, first wins. Owner default: English dub, else Japanese. */
        val audioLangs: List<String> = listOf("eng", "en", "jpn", "ja"),
        /** Preferred subtitle languages (every spelling of the one preference). */
        val subLangs: List<String> = listOf("eng", "en"),
        /** Anime (AniList-matched): a dub in your language pairs with the signs & songs track. */
        val anime: Boolean = false,
        /**
         * Which subtitle track to pick among the preferred language: "full" = the dialogue
         * track whatever the audio, "signs" = signs & songs over an anime dub, "foreign" =
         * subtitles only on foreign audio, "none" = off. See [chooseSubtitle].
         */
        val subMode: String = "full",
        /** Explicit subtitle track id (mpv numbering) for the first file only; overrides the policy when > 0. */
        val forceSid: Int = 0,
        /**
         * What the sound output takes when the player is made (see [SoundOutput]); it can
         * change while the player lives ([soundOutputChanged]). Nothing passed through and
         * no PCM surround = everything is decoded here, as on a phone.
         */
        val sound: SoundOutput = SoundOutput(),
        /** Frame interpolation (display-resample + oversample): smooths 24 fps on a 60 Hz panel, costs GPU. */
        val smoothMotion: Boolean = false,
        /** HDR video goes to the screen as HDR (decoder straight to the surface) at the cost of styled subtitles. */
        val hdrNative: Boolean = false,
        /** The display takes HDR10/HLG; [hdrNative] only applies when it does. */
        val hdrDisplay: Boolean = false,
        /** A TV: frame-rate hints may switch the display mode (a short blank), which a TV wants. */
        val tv: Boolean = false,
        /** Little RAM (under 3 GB): a smaller back buffer (readAheadOptions) and subtitle cache. */
        val lowRam: Boolean = false,
        /** mpv logs at verbose level (the stats overlay's decoder log); otherwise warnings only. */
        val verboseLog: Boolean = false,
    )

    /**
     * Language overrides keyed by mpv subtitle id, from Roxy Server's content sniffing.
     * Set before the file loads; the policy consults it instead of the container tag.
     */
    @Volatile
    var subtitleLanguageOverrides: Map<Int, String> = emptyMap()

    /**
     * The item's own subtitle tracks that play from the server's copy (see [streamCopies]):
     * mpv id of the file's track -> the server's number of it. Set before the file loads;
     * each load of the file itself takes them ([copies]), a conversion's or a download's none.
     */
    @Volatile
    var subtitleCopies: Map<Int, Int> = emptyMap()

    /** One entry of mpv's track-list. */
    data class Track(val id: Int, val type: String, val lang: String, val title: String, val codec: String, val isDefault: Boolean, val isForced: Boolean, val isHearingImpaired: Boolean = false)

    /** Every call arrives on the main thread. */
    interface Listener {
        fun onFileLoaded() {}
        /** The loaded file finished or was replaced (also when the next episode loads over it). */
        fun onEndFile() {}
        /** The newest file could not be opened (server down, 404, unreadable). */
        fun onLoadFailed() {}
        /** Playback ran to the end of what mpv could read (keep-open holds the last frame). */
        fun onEofReached() {}
        fun onPauseChanged(paused: Boolean) {}
        /** Waiting on the network, a seek, or a (re)load; the controls show a spinner. */
        fun onBufferingChanged(buffering: Boolean) {}
        /** Native HDR output switched on (true) or off for this file; on, the page lays [subtitleSurface] over the picture. */
        fun onHdrNative(active: Boolean) {}
        /** mpv gave the subtitle surface of a native-HDR picture up (see [subtitleSurfaceRefused]). */
        fun onSubtitleSurfaceRefused() {}

        /**
         * Passthrough never started for this file's audio (see [watchPassthrough]); the codec
         * is decoded here from now on. True: the listener reopens the file at [atSec] itself,
         * as one of its own reloads, so the old file's end is not taken for a lost
         * connection or the end of the episode. False: the player reopens it.
         */
        fun onPassthroughFailed(atSec: Double): Boolean = false

        /**
         * The native HDR output could not show this file's picture (its decoder did not
         * open there: sound over a black picture). The file is opened on the normal output
         * from now on; true: the listener reopens it at [atSec] itself, as for a passthrough
         * failure, and says so.
         */
        fun onNativeHdrFailed(atSec: Double): Boolean = false

        /**
         * A surface is back under a conversion whose picture was given up with the last one.
         * For a file mpv goes back and reads the picture from where the sound is; a
         * conversion cannot be gone back in, and what was read ahead while the picture was
         * off has none: it stayed black, minutes long, with the sound playing on
         * (2026-12-26). The listener asks for the conversion again from where it is.
         */
        fun onConversionPictureBack() {}

        /**
         * A track of the file was turned on (another subtitle, another sound, the picture come
         * back), and mpv may read the file again from the keyframe before where it is: all it had
         * read ahead, of every track, is dropped (demux.c, initiate_refresh_seek). The film may
         * stand for that moment on any line, as after a seek. Most changes of a subtitle or a
         * sound read nothing again (demuxer-keep-tracks); soon after a skip mpv cannot be sure
         * that it holds every line that is on screen, and then it does.
         */
        fun onReadsAgain() {}
    }

    var listener: Listener? = null

    /** The application's context: the player needs nothing of an activity's, and holds none (L11). */
    private val context: Context = context.applicationContext

    private val main = Handler(Looper.getMainLooper())

    /** Runs [block] on the main thread unless the player is gone by then. */
    private fun post(block: () -> Unit) { main.post { if (!destroyed) block() } }

    // mpv's folders: made by the calls' thread in [start], which is the first to need them
    // (their making read and wrote the disk on the main thread at every player's open: L10).
    private val configDir by lazy { File(context.filesDir, "mpv").apply { mkdirs() } }
    private val cacheDir by lazy { File(context.cacheDir, "mpv").apply { mkdirs() } }

    /** What mpv last said of itself (see [MpvMirror]): what every getter here reads. mpv starts with no file. */
    private val said = MpvMirror(OBSERVED.toMap()).apply { said("idle-active", true) }

    /** The way into mpv (see [MpvCalls]): what it is told is told on a thread of its own, in order, and nobody waits. */
    private val mpv: MpvCalls = MpvCalls(MPVLib.create(context.applicationContext) ?: error("MPVLib.create returned null"), said)
    private var surfaceReady = false
    private var surface: Surface? = null
    private var pendingUrl: String? = null

    /** Last libass / decoder / audio log lines, newest last (the stats overlay). */
    private val fontLog = ArrayDeque<String>()
    private val fontLogMax = 40

    // The flags the callbacks themselves go by (the rest of what mpv reports is in [said]).
    @Volatile private var pausedFlag = false
    @Volatile private var cacheFlag = false
    @Volatile private var seekingFlag = false
    @Volatile private var idleFlag = true
    @Volatile private var lastBuffering = false

    /**
     * The sound output as the bench switches make it: `adb shell setprop debug.roxy.spdif
     * ac3,dts` (or `none`), `debug.roxy.spdifraw yes|no`, `debug.roxy.encode yes|no`
     * (no = as an output that takes PCM surround).
     */
    private fun benched(out: SoundOutput): SoundOutput {
        val codecs = sysprop("debug.roxy.spdif")?.let { if (it == "none") emptyList() else it.split(',') } ?: out.passthrough
        val pcm = when (sysprop("debug.roxy.encode")) { "yes" -> 0; "no" -> maxOf(out.pcmChannels, 6); else -> out.pcmChannels }
        return out.copy(passthrough = codecs, raw = sysprop("debug.roxy.spdifraw")?.let { it == "yes" } ?: out.raw, pcmChannels = pcm)
    }

    /** What the sound output takes now (see [soundOutputChanged]). */
    private var output: SoundOutput = benched(options.sound)

    /** The codecs passthrough failed on, on this sound output. */
    private var passthroughMemory = PassthroughMemory.of(context, output.key)

    /** The viewer's timing offsets, kept on this device (see [Offsets]). */
    private val offsets = OffsetStore.of(context)
    /** The viewer's sound offset in force, ms: for this output and the way the track goes there. */
    private var audioDelaySet = offsets.audio(Offsets.audioKey(output.device, SoundWay.Decoded))

    /** The display's rate as the player was last told it (see [setDisplayFps]). */
    @Volatile private var displayFpsNow: Double = displayRefreshRate.toDouble()
    /** The film's own rate as the session asked the display for it (see [hintFrameRate]); 0 while not known. */
    @Volatile private var filmFps = 0f
    /**
     * What the sound is held back for the display's queue while a display sync is in force, ms
     * (see [displaySyncDelayMs]): mpv's `audio-delay` is this and the viewer's own offset.
     */
    @Volatile private var syncDelayMs = 0
    /** When the display's rate last changed (elapsedRealtime): the overlay's measured rate is a mix of both for a while. */
    @Volatile private var displayChangedAt = 0L

    /**
     * The codecs passed through on this output: its list without any that already failed
     * on it (see [watchPassthrough]). A bench list (`debug.roxy.spdif`) is taken as it is.
     */
    private var spdif: List<String> = passable(output)

    private fun passable(out: SoundOutput): List<String> =
        if (sysprop("debug.roxy.spdif") != null) out.passthrough else out.passthrough.filter { !passthroughMemory.failed(it) }

    /**
     * The codecs the sound output refused for the file that plays (see [checkOutput]):
     * decoded for this file only, nothing remembered.
     */
    private var refusedHere: Set<String> = emptySet()
    private val outputCheck = OutputCheck()

    /** The output with what failed on it taken out: what a track's way is chosen from. */
    private fun outputNow(): SoundOutput = output.copy(passthrough = spdif - refusedHere)

    /** Bench switch for audio work on a device: `adb shell setprop debug.roxy.af <filters>`. */
    private val benchAf: String? = sysprop("debug.roxy.af")

    /** How the playing track's sound goes out, and the track it was chosen for (see [setSound]). */
    private var soundWay: SoundWay = SoundWay.Decoded
    private var soundTrack: Sound.Track? = null
    /** What mpv's `audio-spdif`, `audio-samplerate`, `audio-channels`, `ad-lavc-o`, `af` and `video-sync` hold now. */
    private var spdifSet: List<String> = spdif
    private var rateSet: Int = 0
    private var channelsSet: String = Sound.channelsFor(output)
    private var decoderSet: String = ""
    private var afSet: String = benchAf.orEmpty()
    private var syncSet: String = Sound.videoSyncFor(SoundWay.Decoded, options.smoothMotion)

    /** The playback speed (mpv's `speed`, kept from file to file): at another than 1 every track is decoded (see [Sound.wayFor]). */
    private var speedNow = 1.0

    /** The last things that happened to the sound, newest last, for the diagnostics panel. */
    private val soundEvents = ArrayDeque<String>()

    private fun soundEvent(text: String) {
        val at = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        soundEvents.addLast("$at $text")
        while (soundEvents.size > SoundReport.EVENTS) soundEvents.removeFirst()
    }

    /**
     * Sets the way [track]'s sound goes out: mpv's passthrough list (a track that is
     * decoded although the output takes its codec is taken off it) and its filter chain
     * (the encoder, for [SoundWay.AsDolbyDigital] only). Main thread.
     */
    private fun setSound(track: Sound.Track?, why: String) {
        val out = outputNow()
        val way = Sound.wayFor(track, out, speedNow)
        val codecs = Sound.passthroughFor(track, way, out)
        val rate = Sound.rateFor(track, way, out)
        // Surround for an output that takes stereo is folded here, under full scale (Sound.foldsToStereo).
        val channels = Sound.channelsFor(out, track, way)
        // An AC-3 track decoded here at the level the soundbar's decoder gives it (Sound.decoderOptionsFor).
        val decoder = Sound.decoderOptionsFor(track, way, "ac3" in output.passthrough)
        // The encoder for surround sent as Dolby Digital, and a fold held under full scale
        // where the library can (Sound.filtersFor).
        val af = Sound.filtersFor(track, way, out, Libmpv.HAS_LIMITER, benchAf)
        val sameTrack = track == soundTrack
        soundTrack = track
        val said = Sound.describe(track, way) + if (Sound.foldsToStereo(track, way, out)) ", folded to stereo here" else ""
        if (way == soundWay && codecs == spdifSet && rate == rateSet && af == afSet && channels == channelsSet && decoder == decoderSet) {
            // Nothing of mpv's to change; another track going the same way is still news for the panel.
            if (!sameTrack) soundEvent("$said ($why)")
            return
        }
        // What is in mpv's chain for decoded sound only (the fold, its layout) is taken out
        // before a stream is let through, and put in once the track is decoded: a fold
        // cannot take a stream, and mpv turns a filter that fails off (its f_output_chain).
        fun layout() {
            if (channels != channelsSet) {
                channelsSet = channels
                mpv.setPropertyString("audio-channels", channels)
            }
            if (af != afSet) {
                afSet = af
                mpv.setPropertyString("af", af)
            }
        }
        val asAStream = way == SoundWay.Untouched || way == SoundWay.Core
        if (asAStream) layout()
        // Before the passthrough list: a change of that opens the decoder again, with these.
        if (decoder != decoderSet) {
            decoderSet = decoder
            mpv.setPropertyString("ad-lavc-o", decoder)
        }
        if (codecs != spdifSet) {
            spdifSet = codecs
            mpv.setPropertyString("audio-spdif", codecs.joinToString(","))
        }
        if (rate != rateSet) {
            rateSet = rate
            mpv.setPropertyString("audio-samplerate", rate.toString())
        }
        if (!asAStream) layout()
        if (way != soundWay) {
            soundWay = way
            followVideoSync()
            followAudioDelay()
            if (way != SoundWay.Decoded) scheduleOutputCheck()
        }
        Timber.i("sound: %s (%s)", said, why)
        soundEvent("$said ($why)")
    }

    /**
     * Smooth Motion's sync for the way the sound goes now (see [Sound.videoSyncFor]): a
     * passthrough stream cannot be resampled to the display, and mpv turned the blending
     * off with it, silently; frames are dropped or repeated instead. The native HDR output
     * has a sync of its own (see [enterNativeHdr]).
     */
    private fun followVideoSync() {
        if (!options.smoothMotion || hdrActive) { followSyncDelay(); return }
        // On a phone the vote for the film's rate (hintFrameRate) puts the panel at a whole
        // multiple of it (24 or 120 for 23.976): nothing to blend, and the sound's clock gives
        // every frame its refreshes (see Sound.videoSyncFor).
        val sync = Sound.videoSyncFor(soundWay, smooth = true, wholeMultiple = !options.tv && wholeMultiple(displayFpsNow, filmFps * speedNow))
        if (sync != syncSet) {
            syncSet = sync
            mpv.setPropertyString("video-sync", sync)
            soundEvent("Smooth Motion: $sync")
        }
        followSyncDelay()
    }

    /** The sound held back for the display's queue while a display sync is in force (see [displaySyncDelayMs]). */
    private fun followSyncDelay() {
        val ms = displaySyncDelayMs(syncSet, displayFpsNow)
        if (ms == syncDelayMs) return
        syncDelayMs = ms
        applyAudioDelay()
        Timber.i("video sync %s at %.3f Hz: the sound held back %d ms for the display's queue", syncSet, displayFpsNow, ms)
        soundEvent(if (ms == 0) "sound no longer held back for the display" else "sound held back $ms ms for the display's queue")
    }

    /** mpv's `audio-delay`: the viewer's offset and the display's queue. */
    private fun applyAudioDelay() = mpv.setPropertyDouble("audio-delay", (audioDelaySet + syncDelayMs) / 1000.0)

    /**
     * The sound as it is now, for the diagnostics panel (the stats overlay): the way the
     * playing track goes out, what the output takes, what mpv has open ([read]: asked of
     * mpv off the main thread, see [readStats]), and the last things that happened. Main thread.
     */
    fun soundReport(read: SoundRead): List<String> = SoundReport.lines(
        way = Sound.describe(soundTrack, soundWay),
        output = output.about,
        failed = output.passthrough - spdif.toSet(),
        ao = read.ao,
        format = read.format,
        rate = read.rate,
        channels = read.channels,
        filters = read.filters,
        sync = read.sync,
        events = soundEvents.toList(),
    )

    /** What mpv has open for the sound, as [readStats] read it. */
    class SoundRead(val ao: String?, val format: String?, val rate: Int?, val channels: String?, val filters: String, val sync: Double?)

    /** The stats overlay's figures as mpv gave them: the picture's and the sound's. */
    class StatsRead(val picture: MpvStats, val sound: SoundRead)

    /**
     * What the stats overlay shows: asked of mpv itself, some forty reads that each wait for
     * mpv's core, so by a thread that may wait, never the main one (which is told so in the
     * log). Null once the player is gone. mpv is not destroyed under it (the lock is the
     * one [destroy] takes).
     */
    fun readStats(): StatsRead? = synchronized(subAddLock) {
        if (destroyed) return null
        val now = mpv.now
        StatsRead(snapshot(), SoundRead(
            ao = now.string("current-ao"),
            format = now.string("audio-out-params/format"),
            rate = now.double("audio-out-params/samplerate")?.toInt(),
            channels = now.string("audio-out-params/hr-channels"),
            filters = now.string("af").orEmpty(),
            sync = now.double("avsync"),
        ))
    }

    /**
     * The audio track mpv plays now, in its own words; null without one. mpv learns a
     * track's profile only from its first packets: until then [known]'s stands in, when it
     * is the same track by codec and channels.
     */
    private fun playingAudio(known: Sound.Track?): Sound.Track? {
        val codec = str("current-tracks/audio/codec")?.lowercase() ?: return null
        val channels = dbl("current-tracks/audio/demux-channel-count")?.toInt() ?: 0
        val same = known?.takeIf { it.codec == codec && it.channels == channels }
        val profile = str("current-tracks/audio/codec-profile")?.takeIf { it.isNotEmpty() } ?: same?.profile
        val rate = dbl("current-tracks/audio/demux-samplerate")?.toInt()?.takeIf { it > 0 } ?: same?.rate ?: 0
        return Sound.Track(codec, channels, profile, rate)
    }

    /** Looks at the track that plays and sets the way its sound goes out. Main thread. */
    private fun refreshSound(why: String, known: Sound.Track? = soundTrack) = setSound(playingAudio(known), why)

    /**
     * The sound output is another than the player was made for, or takes other things (a
     * soundbar switched off or on, headphones, another output chosen): from the next file
     * opened, sound goes out by what it takes now. True when something changed; the
     * session then opens the playing file again where it was. Main thread.
     */
    fun soundOutputChanged(out: SoundOutput): Boolean {
        val now = benched(out)
        if (destroyed) return false
        // Another output that takes the same (headphones for the speaker): its own sound
        // offset, and nothing to open again.
        if (now.device != output.device) { output = output.copy(device = now.device); followAudioDelay() }
        if (now == output) return false
        Timber.i("sound output changed: %s -> %s", output, now)
        soundEvent("the sound output changed: ${now.about}")
        output = now
        passthroughMemory = PassthroughMemory.of(context, now.key)
        spdif = passable(now)
        mpv.setPropertyString("audiotrack-raw-passthrough", if (spdif.isNotEmpty() && now.raw) "yes" else "no")
        channelsSet = Sound.channelsFor(now)
        mpv.setPropertyString("audio-channels", Sound.channelsFor(now))
        mpv.setPropertyString("audiotrack-pcm-float", if (now.pcmChannels >= 6 && !now.pcmFloat) "no" else "yes")
        setSound(soundTrack, "the sound output changed")
        followAudioDelay()
        return true
    }

    /** mpv's `audio-delay` follows the output and the way the track goes there (see [Offsets.audioKey]). */
    private fun followAudioDelay() {
        val ms = offsets.audio(audioKey())
        if (ms == audioDelaySet) return
        audioDelaySet = ms
        applyAudioDelay()
        soundEvent("sound offset ${Offsets.label(ms)}")
    }

    private fun audioKey(): String = Offsets.audioKey(output.device, soundWay)

    /** The sound's offset now, ms: positive = the sound later than the picture. */
    fun audioDelayMs(): Int = audioDelaySet

    /** Moves the sound [byMs] later (earlier when negative), for this output and way, kept on the device. */
    fun stepAudioDelay(byMs: Int) {
        if (destroyed) return
        offsets.setAudio(audioKey(), Offsets.stepped(offsets.audio(audioKey()), byMs, Offsets.AUDIO_MAX_MS))
        followAudioDelay()
    }

    fun resetAudioDelay() {
        if (destroyed) return
        offsets.setAudio(audioKey(), 0)
        followAudioDelay()
    }

    /** What the sound offset is kept for, for the menu's foot. */
    fun audioDelayFor(): String = "Kept on this device for this sound output, " +
        if (soundWay == SoundWay.Decoded) "for sound decoded here." else "for sound sent to it as Dolby Digital or DTS."

    /** Moves the subtitles [ms] later (earlier when negative): mpv's `sub-delay`, which lasts from file to file until set again. */
    fun setSubtitleDelay(ms: Int) { if (!destroyed) mpv.setPropertyDouble("sub-delay", ms / 1000.0) }

    private fun sysprop(name: String): String? = benchSwitch(name)

    /** The vo in use: [Options.vo], or mediacodec_embed while a file plays as native HDR. */
    @Volatile private var activeVo: String = options.vo
    @Volatile private var hdrActive = false

    /** mpv's options and its start: the first thing asked of it, made like every other call on the calls' thread. */
    private fun start() {
        fun opt(name: String, value: String) {
            val rc = mpv.setOptionString(name, value)
            if (rc < 0) Timber.w("mpv option %s=%s rejected (%d)", name, value, rc)
        }
        // fontconfig inside libass only reads the file named by FONTCONFIG_FILE (there is no
        // /etc/fonts on Android): ours is written, and the variable set, before mpv starts
        // (libass reads it when the first subtitles are set up, after this).
        runCatching { useFontsConf(configDir, cacheDir) }.onFailure { Timber.w(it, "fonts.conf") }

        opt("config", "yes")
        opt("config-dir", configDir.path)
        opt("gpu-shader-cache-dir", cacheDir.path)
        opt("icc-cache-dir", cacheDir.path)

        opt("profile", "fast")
        // The fast profile turns dither off: mpv renders in floats and writes the picture
        // into an 8-bit surface, so each pixel was rounded and a 10-bit gradient (68% of the
        // library is 10-bit: anime encoded so to keep dark fades smooth) became 8-bit bands.
        // Ordered dither keeps all 79 of 80 10-bit steps of a ramp told apart where rounding
        // kept 23, for one texture read a pixel in the last pass (decoding audit H3, 2026-12-20).
        // `adb shell setprop debug.roxy.dither no|ordered|fruit` for the A/B (clear with '""').
        opt("dither", sysprop("debug.roxy.dither") ?: "ordered")
        opt("vo", options.vo)
        opt("gpu-context", "android")
        opt("opengl-es", "yes")
        // "auto" lists the zero-copy path first: frames stay on the GPU (AImageReader interop)
        // and libass still draws over them. Copy mode cannot carry 10-bit frames on many SoCs.
        // mpv's own hwdec=auto would never pick it (auto-safe since 0.40).
        opt("hwdec", mpvHwdec(options.hwdec))
        opt("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        // gpu-next's film grain shader flips planes on GLES with this libplacebo (Findroid #1322).
        if (options.vo == "gpu-next") opt("vd-lavc-film-grain", "cpu")
        opt("ao", sysprop("debug.roxy.ao") ?: options.ao)
        opt("audio-set-media-role", "yes")
        if (spdif.isNotEmpty()) opt("audio-spdif", spdif.joinToString(","))
        if (spdif.isNotEmpty() && output.raw) opt("audiotrack-raw-passthrough", "yes")
        // Bench switches for the sound output's own side (tools/libmpv-patches/mpv/0004, 0005):
        // `adb shell setprop debug.roxy.aopause flush` pauses as libmpv p10 did (a pause threw
        // away the sound queued and the soundbar lost the stream; `keep` is the default), and
        // `debug.roxy.ptdelay latency|timestamp` counts the latency below a passthrough track
        // (`head`, the default, counts none, as before).
        sysprop("debug.roxy.aopause")?.let { opt("audiotrack-pause", it) }
        sysprop("debug.roxy.ptdelay")?.let { opt("audiotrack-passthrough-delay", it) }
        // mpv/0014: `debug.roxy.aostart no` reads the whole track's worth of sound at once and
        // takes the sound as begun at play(), as libmpv p15 did (an underrun and a picture held
        // 6 refreshes after every seek on the TV).
        sysprop("debug.roxy.aostart")?.let { opt("audiotrack-start-estimate", it) }
        // Decoded surround to an output that takes it unmixed: in its layouts and its format.
        if (output.pcmChannels >= 6) {
            opt("audio-channels", Sound.channelsFor(output))
            if (!output.pcmFloat) opt("audiotrack-pcm-float", "no")
        }
        // Decoded sound goes to the output as floats. mpv's Android output opens a float
        // track only for a decoder that gives floats, and 16 bits for every other: a DTS-HD
        // MA, TrueHD or 24-bit FLAC track (their decoders give 32-bit integers) lost its
        // lower eight bits, cut off without dither (a -80 dBFS tone came out with 12.7%
        // distortion: Kodi audit, 2026-12-19). A float holds 24 bits exactly. Sound that is
        // sent as a stream is not touched by this, and an output that takes surround only
        // as 16 bits still gets them (audiotrack-pcm-float, below).
        opt("audio-format", "float")
        // mpv's own resampler settings (16 taps, cut off at 0.80 of the highest pitch) took
        // the top octave off every track it resamples, which with Smooth Motion is every
        // decoded one (-3.3 dB at 18 kHz, -9.2 dB at 20 kHz: the same audit). Kodi's
        // default, flat within 0.4 dB to 22 kHz.
        opt("audio-swresample-o", RESAMPLER)
        benchAf?.let { opt("af", it) }
        // The viewer's sound offset for this output (decoded sound: no track has a way yet),
        // and with Smooth Motion the display's queue (see displaySyncDelayMs).
        syncDelayMs = displaySyncDelayMs(syncSet, displayFpsNow)
        if (audioDelaySet + syncDelayMs != 0) opt("audio-delay", "%.3f".format(java.util.Locale.ROOT, (audioDelaySet + syncDelayMs) / 1000.0))

        if (options.smoothMotion) {
            // Blends frames to the display's rate: 24 fps on a 60 Hz panel without 3:2 judder.
            opt("video-sync", "display-resample")
            opt("interpolation", "yes")
            opt("tscale", "oversample")
            // After every seek or stall the sound starts about a display frame off the
            // picture, and mpv brings it back by at most an eighth of a percent of speed:
            // 13-18 s each time (the audit's model). Half a percent (nine hundredths of a
            // semitone, for those few seconds) is back in about four.
            opt("video-sync-max-audio-change", SMOOTH_MAX_AUDIO_CHANGE)
        } else {
            opt("video-sync", "audio")
        }
        // mpv cannot read the refresh rate on Android; the session updates it after a mode switch.
        opt("display-fps-override", "%.3f".format(java.util.Locale.ROOT, displayRefreshRate))

        opt("cache", "yes")
        opt("cache-pause-initial", "yes")
        // How much of a stream is held ahead (readAheadOptions): a minute, within 64 MiB, on
        // every device. Bench switches to try others: `adb shell setprop debug.roxy.cachebytes
        // 32MiB`, `debug.roxy.cachesecs 1000`; the socket's receive buffer, `debug.roxy.rcvbuf
        // 1048576` (on mobile data a seek waits behind what the old connection still has on
        // its way: a phone check first). Clear each with `'""'`.
        for ((name, value) in readAheadOptions(options.lowRam, sysprop("debug.roxy.cachebytes"), sysprop("debug.roxy.cachesecs"))) opt(name, value)
        // The other subtitles and sounds of a file are read with it anyway: their packets are
        // kept (mpv/0025), and one that is turned on goes on with them. Without it mpv threw
        // away all it had read ahead and read the file again from 11 s before the picture, which
        // stood for about a second on a fast line and for 5 to 8 s on one of twice the file's
        // rate. They take at most a quarter of what may be held ahead, and part of it.
        // `adb shell setprop debug.roxy.keeptracks no` for the old way.
        opt("demuxer-keep-tracks", sysprop("debug.roxy.keeptracks") ?: "yes")
        // mpv already turns on ffmpeg's HTTP reconnect; this covers resets and timeouts too.
        opt("stream-lavf-o", streamOptions(sysprop("debug.roxy.rcvbuf")))
        // HTTPS streams are verified against the system's trusted certificates (libmpv p16:
        // ffmpeg/0003, mpv/0016); `debug.roxy.tlsverify no` takes any certificate, as before.
        sysprop("debug.roxy.tlsverify")?.let { opt("tls-verify", it) }

        // Subtitles: render ASS exactly as authored, never override styles. The bundled
        // fonts are found through fontconfig (writeFontsConf lists their folder), which
        // opens a font only when a subtitle asks for it. They are NOT given as
        // sub-fonts-dir: libass then read all of them (39 MB) into memory before every
        // file could start, about 0.4 s on the TV. That option holds only a file's own
        // fonts, when it is opened with them apart (Fonts.kt, set at each load).
        opt("sub-ass-override", "no")
        // mpv's default sid=auto only picks a track that is flagged default/forced or
        // matches slang; fansub MKVs often flag nothing, so prefer English subs explicitly.
        // Audio: English dub first (owner's preference), Japanese otherwise. The subtitle
        // choice is derived from the chosen audio in [applyTrackPolicy].
        opt("slang", options.subLangs.joinToString(","))
        opt("alang", options.audioLangs.joinToString(","))
        if (options.startSeconds > 0) opt("start", options.startSeconds.toString())
        // A track in the viewer's language or none: mpv's own choice at the open otherwise
        // falls back to any track flagged default, in any language (a French one, then
        // replaced by the policy once open or once the English file beside it is added).
        opt("subs-fallback", "no")
        opt("sub-scale-with-window", "yes")
        opt("sub-use-margins", "no")
        opt("embeddedfonts", "yes")
        // Bench switches for how styled subtitles are rendered (tools/libmpv-patches/libass/0001,
        // mpv/0008, 0009, 0010): `adb shell setprop debug.roxy.subhold no` asks libass for every
        // frame again, as before (a frame that cannot have changed is kept by default),
        // `debug.roxy.subahead no` renders them on the thread that shows the picture, as before
        // (by default a thread of their own renders them, ahead where it can, and a picture
        // that is playing does not wait for them), and `debug.roxy.subflat 0` hands every
        // frame's images to the GPU one by one, as before (by default a frame whose images are
        // together more than 2.5 times the picture's size is drawn into one picture first).
        sysprop("debug.roxy.subhold")?.let { opt("sub-ass-hold-frames", it) }
        sysprop("debug.roxy.subahead")?.let { opt("sub-render-ahead", it) }
        sysprop("debug.roxy.subflat")?.let { opt("sub-ass-flatten", it) }
        // libass renders a frame's events on threads of its own (libmpv p16: one a core, at most
        // four); `debug.roxy.subthreads 1` on one, as before, or another count.
        sysprop("debug.roxy.subthreads")?.let { opt("sub-ass-threads", it) }
        // What libass may keep of what it rendered, held down on a device short of memory
        // (SubtitleCacheOptions.kt; `debug.roxy.subcache <MB>` to try another limit, 0 for none).
        for ((name, value) in subtitleCacheOptions(options.lowRam, sysprop("debug.roxy.subcache"))) opt(name, value)
        // The file's own clock, as the server, the web and every conversion count it: the
        // linked opening and ending files of an ordered-chapter release are never served, and
        // looking for them opened the stream a second time (about 100 ms more a start on a
        // slow link, for 503 files here) to build a timeline of the file's own parts.
        opt("ordered-chapters", "no")

        opt("force-window", "no")
        opt("idle", "yes")
        opt("keep-open", "always")
        opt("save-position-on-quit", "no")
        opt("ytdl", "no")
        // mpv's own Lua scripts (its on-screen controls, stats page, console, menus):
        // the app draws its own and sends mpv no script command, yet each one started
        // a thread and a Lua state with every player.
        for (name in BUILTIN_SCRIPTS) opt(name, "no")
        opt("load-scripts", "no")
        opt("input-default-bindings", "no")
        // Verbose logs cost a JNI call and a logcat line each, and mpv's own lines carry the
        // stream URL with its media token; only the stats overlay asks for them.
        opt("msg-level", logLevel(options.verboseLog))

        mpv.init()
        Timber.i("mpv initialised: hwdec=%s vo=%s ao=%s spdif=%s%s smooth=%s lowRam=%s", mpvHwdec(options.hwdec), options.vo, options.ao, spdif, (if (spdif.isNotEmpty() && output.raw) " raw" else "") + (if (outputNow().encodeSurround) " +encode" else "") + (if (output.pcmChannels >= 6) " pcm=${output.pcmChannels}" else ""), options.smoothMotion, options.lowRam)
    }

    private fun logLevel(verbose: Boolean) = if (verbose) "all=v,ass/libass=v,sub=v" else "all=warn,vd=info,ad=info,ao=info,sub=info"

    /** Verbose mpv logging while the stats overlay is up. */
    fun setVerboseLog(on: Boolean) = setStr("msg-level", logLevel(on))

    // ---- playback control ----

    /** Start position for the next loaded file; the first file takes it from [Options.startSeconds]. */
    @Volatile private var startSeconds: Double = options.startSeconds.toDouble()

    /** The pending file is a server transcode (starts where the server began it, keeps the file's clock). */
    @Volatile private var pendingTranscode = false

    /**
     * Load [url]; [start] applies to this file only (the next-episode queue plays several files on one player).
     * [transcoded]: a server transcode stream, which already begins at the wanted position
     * and carries the original file's timestamps; mpv must not rebase them to 0.
     */
    /**
     * [sid]: the subtitle track to open the file on (0 = none; null = mpv's slang choice,
     * then the policy once it is open). [aid]: the audio track (null = mpv's alang choice).
     * A transcode numbers its tracks itself: never preselected.
     * [picture]: what the server says of the file's picture, when it is HDR (see
     * [startNative]); a transcode is ordinary video whatever its source was.
     */
    internal fun play(url: String, start: Int = options.startSeconds, transcoded: Boolean = false, sid: Int? = null, aid: Int? = null, sidByPolicy: Boolean = false, picture: KnownPicture? = null,
                      audio: Sound.Track? = null, audioTracks: List<Sound.Track>? = null, fontsDir: String? = null, softwareVideo: Boolean = false,
                      apart: Boolean = fontsDir != null, bytesPerSec: Long = 0, resume: Boolean = false, goOnFrom: Double? = null) {
        if (destroyed) return
        // [goOnFrom]: this address is open already, beside what plays ([openAhead]), and is gone
        // on with from this place of the film, exactly (a conversion too, which is otherwise
        // played from its own beginning).
        // [resume]: the item's own first open at its saved place (not a reload, a reconnect or a
        // seek's restart, which go on where the picture is): see resumeAtKeyframe.
        pendingResume = resume
        // [audio]: the track the file is expected to open on, so its sound goes out the right
        // way from the first frame (null: not known, looked at once it is open).
        // [audioTracks]: all of the file's, as mpv numbers them (null: not known), for what
        // mpv itself learns late (a track's profile).
        pendingAudio = audio
        pendingAudioTracks = audioTracks
        startSeconds = goOnFrom ?: if (transcoded) 0.0 else start.toDouble()
        pendingTranscode = transcoded
        // (None at all is none in a conversion too: the subtitles come from a file beside it.)
        pendingSid = if (transcoded) sid?.takeIf { it == 0 } else sid
        pendingSidByPolicy = !transcoded && sid != null && sidByPolicy
        pendingAid = if (transcoded) null else aid
        pendingPicture = if (transcoded) null else picture
        // [fontsDir]: the file's own fonts in a folder (Fonts.kt): it is opened with them
        // apart (attachments=apart), and mpv is given them from there. A conversion too: one
        // asked for with them apart carries none (RoxyApi.transcodeUrl), and mpv reads them
        // from the folder at every restart (a far seek, a step down, a reconnect).
        pendingFontsDir = fontsDir
        // [apart]: a Matroska file on the server is asked for as the server's view of it for
        // players (attachments=apart): its fonts stepped over, when it has any and they are
        // in [fontsDir], and the tags at its end no longer sent for at every open (Fonts.kt).
        pendingApart = apart && !transcoded
        // [bytesPerSec]: what the file takes of the link (0: not known), for how far a seek
        // reads back for its subtitles (SubtitlePreroll).
        pendingBytesPerSec = if (transcoded) 0 else bytesPerSec
        // [softwareVideo]: a picture no hardware decoder can be named for (see
        // needsSoftwareDecoding): decoded in software, for this file only. A conversion is
        // the server's H.264.
        pendingSoftware = softwareVideo && !transcoded
        pendingUrl = url
        asked++
        loadWhenFree()
    }

    /**
     * Another stream is decided on and will be asked for soon (a token is asked for first, or a
     * lost connection given a moment): one still on its way before it is nobody's any more. It
     * opened meanwhile and was taken for the one that was wanted: the video played on at the
     * last quality with the menu naming the new one.
     */
    fun forgetComing() { pendingUrl = null; asked++ }

    // ---- another stream beside the one that plays (our mpv/0022) ----

    /**
     * Opens [url] beside the file that plays, and reads it from [at] on (null: from its own
     * beginning, a conversion's); [play] with the same address then goes on with what is here,
     * without a wait. Meanwhile the file that plays reads 3 s ahead and leaves the rest of the
     * line to the other. The rest is as in [play]; what mpv reads when it opens a stream
     * is set here, before it does.
     */
    internal fun openAhead(url: String, at: Double?, transcoded: Boolean, apart: Boolean, bytesPerSec: Long) {
        if (destroyed) return
        val (address, token) = addressed(apartAddress(url, apart, transcoded))
        val mine = ++aheadAsked
        Timber.i("opening ahead: %s from %s", url.substringBefore("?"), at?.let(::startOption) ?: "its beginning")
        mpv.setPropertyString("http-header-fields", tokenHeader(token))
        // (Of the file that plays, whose own come back with its end: what the other one reads them for is its opening.)
        for ((name, value) in openAheadOptions(if (transcoded) 0 else bytesPerSec, http = address.startsWith("http"), conversion = transcoded))
            mpv.setPropertyString("file-local-options/$name", value)
        mpv.command(if (at == null) arrayOf(AHEAD, address) else arrayOf(AHEAD, address, startOption(at)))
        // What was said of another one before this is over: asked of mpv itself, once it has
        // this one (its events of the old one may still be on their way).
        mpv.post {
            for (name in listOf(AHEAD, AHEAD_LAST, AHEAD_NEXT)) said.said(name, mpv.now.double(name))
            aheadTold = mine
        }
    }

    /** The other stream is not wanted any more: its connection is closed. */
    fun letGoAhead() {
        if (destroyed) return
        aheadAsked++
        mpv.command(arrayOf(AHEAD, ""))
    }

    private var aheadAsked = 0
    @Volatile private var aheadTold = 0

    /** A figure of the stream asked for with [openAhead] last; null while mpv has not begun with it. */
    private fun ahead(name: String): Double? = if (aheadTold == aheadAsked) dbl(name) else null

    /** Seconds of it that are here, from where it is read; 0 while it opens, below 0 when it could not be opened; null when there is none. */
    fun aheadHeld(): Double? = ahead(AHEAD)

    /** Its last keyframe at or before the place of the film, and the first after it, as far as it is here. */
    fun aheadLastKeyframe(): Double? = ahead(AHEAD_LAST)
    fun aheadNextKeyframe(): Double? = ahead(AHEAD_NEXT)

    /** There is a surface to show a picture on. */
    val hasSurface: Boolean get() = surfaceReady

    @Volatile private var pendingSoftware = false
    /** The last load was decoded in software by its own option: a retry of that load is too. */
    @Volatile private var lastSoftware = false


    @Volatile private var pendingApart = false
    @Volatile private var pendingBytesPerSec = 0L
    /** As the last loadfile was made: a retry of that load is made the same way. */
    @Volatile private var lastBytesPerSec = 0L

    @Volatile private var pendingFontsDir: String? = null
    /** The fonts folder the last loadfile was given: a retry of that load opens with it too. */
    @Volatile private var lastFontsDir: String? = null

    /**
     * The fonts a file was opened without have come (over a slow line it is opened before
     * them: FontStore): [from] is the folder it was opened with, [to] the one with all of
     * them. mpv makes the subtitles anew from the lines it has read, without a seek (the lines on
     * screen stay: our mpv/0021). Only for the file that was opened with [from].
     */
    fun fontsCame(from: String, to: String) {
        if (destroyed) return
        if (pendingUrl != null && pendingFontsDir == from) { pendingFontsDir = to; return }
        if (pendingUrl != null || lastFontsDir != from) return
        lastFontsDir = to
        Timber.i("fonts: all of the file's fonts are here; the subtitles are drawn with them from now on")
        mpv.setPropertyString("sub-fonts-dir", to)
    }

    @Volatile private var pendingPicture: KnownPicture? = null
    @Volatile private var pendingAudio: Sound.Track? = null
    @Volatile private var pendingAudioTracks: List<Sound.Track>? = null
    /** The playing file's audio tracks as the server lists them, by mpv's numbers; empty when not known. */
    private var fileAudioTracks: List<Sound.Track> = emptyList()

    /** What the server says of the track mpv plays now. */
    private fun knownAudio(): Sound.Track? = fileAudioTracks.getOrNull(currentTrackId("audio") - 1)
    /** The load under way began on the native output: its START_FILE does not put the normal one back. */
    private var nativeFromStart = false

    @Volatile private var pendingSid: Int? = null
    @Volatile private var pendingAid: Int? = null
    @Volatile private var preselectedSid: Int? = null
    /** [pendingSid] / [preselectedSid] is the language policy's, worked out before the load (PlayerSession.loadTracks): looked at again once the file is open. */
    @Volatile private var pendingSidByPolicy = false
    @Volatile private var preselectedByPolicy = false
    @Volatile private var lastLoadByPolicy = false
    /** The tracks the last loadfile was given: a retry of that load (token in the URL) opens on them too. */
    @Volatile private var lastLoadSid: Int? = null
    @Volatile private var lastLoadAid: Int? = null
    private var lastUrl: String? = null
    /** A file was asked for and waits for a surface to be shown on ([surfaceCreated] opens it). */
    val waitsForSurface: Boolean get() = !surfaceReady && pendingUrl != null
    /** The address the last file was opened from (where a stream is read; the server's address in it, see AddressFollow). */
    val openUrl: String? get() = lastUrl
    private var lastTranscoded = false
    /** What was opened last is a conversion, whose sound says nothing of the file's own. */
    internal val lastWasConversion: Boolean get() = lastTranscoded

    // Load bookkeeping. mpv is told of one file at a time: the next waits until mpv has begun
    // the last (START_FILE, after the END_FILE of what it replaces). Told of a second one
    // while it still lets the old file go, mpv never begins the first and says nothing of it:
    // the count of files on their way then stayed too high for good, and a stream that would
    // not open was not noticed, under an endless spinner. An END_FILE between START_FILE and
    // FILE_LOADED with no newer file told means the file failed to open.
    /** How many files mpv was told of, and how many of them it has begun. */
    @Volatile private var toldFiles = 0
    @Volatile private var begunFiles = 0
    private val fileOnItsWay: Boolean get() = toldFiles != begunFiles
    /**
     * Which file is meant: counted at every [play] (main thread), the count as it was for the
     * file mpv was told of last, and for the one it has begun (its event thread).
     */
    private var asked = 0
    @Volatile private var toldAsked = 0
    @Volatile private var begunAsked = 0
    /** mpv has begun the file that was asked for last (see [play], [forgetComing]): what it says is of that one. */
    val lastAskedBegan: Boolean get() = begunAsked == asked
    /** mpv has been told of it: the one before is over. */
    val lastAskedTold: Boolean get() = toldAsked == asked
    @Volatile private var loading = false

    /**
     * What mpv says of the file it has begun, handed to the main thread, and dropped there
     * when another file has been asked for since: a stream replaced in the moment it opened
     * was taken for the new one, whose beginning then looked like a lost connection.
     */
    private fun postOfFile(what: () -> Unit) { val of = begunAsked; post { if (of == asked) what() } }

    /** Opens the file that waits, once there is a surface for it and mpv has begun the one before. */
    private fun loadWhenFree() { if (surfaceReady && !fileOnItsWay && pendingUrl != null) loadPending() }

    /**
     * The subtitle files added to the file that is loaded (see [sidecarAdder]): mpv track
     * id → the server's stream number. Each load starts a new map: mpv drops added tracks
     * with the file they were added to.
     */
    @Volatile private var addedSubs = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    /** One `sub-add` at a time, and none while mpv is being destroyed. */
    private val subAddLock = Any()

    /** The loaded file's tracks that play from the server's copy ([subtitleCopies] as its load took them). */
    @Volatile private var copies = SubtitleCopies.NONE
    /** Such a track, chosen while its copy is on its way: shown once it is there (see [copiesAdded]). */
    @Volatile private var wantedCopy: Int? = null
    /** Such tracks of the loaded file whose copy could not be added (see [sidecarAdder]). */
    @Volatile private var copiesFailed: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * The media token travels as a header (X-Roxy-Media-Token), not in the URL: libmpv's
     * binding writes every URL it opens to the device log. A server from before 2026-10-31
     * only reads ?mt=, so one failed open falls back to the URL form for this player, but only
     * where the server may be that old (see [tokenGoesIntoTheUrl]).
     */
    @Volatile private var tokenInHeader = true
    @Volatile private var lastLoadUsedHeader = false
    /** A file opened with the token in the header: this server reads it, whatever is refused later. */
    @Volatile private var headerWorked = false
    /** The server's API level as it last said it (`/v1/system/info`), null while not known: the session tells. */
    @Volatile var serverApiLevel: () -> Int? = { null }
    /**
     * The open that is under way was refused by the server with a 4xx (401/403/...), seen in
     * mpv's log. Only that means "an older server that wants ?mt="; a timeout, a 5xx or a
     * broken file must not push the token into the URL (and so into the device log).
     */
    @Volatile private var lastOpenHttp4xx = false
    /**
     * The HTTP error the server answered the open that is under way with (404, 503...), from
     * mpv's log; null when it failed some other way or has not failed. The session reads it
     * when the open fails, to tell a server that refuses this stream from one that is away.
     */
    @Volatile var lastOpenHttpStatus: Int? = null
        private set

    /** [url] as mpv is given it, and the media token that travels beside it (see [tokenInHeader]). */
    private fun addressed(url: String): Pair<String, String?> {
        val query = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
        val token = (if (tokenInHeader && url.startsWith("http")) query.firstOrNull { it.startsWith("mt=") }?.removePrefix("mt=") else null) ?: return url to null
        val rest = query.filterNot { it.startsWith("mt=") }
        return url.substringBefore('?') + (if (rest.isEmpty()) "" else "?" + rest.joinToString("&")) to token
    }

    private fun tokenHeader(token: String?): String = if (token != null) "X-Roxy-Media-Token: $token" else ""

    private fun loadPending() {
        // A surface coming back with nothing to load must not touch the frame-rate gate:
        // the gate is reset on the new file's START_FILE (in event order, see FrameRateGate).
        val fontsDir = pendingFontsDir
        val url = apartAddress(pendingUrl ?: return, pendingApart, pendingTranscode)
        pendingApart = false
        val bytesPerSec = pendingBytesPerSec
        pendingBytesPerSec = 0
        lastBytesPerSec = bytesPerSec
        pendingUrl = null
        pendingFontsDir = null
        lastFontsDir = fontsDir
        val software = pendingSoftware
        pendingSoftware = false
        lastSoftware = software
        frameRateGate.loadRequested()
        filmFps = 0f // the new file's rate is asked for once it is open (hintFrameRate)
        // The passthrough watch belongs to the file it was armed for: left running, it
        // reopened THIS file at the old one's position.
        stopPassthroughWatch()
        val previousUrl = lastUrl
        lastUrl = url
        lastTranscoded = pendingTranscode
        Timber.i("loadfile %s start=%ss transcoded=%s", url.substringBefore("?"), startOption(startSeconds), pendingTranscode)
        val (loadUrl, token) = addressed(url)
        lastLoadUsedHeader = token != null
        lastOpenHttp4xx = false
        lastOpenHttpStatus = null
        addedSubs = java.util.concurrent.ConcurrentHashMap()
        // An MP4's own text subtitles from the server's copy: read from the stream, each line
        // sent mpv back through the file (Kodi #31289). Only the file itself, streamed.
        copies = SubtitleCopies.forLoad(url, pendingTranscode, subtitleCopies)
        copiesFailed = java.util.concurrent.ConcurrentHashMap.newKeySet()
        if (copies.tracks.isNotEmpty()) Timber.i("subtitles %s of this file: from the server's copy", copies.tracks.sorted())
        mpv.setPropertyString("http-header-fields", tokenHeader(token))
        // `start` is a file-local option: set it as a property right before the load.
        mpv.setPropertyString("start", if (startSeconds > 0) startOption(startSeconds) else "none")
        // A resumed file starts at the keyframe at or before its place where that is the rule
        // (resumeAtKeyframe: the TV), not exactly there; every seek after it is exact.
        keyframeStart = pendingResume && startSeconds > 0 && !pendingTranscode && resumeAtKeyframe(options.tv, sysprop("debug.roxy.resumeseek"))
        startedAtKeyframe = keyframeStart
        pendingResume = false
        keyframeLoaded = false
        begunAt = 0L
        mpv.setPropertyString("hr-seek", if (keyframeStart) "no" else "default")
        // A transcode started mid-file has its first frame at e.g. 300 s; keep that clock so
        // the position, subtitles and skip segments line up with the original file.
        mpv.setPropertyString("rebase-start-time", if (pendingTranscode) "no" else "yes")
        // The tracks chosen before the load: mpv opens on them (no switch, so no going back
        // for the subtitles). A preselected subtitle leaves the policy out for this file.
        // Both are always set, "auto" when not chosen: mpv would otherwise open this file
        // on whatever numbers the last one ended on.
        // A track that plays from its copy opens on none, and waits for it (see [copiesAdded]).
        preselectedSid = pendingSid
        preselectedByPolicy = pendingSidByPolicy
        wantedCopy = pendingSid?.takeIf { it in copies }
        lastLoadSid = pendingSid; lastLoadAid = pendingAid; lastLoadByPolicy = pendingSidByPolicy
        for ((name, value) in MpvTracks.loadTrackOptions(copies.loadSid(pendingSid), pendingAid)) mpv.setPropertyString(name, value)
        pendingSid = null; pendingAid = null; pendingSidByPolicy = false
        for ((name, value) in loadCacheOptions(loadUrl)) mpv.setPropertyString(name, value)
        // The file's own fonts, when it is opened with them apart: a folder of that file's
        // fonts only (libass loads each, as it did the file's). Otherwise none: the app's
        // bundled fonts stay with fontconfig, opened when a subtitle asks (never this option).
        mpv.setPropertyString("sub-fonts-dir", fontsDir ?: "")
        // Native HDR is the device's decoder drawing into the surface: not for a picture
        // decoded in software, nor for a file it already could not show.
        nativeFromStart = !software && startNative(pendingPicture, url)
        pendingPicture = null
        // The way this file's sound goes out, before it is loaded: from the track it is
        // expected to open on; for the file that was playing (a reconnect, a reload), as it
        // was; and for a file whose track is not known, with nothing of the last file's
        // left in mpv's chain (an encoder there would meet whatever this one holds).
        val expected = pendingAudio
        val same = Sound.sameFile(url, previousUrl)
        pendingAudioTracks?.let { fileAudioTracks = it } ?: run { if (!same) fileAudioTracks = emptyList() }
        // What the output refused belongs to the file it refused it for.
        if (!same) { refusedHere = emptySet(); outputCheck.newFile() }
        main.removeCallbacks(checkOutputSoon)
        pendingAudio = null
        pendingAudioTracks = null
        when {
            expected != null -> setSound(expected, "before the load")
            same -> setSound(soundTrack, "the same file again")
            else -> setSound(null, "before the load: its track is not known yet")
        }
        toldAsked = asked
        toldFiles++
        // A file is on its way: mpv is no longer idle (it says so itself when the load begins).
        said.said("idle-active", false)
        val perFile = loadfileOptions(software, bytesPerSec, http = loadUrl.startsWith("http"), conversion = pendingTranscode)
        if (perFile != null) Timber.i("this file: %s", perFile)
        mpv.command(if (perFile == null) arrayOf("loadfile", loadUrl, "replace") else arrayOf("loadfile", loadUrl, "replace", "-1", perFile))
        // Playing or paused as the viewer has it, whatever mpv paused by itself at the last one's end.
        betweenVideos = false; stands = false
        mpv.setPropertyBoolean("pause", wantsPaused || held)
    }

    /** The next load is the item's own first open at its saved place (see [play]). */
    @Volatile private var pendingResume = false
    /** The file being opened starts at the keyframe before its place (see [resumeAtKeyframe]), until it has. */
    @Volatile private var keyframeStart = false
    /** The file that plays was started at the keyframe before its place: until the picture gets there it stands before it. */
    @Volatile var startedAtKeyframe = false
        private set
    /** That file has loaded: its playback-restart is its own, not the last file's. */
    @Volatile private var keyframeLoaded = false

    /** When this file's playback first began (its picture there or its sound heard), by the monotonic clock; 0 until then. */
    @Volatile private var begunAt = 0L

    /**
     * The file that is open has been playing (or standing on its first picture) for [ms]: the
     * place mpv says is its own. Until its first picture mpv says 0:00 of a conversion,
     * wherever that begins.
     */
    fun begunFor(ms: Long): Boolean = begunAt.let { it != 0L && android.os.SystemClock.elapsedRealtime() - it >= ms }

    /**
     * Paused is what the viewer (or the system for them: a call, the headphones out, the app
     * left) asked for last, kept over every load: another quality, a far seek in a
     * conversion, a reconnect. Each file used to open playing, so a paused video went on by
     * itself, aloud, and a pause pressed while a file was opening was forgotten. mpv's own
     * `pause` is not this: mpv pauses by itself where a stream ends, and the session holds
     * the video while there is no stream ([standStill]).
     */
    @Volatile private var wantsPaused = false
    /** A page made again with its video paused: the first file opens paused. */
    fun startPaused() { wantsPaused = true }
    /** The viewer goes on to another video: that one plays, from its load on (the old one is left as it is until then). */
    fun nextFilePlays() { wantsPaused = false }
    /** There is no stream to play: the picture stands, without that being the viewer's pause ([goOn] ends it). */
    fun standStill() { stands = true; if (!destroyed) mpv.setPropertyBoolean("pause", true) }
    fun goOn() { stands = false; if (!destroyed && !betweenVideos) mpv.setPropertyBoolean("pause", wantsPaused || held) }
    @Volatile private var stands = false

    /** The remote is looking for a place on the bar: the picture stands meanwhile, without that being the viewer's pause ([letGo] ends it). */
    fun hold() { held = true; if (!destroyed) mpv.setPropertyBoolean("pause", true) }
    /** Found, or given up: on as it was, or playing if the viewer said so ([play]). */
    fun letGo(play: Boolean = false) {
        held = false
        if (play) wantsPaused = false
        if (!destroyed && !betweenVideos && !stands) mpv.setPropertyBoolean("pause", wantsPaused)
    }
    @Volatile private var held = false

    /**
     * The viewer has gone on to another video, and its file cannot be asked for yet (over a
     * slow line that takes seconds): the old one stands still until it is, and a pause in
     * between is one of the video that comes.
     */
    @Volatile var betweenVideos = false; private set
    fun standForNext() { if (!destroyed) { betweenVideos = true; mpv.setPropertyBoolean("pause", true) } }

    /** From what was last asked for, not only what mpv has reported: two quick presses are a pause and a play, however busy mpv is. */
    fun togglePause() = setPaused(!(if (betweenVideos) wantsPaused else bool("pause") ?: pausedFlag))

    // ---- direct control (used by the on-screen controls) ----

    fun setPaused(paused: Boolean) {
        wantsPaused = paused
        if (destroyed) return
        if (betweenVideos) post { listener?.onPauseChanged(paused) } else mpv.setPropertyBoolean("pause", paused || held)
    }

    /** To [seconds], exactly there also in the first second of a start at the keyframe (see [keyframeStart]). */
    fun seekTo(seconds: Double) = cmd("seek", "%.3f".format(java.util.Locale.ROOT, seconds), "absolute+exact")

    /** mpv has no file (it was closed at its end, or never opened): there is nothing to seek in. */
    fun nothingOpen(): Boolean = bool("idle-active") == true
    /** A file was asked for and is not open yet: mpv takes no seek until it is. */
    val fileComing: Boolean get() = loading || fileOnItsWay || pendingUrl != null

    /** mpv subtitle id (1-based) or 0 for off. */
    fun setSubtitleTrack(id: Int) {
        if (destroyed) return
        // A track of the file that plays from the server's copy: mpv is given the copy, or
        // none while it is on its way (shown when it is there); any other choice ends that wait.
        val c = copies
        val sid = c.sidFor(id, addedSubs)
        wantedCopy = id.takeIf { it in c && sid <= 0 }
        // Already on it: setting it again is not free (mpv re-reads the track's subtitles).
        if ((int("current-tracks/sub/id") ?: 0) == sid.coerceAtLeast(0)) return
        val asking = said.askedTrack("sub", sid)
        if (sid <= 0) mpv.setPropertyString("sid", "no") else mpv.setPropertyInt("sid", sid)
        // (Turned off, or from a file of its own, it never costs anything of what was read ahead.)
        if (sid > 0 && !addedSubs.containsKey(sid)) listener?.onReadsAgain()
        trackAsked("sub", asking)
    }

    /**
     * A track was asked of mpv ([asking], see [MpvMirror.askedTrack]): it is the track that
     * plays, to everything here, from the asking on; once mpv has been told, its own list
     * says what plays (read on the calls' thread, right after the set).
     */
    private fun trackAsked(type: String, asking: Long) = mpv.post {
        said.trackAnswered(type, asking, mpv.now.string(MpvMirror.TRACKS))
        trackCache.invalidate()
    }

    /**
     * [followSubtitles]: re-run the subtitle policy for the new audio (a viewer's switch).
     * Code that sets the subtitle itself right after passes false: re-running it moved the
     * subtitle off the track the file was opened on, and the second switch back cost
     * another of mpv's refresh seeks.
     */
    fun setAudioTrack(id: Int, followSubtitles: Boolean = true) {
        if (destroyed) return
        val asking = said.askedTrack("audio", id)
        if (id <= 0) mpv.setPropertyString("aid", "no") else mpv.setPropertyInt("aid", id)
        if (id > 0) listener?.onReadsAgain()
        trackAsked("audio", asking)
        // Another track: its own way out (nothing known of it beforehand), and a watch of
        // its own, since a passthrough that begins here can fail to start like any other.
        refreshSound("audio track changed", known = knownAudio())
        if (spdif.isNotEmpty()) watchPassthrough() else stopPassthroughWatch()
        // Subtitles follow the audio: switching to the Japanese track brings the dialogue
        // subs in, switching back to the dub drops to signs & songs (or off).
        if (followSubtitles && options.subMode != "none") {
            val all = tracksWithOverrides()
            val lang = all.firstOrNull { it.type == "audio" && it.id == id }?.let { audioLangOf(it) }.orEmpty()
            val sub = policySubtitle(all, lang)
            setSubtitleTrack(sub?.id ?: 0)
            Timber.i("subtitle policy after audio change (%s) -> %s", lang, sub?.id ?: "off")
        }
    }

    /**
     * Plays at [speed]. A track that goes out as a passthrough or encoded stream is decoded
     * while the speed is not 1 (mpv would drop or repeat whole frames of it: the soundbar's
     * sound chopped), and goes back to its way at 1: one short reload of the sound each way.
     */
    fun setSpeed(speed: Double) {
        if (destroyed) return
        val was = speedNow
        speedNow = speed
        // The display is asked for the rate the frames now come at (the film's times the speed),
        // and Smooth Motion's way follows it.
        if (filmFps > 0f) frameRateGate.hint(surfaceFrameRate(filmFps, speed, options.tv))?.let { frameRate = it; applyFrameRate() }
        followVideoSync()
        if (Sound.normalSpeed(was) == Sound.normalSpeed(speed)) { mpv.setPropertyDouble("speed", speed); return }
        // Decoded before it is sped up; at its own speed again before it is passed through.
        if (!Sound.normalSpeed(speed)) {
            refreshSound("played at ${speed}x", known = knownAudio() ?: soundTrack)
            mpv.setPropertyDouble("speed", speed)
        } else {
            mpv.setPropertyDouble("speed", speed)
            refreshSound("back to its own speed", known = knownAudio() ?: soundTrack)
        }
        if (soundWay != SoundWay.Decoded && !loading) watchPassthrough() else stopPassthroughWatch()
    }

    fun isMuted(): Boolean = bool("mute") ?: false

    fun setMuted(muted: Boolean) { if (!destroyed) mpv.setPropertyBoolean("mute", muted) }

    /** 0..100; audio focus ducking uses it. */
    fun setVolume(percent: Int) { if (!destroyed) mpv.setPropertyInt("volume", percent) }

    /** Crop-to-fill (panscan 1) vs letterbox (0): the "fullscreen" button on phones. */
    fun setFill(fill: Boolean) { if (!destroyed) mpv.setPropertyDouble("panscan", if (fill) 1.0 else 0.0) }

    fun isFill(): Boolean = (dbl("panscan") ?: 0.0) > 0.5

    fun speed(): Double = dbl("speed") ?: 1.0

    /** Current mpv track id for "sub" or "audio" (0 when off / none). */
    fun currentTrackId(type: String): Int {
        val id = int("current-tracks/$type/id") ?: 0
        if (type != "sub") return id
        // The copy of a track of the file is that track, to everything but mpv (see
        // SubtitleCopies); so is the track chosen while its copy is on its way: the menu, a
        // report and a reload name it, as they named it when it was read from the file.
        return copies.shown(id, addedSubs).takeIf { it > 0 } ?: wantedCopy ?: 0
    }

    /**
     * How far the stream had been read when it ran out, and how long it is, in bytes (mpv's
     * `stream-pos` and `stream-end`); null when either is not known (a conversion has no length).
     */
    fun streamBytes(): Pair<Long, Long>? = if (destroyed) null else endBytes

    /** [streamBytes] as mpv gave them when the file last ran out (asked then, on mpv's event thread: see [eventProperty]). */
    @Volatile private var endBytes: Pair<Long, Long>? = null

    private fun readEndBytes() {
        endBytes = runCatching {
            val pos = mpv.now.double("stream-pos")?.toLong()
            val end = mpv.now.double("stream-end")?.toLong()?.takeIf { it > 0 }
            if (pos == null || end == null) null else pos to end
        }.getOrNull()
    }

    /** Demuxer cache end in seconds (how far ahead playback can go without buffering). */
    fun cacheEndSeconds(): Double? = dbl("demuxer-cache-time")

    /** The earliest place the picture can be taken back to in what mpv holds of the stream; null when mpv has not said. */
    fun heldFromSeconds(): Double? = heldFrom(str("demuxer-cache-state"), timePosSeconds() ?: return null)

    /** The file's frame rate (container), for the display's frame-rate hint. */
    fun containerFps(): Double? = dbl("container-fps")?.takeIf { it > 1.0 }

    /**
     * Tell mpv the display's refresh rate (it cannot read it on Android). A phone's panel
     * changes its rate under the video (120 on a touch, 24 for the film's vote, 60 in the
     * floating window): Smooth Motion's way and the sound's hold for the display follow it.
     */
    fun setDisplayFps(fps: Float) {
        if (destroyed) return
        if (fps.toDouble() != displayFpsNow) displayChangedAt = android.os.SystemClock.elapsedRealtime()
        displayFpsNow = fps.toDouble()
        setStr("display-fps-override", "%.3f".format(java.util.Locale.ROOT, fps))
        followVideoSync()
    }

    /** "1080p H264 · hardware", as mpv reports the picture and its decoder now. */
    fun videoSummary(): String {
        val w = int("video-params/w")
        val h = int("video-params/h")
        if (w == null || h == null) return ""
        val codec = str("video-format") ?: ""
        val hw = str("hwdec-current")?.takeIf { it != "no" && it.isNotEmpty() }
        return "${h}p ${codec.uppercase()}" + (if (hw != null) " · hardware" else " · software")
    }

    // ---- track selection ----

    // mpv reports its track list as it changes (see [MpvMirror]): a change drops this cache,
    // and the next read builds the list again from what was reported.
    // The list is kept with the generation it was read at (see GenerationCache): checking the
    // counter and then writing the cache let a change land in between and stay unseen.
    private val trackCache = GenerationCache<List<Track>>()

    fun tracks(): List<Track> {
        if (destroyed) return emptyList()
        // The copies of the file's own tracks are not listed: those tracks stand for them.
        return copies.listed(mpvTracks(), addedSubs)
    }

    /** mpv's track-list as it is. */
    private fun mpvTracks(): List<Track> {
        trackCache.get()?.let { return it }
        val gen = trackCache.generation()
        val n = int("track-list/count") ?: 0
        val list = (0 until n).mapNotNull { i ->
            val p = "track-list/$i"
            val type = str("$p/type") ?: return@mapNotNull null
            Track(
                id = int("$p/id") ?: return@mapNotNull null,
                type = type,
                lang = str("$p/lang").orEmpty().lowercase(),
                title = str("$p/title").orEmpty(),
                codec = str("$p/codec").orEmpty(),
                isDefault = bool("$p/default") ?: false,
                isForced = bool("$p/forced") ?: false,
                isHearingImpaired = bool("$p/hearing-impaired") ?: false,
            )
        }
        trackCache.put(gen, list)
        return list
    }

    /** [tracks] with the server's sniffed subtitle languages in place of the container tags. */
    fun tracksWithOverrides(): List<Track> {
        val overrides = subtitleLanguageOverrides
        return tracks().map { t ->
            val o = overrides[t.id]
            if (t.type == "sub" && o != null && o != t.lang) t.copy(lang = o) else t
        }
    }

    /** "signs" / "full" / "" from a subtitle track's title: carries a viewer's pick to the next episode. */
    fun subtitleClass(t: Track): String = MpvTracks.subtitleKind(t.title, t.isForced)

    /** The policy's subtitle track: see [MpvTracks.chooseSubtitle]. */
    fun chooseSubtitle(all: List<Track>, mode: String, langs: List<String>, audioLang: String = "", anime: Boolean = false): Track? =
        MpvTracks.chooseSubtitle(all, mode, langs, audioLang, anime)

    /** The language mpv ended up playing, from the current audio track. */
    private fun currentAudioLang(): String {
        val aid = currentTrackId("audio")
        return tracks().firstOrNull { it.type == "audio" && it.id == aid }?.let { audioLangOf(it) }.orEmpty()
    }

    /**
     * An audio track's language: its tag, or, untagged (common on fansub dual-audio
     * releases), a language named in its title ("English 5.1", "Japanese").
     */
    fun audioLangOf(t: Track): String = MpvTracks.audioLanguage(t.lang, t.title)

    /** The adb/diagnostics subtitle override; used for the first file only. */
    private var forceSid = options.forceSid

    private fun applyTrackPolicy() {
        val all = tracksWithOverrides()
        all.forEach { Timber.i("track %s id=%d lang=%s codec=%s default=%s title=%s", it.type, it.id, it.lang, it.codec, it.isDefault, it.title) }
        if (forceSid > 0) {
            setSubtitleTrack(forceSid)
            Timber.i("subtitle forced -> sid=%d", forceSid)
            forceSid = 0
            return
        }
        val byPolicy = preselectedByPolicy
        preselectedByPolicy = false
        val before = preselectedSid
        preselectedSid = null
        if (before != null && !byPolicy) {
            Timber.i("subtitle chosen before the load: sid=%s (now %d)", before, currentTrackId("sub"))
            return
        }
        val audioLang = currentAudioLang()
        val sub = chooseSubtitle(all, options.subMode, options.subLangs, audioLang, options.anime)
        val chosen = sub?.id ?: 0
        // The policy's track was worked out from the server's list before the load and the
        // file was opened on it: the same choice from the file's own list switches nothing
        // (a switch sent mpv back ~11 s for the new track: PlayerSession.loadTracks).
        if (before != null && chosen == before) {
            Timber.i("subtitle policy %s: audio=%s anime=%s -> sid=%d, as chosen before the load", options.subMode, audioLang.ifEmpty { "?" }, options.anime, chosen)
            return
        }
        Timber.i("subtitle policy %s: audio=%s anime=%s -> %s%s", options.subMode, audioLang.ifEmpty { "?" }, options.anime, sub?.let { "sid=${it.id} '${it.title}' (${it.lang}/${it.codec})" } ?: "off",
            if (before != null) " (before the load it was sid=$before)" else "")
        setSubtitleTrack(chosen)
    }

    // ---- subtitle files beside the video ----

    /**
     * The work that adds [files] to the file that has just loaded, for a thread that may
     * wait: `sub-add` returns once mpv has read the file (over the network when streaming).
     * Asked for on the main thread when a file has loaded, on every load: mpv drops added
     * tracks with the file they were added to. The "auto" flag lists a track without
     * showing it: the caller chooses what is shown (see [sidecarPlan]). The work answers
     * false when another file was loaded meanwhile, or the player is gone.
     */
    internal fun sidecarAdder(files: List<Sidecar>): () -> Boolean {
        val mine = addedSubs
        val streamUrl = lastUrl
        val inHeader = lastLoadUsedHeader
        // The copies of the file's own tracks, for a load that reads them from copies only.
        val copied = copies
        val failed = copiesFailed
        val wanted = files.filter { it.copyOf == null || it.copyOf in copied }
        return work@{
            for (f in wanted) {
                synchronized(subAddLock) {
                    if (destroyed || addedSubs !== mine) return@work false
                    if (mine.containsValue(f.streamIndex)) return@synchronized // not twice
                    val before = subtitleIdsNow()
                    runCatching { mpv.commandNow(arrayOf("sub-add", sidecarSource(f.source, streamUrl, inHeader), sidecarFlags(f.forced), f.title, f.lang)) }
                    val ids = subtitleIdsNow() - before
                    if (addedSubs === mine) for (id in ids) mine[id] = f.streamIndex
                    if (ids.isEmpty()) f.copyOf?.let { failed += it }
                    trackCache.invalidate()
                    Timber.i("subtitle file %d (%s) -> %s", f.streamIndex, f.lang.ifEmpty { "?" }, if (ids.isEmpty()) "not added" else "sid=" + ids.joinToString())
                }
            }
            !destroyed && addedSubs === mine
        }
    }

    /**
     * The subtitle tracks mpv has at this moment: its list asked of mpv itself, by the thread
     * that adds the files (it waits for mpv anyway), and kept as what mpv last said.
     */
    private fun subtitleIdsNow(): Set<Int> {
        said.said(MpvMirror.TRACKS, mpv.now.string(MpvMirror.TRACKS))
        trackCache.invalidate()
        val n = int("track-list/count") ?: return emptySet()
        return (0 until n).mapNotNull { i -> if (str("track-list/$i/type") == "sub") int("track-list/$i/id") else null }.toSet()
    }

    /**
     * The subtitle files of the load that is open were added (see [sidecarAdder]; main
     * thread). A track of the file whose copy could not be added is read from the file
     * after all; one chosen while its copy was on its way is shown now.
     */
    fun copiesAdded() {
        if (destroyed) return
        val failed = copiesFailed.toList()
        if (failed.isNotEmpty()) {
            Timber.w("subtitles %s: the server's copy could not be added; read from the file", failed.sorted())
            copies = copies.without(failed)
            copiesFailed.removeAll(failed.toSet())
        }
        wantedCopy?.let { setSubtitleTrack(it) }
    }

    /** The mpv id of the added subtitle file the server numbers [streamIndex]; null when it is not added (yet, or it could not be read). */
    fun sidecarTrackId(streamIndex: Int): Int? = addedSubs.entries.firstOrNull { it.value == streamIndex }?.key

    /** The server's stream number of subtitle track [id] when that is an added file, else null. */
    fun sidecarIndex(id: Int): Int? = addedSubs[id]

    /**
     * The policy's subtitle with the added files among the choices: one of them only where
     * the file itself has nothing for the viewer (see [policyTakesSidecar]).
     */
    private fun policySubtitle(all: List<Track>, audioLang: String): Track? {
        val added = addedSubs
        val own = chooseSubtitle(all.filter { it.type != "sub" || !added.containsKey(it.id) }, options.subMode, options.subLangs, audioLang, options.anime)
        if (added.isEmpty()) return own
        val any = chooseSubtitle(all, options.subMode, options.subLangs, audioLang, options.anime)
        fun signs(t: Track?) = t != null && MpvTracks.subtitleKind(t.title, t.isForced) == "signs"
        return if (any != null && added.containsKey(any.id) && policyTakesSidecar(own?.lang, options.subLangs.firstOrNull().orEmpty(), signs(own), signs(any))) any else own
    }

    /**
     * The policy again, once the subtitle files have been added. [sidecarOnly]: switch only
     * when it now picks one of them (the file's own track was settled when it loaded);
     * false when the file was opened on none, for a file that then could not be added.
     */
    fun subtitlePolicyAfterAdds(sidecarOnly: Boolean) {
        if (destroyed) return
        val sub = policySubtitle(tracksWithOverrides(), currentAudioLang())
        if (sidecarOnly && (sub == null || !addedSubs.containsKey(sub.id))) return
        Timber.i("subtitle policy with the added files -> %s", sub?.id ?: "off")
        setSubtitleTrack(sub?.id ?: 0)
    }

    // ---- playback state (for progress reporting / OSD) ----

    fun timePosSeconds(): Double? = dbl("time-pos")

    fun durationSeconds(): Double? = dbl("duration")

    fun isPaused(): Boolean = if (betweenVideos) wantsPaused || stands else pausedFlag

    /**
     * Somebody means it to stand: the viewer, the session, the remote looking for a place. A
     * pause nobody asked for is mpv's own: what it read ran out and it stands on the last
     * picture (keep-open), at a video's end or where its stream was lost.
     */
    fun pauseAsked(): Boolean = wantsPaused || stands || held

    /** Waiting on the network, a seek or a load (not a pause the viewer asked for). */
    fun isBuffering(): Boolean = lastBuffering

    /** mpv ran out of data while playing and waits for it (paused-for-cache): the stream does not keep up. */
    fun starved(): Boolean = cacheFlag

    /** What the link brings now, in bytes per second over the last second (cache-speed); null when not known. */
    fun cacheSpeed(): Long? = int("cache-speed")?.toLong()

    /** Seconds of the stream read ahead of the playhead (demuxer-cache-duration). */
    fun readAhead(): Double? = dbl("demuxer-cache-duration")

    /** The reader has stopped: the cache is full, or the stream is read to its end (demuxer-cache-idle). */
    fun readerIdle(): Boolean = bool("demuxer-cache-idle") == true

    /** The file's tracks as a conversion of it carries them (see [ConversionTracks]); set with the item. */
    @Volatile internal var conversionTracks: ConversionTracks? = null

    /**
     * The server's number (`index`) of the file's track that plays, of [type] ("audio" | "sub"):
     * ffmpeg's stream number in the file itself, by its place in a conversion.
     */
    fun currentStreamIndex(type: String): Int? {
        // A track of the file shown from its copy: the track's own number, not the copy's place in its file.
        if (type == "sub") copies.numberOf(currentTrackId("sub"))?.let { return it }
        if (lastTranscoded) return conversionTracks?.numberOf(type, currentTrackId(type))
        return int("current-tracks/$type/ff-index")
    }

    /**
     * The mpv id of the file's own [type] track at stream [index] (the server's numbering,
     * what [currentStreamIndex] reports), or null: none, or only an added (external) one.
     */
    fun trackIdForStreamIndex(type: String, index: Int): Int? {
        val n = int("track-list/count") ?: return null
        val inConversion = if (lastTranscoded) conversionTracks?.idOf(type, index) ?: return null else null
        for (i in 0 until n) {
            if (str("track-list/$i/type") != type || bool("track-list/$i/external") == true) continue
            if (inConversion != null) { if (int("track-list/$i/id") == inConversion) return inConversion else continue }
            if (int("track-list/$i/ff-index") == index) return int("track-list/$i/id")
        }
        return null
    }

    // ---- stats ----

    /** The picture's figures for the stats overlay, asked of mpv itself: only from [readStats]. */
    private fun snapshot(): MpvStats = MpvStats(
        hwdecCurrent = mpv.now.string("hwdec-current"),
        videoCodec = mpv.now.string("video-codec"),
        videoFormat = mpv.now.string("video-format"),
        pixelFormat = mpv.now.string("video-params/pixelformat"),
        width = mpv.now.int("video-params/w"),
        height = mpv.now.int("video-params/h"),
        containerFps = mpv.now.double("container-fps"),
        estimatedVfFps = mpv.now.double("estimated-vf-fps"),
        displayFps = mpv.now.double("display-fps"),
        estimatedDisplayFps = mpv.now.double("estimated-display-fps"),
        frameDropCount = mpv.now.int("frame-drop-count"),
        decoderFrameDropCount = mpv.now.int("decoder-frame-drop-count"),
        voDelayedFrameCount = mpv.now.int("vo-delayed-frame-count"),
        mistimedFrameCount = mpv.now.int("mistimed-frame-count"),
        avSync = mpv.now.double("avsync"),
        timePos = mpv.now.double("time-pos"),
        duration = mpv.now.double("duration"),
        paused = mpv.now.bool("pause"),
        pausedForCache = mpv.now.bool("paused-for-cache"),
        cacheDuration = mpv.now.double("demuxer-cache-duration"),
        cacheSpeedBytes = mpv.now.int("cache-speed"),
        subCodec = mpv.now.string("current-tracks/sub/codec"),
        subTitle = mpv.now.string("current-tracks/sub/title"),
        subLang = mpv.now.string("current-tracks/sub/lang"),
        audioCodec = mpv.now.string("audio-codec-name"),
        audioParams = mpv.now.string("audio-params/format"),
        audioChannels = mpv.now.string("audio-params/channel-count"),
        vo = mpv.now.string("current-vo"),
        ao = mpv.now.string("current-ao"),
        videoOutParams = mpv.now.string("video-out-params/colormatrix"),
        gamma = mpv.now.string("video-out-params/gamma"),
        primaries = mpv.now.string("video-out-params/primaries"),
        fontLog = synchronized(fontLog) { fontLog.toList() },
        decoderNote = decoder.note,
        videoSync = mpv.now.string("video-sync"),
        syncDelayMs = syncDelayMs,
        displayJustChanged = android.os.SystemClock.elapsedRealtime() - displayChangedAt < DISPLAY_SETTLE_MS,
    )

    // What mpv is, read from what it last reported ([said]): none of these asks mpv, so none
    // waits for it. Only what is observed ([OBSERVED]) and the tracks can be read this way.
    // Every read and command checks [destroyed] first: after destroy() the native handle is gone.
    private fun str(p: String) = if (destroyed) null else said.string(p)
    private fun int(p: String) = if (destroyed) null else said.long(p)?.toInt()
    private fun dbl(p: String) = if (destroyed) null else said.double(p)
    private fun bool(p: String) = if (destroyed) null else said.bool(p)
    private fun setStr(p: String, v: String) { if (!destroyed) mpv.setPropertyString(p, v) }

    /** Waits until mpv has been told everything asked of it so far (see [MpvCalls.drained]): for tests. */
    internal fun settled(ms: Long = 10_000): Boolean = mpv.drained(ms)
    private fun cmd(vararg args: String) { if (!destroyed) mpv.command(arrayOf(*args)) }

    // ---- surface ----
    //
    // The same three calls mpv-android makes. Since 0.41 mpv gives the window's buffers the
    // size it is told here (ANativeWindow_setBuffersGeometry, in vo/context_android) and
    // the system scales them into the view: the buffer is whatever android-surface-size
    // says, not what the view measures. The first frame after a change is still drawn into
    // a buffer of the previous size, so a host whose box changes size under the video keeps
    // the surface's size fixed (see PictureSurface) and sizes change only between files.

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed) return
        Timber.d("surfaceCreated %s", holder.surfaceFrame)
        // The size goes in before the vo comes up: the vo lays the picture out for the size
        // it sees at creation, and after a page/app switch that was the previous surface's.
        val frame = holder.surfaceFrame
        if (frame.width() > 0 && frame.height() > 0) applySurfaceSize(frame.width(), frame.height())
        surface = holder.surface
        mpv.attachSurface(holder.surface)
        mpv.setPropertyString("force-window", "yes")
        surfaceReady = true
        // Always bring the vo back: surfaceDestroyed set it to null, and a file loaded while
        // the surface was away (a reload, the next episode) would otherwise play with no picture.
        mpv.setPropertyString("vo", activeVo)
        // And the picture, given up when the last surface went (see givePictureUp): only now
        // that there is an output for it, so its decoder is opened once, for this surface.
        // "auto", not the track's number: the option holds for the files after this one.
        if (pictureAway && !closed) {
            pictureAway = false
            mpv.setPropertyString("vid", "auto")
            listener?.onReadsAgain()
            // A conversion's picture does not come back by that (see [Listener.onConversionPictureBack]).
            // One that waited for this surface is loaded below, with its picture.
            if (lastTranscoded && lastUrl != null && pendingUrl == null) listener?.onConversionPictureBack()
        }
        applyFrameRate()
        loadWhenFree()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        Timber.d("surfaceChanged %dx%d", width, height)
        if (lastSurface == width to height) return
        applySurfaceSize(width, height)
        // mpv draws its first frame at a new size into a buffer that is still the old size
        // (the driver took it before the size changed). Playing, the next frame replaces
        // it; paused, it stayed: the picture was a zoomed-in corner, or squeezed into part
        // of the box. Draw the frame again: soon, so a playing video shows the wrong frame
        // for a blink rather than until its next one, and once more for a slow device.
        main.removeCallbacks(redrawAfterResize)
        main.postDelayed(redrawAfterResize, 34)
        main.postDelayed(redrawAfterResize, 200)
    }

    private var redrawNudge = false

    /**
     * Makes mpv draw the current frame once more. Any change to a video-position option
     * does; this one moves the picture inside its black bars by a ten-thousandth of their
     * width, which is nothing. (Setting the surface's size again, as this did before, does
     * nothing at all: mpv ignores an option set to the value it has.)
     */
    private val redrawAfterResize = Runnable {
        if (destroyed || !surfaceReady) return@Runnable
        redrawNudge = !redrawNudge
        mpv.setPropertyDouble("video-align-x", if (redrawNudge) 1e-4 else 0.0)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (destroyed || !surfaceReady) return
        Timber.d("surfaceDestroyed")
        givePictureUp()
        releaseSurface()
    }

    /**
     * The picture is given up before its surface goes, whatever takes the surface away (Home,
     * the screen off, a closed floating window, another episode, the player's end). mpv
     * rebuilds its video chain at every change of `vo` and of the window while a video track
     * is selected: a new decoder and an exact seek each time, twice in [releaseSurface] and
     * twice more when a surface comes back, all inside calls the main thread waits for. With
     * no surface the decoder it opens is a copy-mode one (or software), kept while the app is
     * away. On the emulator's hardware decoder that rebuilt decoder never gave a frame and
     * the app froze for good (7 of 7 times pause and Home, 2 of 3 changes of episode; Kodi
     * audit, 2026-12-19); a TV opened a copy-mode decoder twice in the second before its
     * player closed. With no track selected mpv has nothing to rebuild: the decoder is closed
     * once, here, and opened once when a surface is back ([surfaceCreated]). Kodi stops its
     * codec when the surface is lost and gives it the new one.
     */
    private fun givePictureUp() {
        if (closed || pictureAway) return
        pictureAway = true
        mpv.setPropertyString("vid", "no")
    }

    /** The picture was given up for a surface that went ([givePictureUp]); a surface that comes brings it back. */
    @Volatile private var pictureAway = false

    /**
     * The player is about to close for good: the picture is given up now, while its surface
     * is still there. Left playing, mpv rebuilt its video chain when the surface went, and
     * with no surface there is no hardware decoder: a 4K film was decoded in software, and
     * every call the closing page then made (the rest of [releaseSurface], pause,
     * [destroy]) waited for mpv to finish a frame. On a TV that held the app's main thread
     * for about 0.7 s and again for 0.6 s at each exit. The sound plays on until the page
     * pauses it, as before.
     */
    fun closing() {
        if (destroyed || closed) return
        closed = true
        mpv.setPropertyString("vid", "no")
    }
    private var closed = false

    private fun releaseSurface() {
        main.removeCallbacks(redrawAfterResize)
        surfaceReady = false
        mpv.setPropertyString("vo", "null")
        mpv.setPropertyString("force-window", "no")
        mpv.detachSurface()
        surface = null
    }

    /** The last size handed to mpv; [redrawAfterResize] sets it again. */
    private var lastSurface: Pair<Int, Int>? = null

    private fun applySurfaceSize(width: Int, height: Int) {
        mpv.setPropertyString("android-surface-size", "${width}x$height")
        lastSurface = width to height
    }

    // ---- display frame rate ----

    private var frameRate = 0f
    private val frameRateGate = FrameRateGate()
    /** The rate the surface was last asked for (for tests). */
    internal val surfaceRate: Float get() = frameRate

    /**
     * Ask the display for a mode that fits [fps] (24p on a TV that has it, a 120 Hz phone
     * dropping to 120 = 5 x 24). 0 clears the request. TVs may switch modes (a moment of
     * black, as every TV app does); phones only switch when it is seamless.
     */
    fun hintFrameRate(fps: Float) {
        filmFps = fps
        frameRateGate.hint(surfaceFrameRate(fps, speedNow, options.tv))?.let { frameRate = it; applyFrameRate() }
        followVideoSync()
    }

    private fun applyFrameRate() {
        if (Build.VERSION.SDK_INT < 30) return
        val s = surface?.takeIf { it.isValid } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                s.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    if (options.tv) Surface.CHANGE_FRAME_RATE_ALWAYS else Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            } else {
                s.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }.onFailure { Timber.w(it, "setFrameRate %.3f", frameRate) }
    }

    /**
     * The surface for the subtitles of a native-HDR picture (the page lays it over the
     * picture): mpv draws its own subtitles there, every kind it can show, because the
     * decoder fills the video's surface itself and nothing can be drawn on that one
     * (`--android-osd-wid`, Roxy's patch to mpv: tools/libmpv-patches/mpv). Attached again
     * on every size it takes: mpv draws at the surface's size.
     */
    val subtitleSurface = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {}
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (destroyed) return
            Timber.i("subtitle surface %dx%d", width, height)
            mpv.attachOsdSurface(holder.surface)
        }
        // Returns when mpv has let go of the surface.
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (!destroyed) mpv.detachOsdSurface()
        }
    }

    // ---- native HDR ----

    /**
     * HDR10/HLG straight to the screen: hardware decoding into the surface with
     * mediacodec_embed, so the TV's own HDR pipeline shows it, in the file's full size and
     * at the decoder's pace (a 4K HDR film drawn through the graphics chip instead ran at
     * about 15 frames a second on a TV). Nothing can be drawn on that surface, so mpv
     * draws its subtitles on a second one the page lays over it ([subtitleSurface]).
     */
    private fun maybeNativeHdr(gamma: String) {
        if (hdrActive) {
            // Begun on the server's word (see startNative): from here the shape is mpv's,
            // which knows the shape of the pixels as well as their number.
            pictureShape()?.let { if (it != nativeShape) { nativeShape = it; listener?.onHdrNative(true) } }
            return
        }
        // Bench switch: `adb shell setprop debug.roxy.hdr native` forces this output for HDR
        // files, `native-all` for every file (to try the subtitle layer with a styled
        // track on a device without an HDR file at hand).
        if (!wantsNativeHdr(gamma, sysprop("debug.roxy.hdr"), options.hdrNative, options.hdrDisplay)) return
        if (lastUrl?.substringBefore('?') in nativeRefused || lastSoftware) return
        // Read before the switch: the video chain is rebuilt by it and has no size meanwhile.
        enterNativeHdr(gamma, pictureShape())
    }

    /**
     * The file about to be loaded starts on the native output when the server already says
     * it is HDR. Found out only from the open file (see [maybeNativeHdr]), the switch came
     * with the decoder running: it was torn down and opened again, which held the app's
     * main thread for 0.5 to 0.6 s on a TV and put the first picture off. Only with nothing
     * open: a file still playing would be rebuilt for the new output first. True: this load
     * plays natively from its first frame.
     */
    private fun startNative(picture: KnownPicture?, url: String): Boolean {
        if (picture == null || url.substringBefore('?') in nativeRefused) return false
        if (!wantsNativeHdr(picture.gamma, sysprop("debug.roxy.hdr"), options.hdrNative, options.hdrDisplay)) return false
        val shape = picture.width to picture.height
        if (hdrActive) { // the file before it was native too: nothing to switch
            if (nativeShape != shape) { nativeShape = shape; listener?.onHdrNative(true) }
            return true
        }
        if (bool("idle-active") != true) return false
        enterNativeHdr(picture.gamma, shape)
        return true
    }

    private fun enterNativeHdr(gamma: String, shape: Pair<Int, Int>?) {
        nativeShape = shape
        Timber.i("native HDR output for %s video, shape %s", gamma, nativeShape)
        hdrActive = true
        activeVo = "mediacodec_embed"
        // The decoder shows its frames itself: there is nothing for mpv to blend or to
        // time against the display, and trying made the sound drift from the picture.
        if (options.smoothMotion) { syncSet = "audio"; mpv.setPropertyString("video-sync", "audio"); mpv.setPropertyString("interpolation", "no"); followSyncDelay() }
        mpv.setPropertyString("hwdec", "mediacodec")
        if (surfaceReady) mpv.setPropertyString("vo", activeVo)
        listener?.onHdrNative(true)
    }

    /** The picture is on the device's own video hardware (native HDR): mpv draws nothing over it. */
    val nativeHdr: Boolean get() = hdrActive

    /** The shape (width to height) of the picture shown as native HDR; null otherwise. */
    @Volatile var nativeShape: Pair<Int, Int>? = null; private set

    /** The picture's shape as shown (width to height), once a file plays. */
    fun pictureShape(): Pair<Int, Int>? {
        val w = int("video-params/dw") ?: return null
        val h = int("video-params/dh") ?: return null
        return if (w > 0 && h > 0) w to h else null
    }

    /** Files the native HDR output could not show (their address without its query): opened on the normal output. */
    private val nativeRefused: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /**
     * The picture's chain did not open on the native HDR output (see [nativeChainFailed]):
     * mpv gave the video track up, and the file played its sound over a black picture with
     * nothing said. It is opened again where it is, on the normal output (tone-mapped, as
     * every SDR display shows HDR), and is not tried natively again while this player lives.
     */
    private fun nativeOutputFailed() {
        if (destroyed || !hdrActive) return
        val url = lastUrl ?: return
        if (!nativeRefused.add(url.substringBefore('?'))) return
        val at = dbl("time-pos") ?: startSeconds
        Timber.w("native HDR output: the video chain did not open; the file plays on the normal output from %.1f s", at)
        leaveNativeHdr()
        if (listener?.onNativeHdrFailed(at) == true) return
        play(url, at.toInt(), lastTranscoded, sid = currentTrackId("sub"), aid = currentTrackId("audio").takeIf { it > 0 }, fontsDir = lastFontsDir, softwareVideo = lastSoftware, bytesPerSec = lastBytesPerSec)
    }

    /** A new file starts from the normal (tone-mapped, subtitled) output, unless it began on the native one. */
    private fun leaveNativeHdr() {
        if (!hdrActive) return
        hdrActive = false
        nativeShape = null
        activeVo = options.vo
        if (options.smoothMotion) { syncSet = ""; followVideoSync(); mpv.setPropertyString("interpolation", "yes") }
        mpv.setPropertyString("hwdec", mpvHwdec(options.hwdec))
        if (surfaceReady) mpv.setPropertyString("vo", activeVo)
        listener?.onHdrNative(false)
    }

    // ---- events (libmpv's event thread: record, then post) ----

    // mpv reports a property: kept as what it last said (null: it has none now). Nothing
    // here may throw: the library's event thread does not expect it.
    override fun eventProperty(property: String) = heard(property, null)

    /** What became of this file's hardware decoder, if it failed (see [DecoderWatch]). */
    private val decoder = DecoderWatch()
    override fun eventProperty(property: String, value: Long) = heard(property, value)
    override fun eventProperty(property: String, value: Double) = heard(property, value)
    override fun eventProperty(property: String, value: String) {
        heard(property, value)
        if (property == "video-params/gamma") { readShape(); post { maybeNativeHdr(value) } }
        if (property == "hwdec-current") decoder.decoderIs(value)?.let { Timber.w("video decoder: %s", it) }
    }

    /**
     * The picture's shape, asked of mpv when it reports the picture's light curve (here, on
     * mpv's event thread): the main thread is told of the curve and reads the shape with it
     * ([maybeNativeHdr]), and mpv's own report of the shape may come after the curve's.
     */
    private fun readShape() {
        for (name in listOf("video-params/dw", "video-params/dh")) runCatching { said.said(name, mpv.now.int(name)?.toLong()) }
    }

    private fun heard(property: String, value: Any?) {
        runCatching {
            said.said(property, value)
            if (property == MpvMirror.TRACKS) trackCache.invalidate()
        }.onFailure { Timber.e(it, "mpv's %s could not be kept", property) }
    }

    override fun eventProperty(property: String, value: Boolean) {
        heard(property, value)
        when (property) {
            "pause" -> { pausedFlag = value; post { if (!betweenVideos) listener?.onPauseChanged(value) } }
            "paused-for-cache" -> cacheFlag = value
            "seeking" -> seekingFlag = value
            "core-idle" -> idleFlag = value
            // How far the stream was read is asked now, while it stands there, and here: the
            // main thread, which decides what the end means, must not ask (see [streamBytes]).
            "eof-reached" -> { ended = value; if (value) { readEndBytes(); postOfFile { listener?.onEofReached() } } }
        }
        // core-idle is also true at the end of a file (keep-open holds it): not buffering.
        val buffering = cacheFlag || seekingFlag || (idleFlag && !pausedFlag && !ended)
        if (buffering != lastBuffering) {
            lastBuffering = buffering
            post { listener?.onBufferingChanged(buffering) }
        }
    }

    /** eof-reached: the file has played out (keep-open holds the last frame). */
    @Volatile private var ended = false

    override fun event(eventId: Int) {
        when (eventId) {
            MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                begunAsked = toldAsked
                begunFiles = toldFiles
                loading = true
                ended = false
                decoder.newFile()
                post { frameRateGate.fileStarted(); if (!nativeFromStart) leaveNativeHdr(); loadWhenFree() }
            }
            MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> post {
                if (begunAt == 0L && keyframeLoaded && !fileOnItsWay) begunAt = android.os.SystemClock.elapsedRealtime()
                frameRateGate.firstFrame()?.let { frameRate = it; applyFrameRate() }
                // A start at the keyframe (see keyframeStart) is made: every seek after it exact again.
                if (keyframeStart && keyframeLoaded) { keyframeStart = false; setStr("hr-seek", "default") }
            }
            MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                loading = false
                keyframeLoaded = true
                if (lastLoadUsedHeader) headerWorked = true
                readLoaded()
                val blind = pictureAway // (the app was left while it opened)
                postOfFile {
                    onFileLoaded()
                    // The surface came back in the very moment it opened: the picture's return was
                    // told while the stream was still on its way, and the conversion stayed black.
                    if (blind && !pictureAway && lastTranscoded) listener?.onConversionPictureBack()
                }
            }
            MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                val failed = loading && !fileOnItsWay
                loading = false
                if (failed && lastLoadUsedHeader && tokenInHeader && tokenGoesIntoTheUrl(lastOpenHttp4xx, headerWorked, serverApiLevel())) {
                    // An older server: it only takes the token in the URL.
                    Timber.w("open with the token header failed; retrying with it in the URL")
                    tokenInHeader = false
                    postOfFile { if (pendingUrl == null) { pendingUrl = lastUrl; pendingSid = lastLoadSid; pendingAid = lastLoadAid; pendingSidByPolicy = lastLoadByPolicy; pendingFontsDir = lastFontsDir; pendingSoftware = lastSoftware; pendingBytesPerSec = lastBytesPerSec; loadWhenFree() } }
                } else if (failed) {
                    Timber.w("the file failed to open: %s", lastUrl?.substringBefore("?"))
                    postOfFile { listener?.onLoadFailed() }
                } else {
                    postOfFile { listener?.onEndFile() }
                }
            }
        }
    }

    /**
     * A file has loaded: what the player goes by from here (its tracks, where it stands, its
     * length) is asked of mpv once, on mpv's event thread, before the main thread hears of
     * the file. mpv reports all of it by itself too, but a report of a change comes after
     * the event that announces the file, and the main thread must not ask.
     */
    private fun readLoaded() {
        val formats = OBSERVED.toMap()
        for (name in AT_LOAD) runCatching {
            said.said(name, when (formats[name]) {
                TEXT -> mpv.now.string(name)
                NUMBER -> mpv.now.double(name)
                FLAG -> mpv.now.bool(name)
                else -> mpv.now.int(name)?.toLong()
            })
        }.onFailure { Timber.w(it, "mpv's %s at the load", name) }
        trackCache.invalidate()
    }

    /** Main thread. */
    private fun onFileLoaded() {
        Timber.i("file loaded: video=%s hwdec=%s start=%ss time-pos=%s", str("video-format"), str("hwdec-current"), startOption(startSeconds), dbl("time-pos"))
        // Belt and braces: the `start` property is set before the load, but seek anyway if
        // the file came up at 0 (seen on the refactored player; cheap to be sure).
        if (startSeconds > 0 && !keyframeStart && (dbl("time-pos") ?: 0.0) < startSeconds - 2.0) {
            seekTo(startSeconds)
        }
        applyTrackPolicy()
        refreshSound("once open", known = knownAudio() ?: soundTrack)
        listener?.onFileLoaded()
        if (spdif.isNotEmpty()) watchPassthrough()
        if (soundWay != SoundWay.Decoded) scheduleOutputCheck()
    }

    private val checkOutputSoon = Runnable { checkOutput() }

    private fun scheduleOutputCheck(ms: Long = OutputCheck.SETTLE_MS) {
        main.removeCallbacks(checkOutputSoon)
        main.postDelayed(checkOutputSoon, ms)
    }

    /**
     * Did the sound output take the stream the track's way sends (see [OutputCheck])? A
     * refusal reloads mpv's sound output once, which tries passthrough again; a second one
     * decodes the track for this file and says so. A refusal that left no output open is
     * first opened again by an exact seek to where it stands (an `ao-reload` does nothing
     * then). Main thread.
     */
    private fun checkOutput() {
        if (destroyed || loading) return
        val format = str("audio-out-params/format")
        // A start held by a refusal is "seeking" for good: waited out, it held the picture
        // 6-9 s until the passthrough watch decoded the codec.
        if (cacheFlag || (seekingFlag && !outputCheck.heldByRefusal(format))) { scheduleOutputCheck(); return }
        when (outputCheck.look(soundWay, format, paused = pausedFlag)) {
            OutputCheck.Act.Nothing -> {}
            OutputCheck.Act.Later -> scheduleOutputCheck()
            OutputCheck.Act.Kick -> {
                Timber.w("sound output refused %s and has nothing open: opened again by a seek in place", Sound.describe(soundTrack, soundWay))
                soundEvent("the output refused the stream and opened nothing: opened again")
                cmd("seek", "0", "relative+exact")
                scheduleOutputCheck()
            }
            OutputCheck.Act.Reload -> {
                Timber.w("sound output has %s open for %s: opening it again", format, Sound.describe(soundTrack, soundWay))
                soundEvent("the output opened $format, not the stream: opened again")
                cmd("ao-reload")
                scheduleOutputCheck()
            }
            OutputCheck.Act.Decode -> {
                val codec = if (soundWay == SoundWay.AsDolbyDigital) "ac3" else soundTrack?.codec?.lowercase()
                Timber.w("sound output refused %s again: decoded for this file", codec)
                soundEvent("the output refused ${codec ?: "the stream"} again: decoded for this file")
                if (codec != null) refusedHere = refusedHere + codec
                setSound(soundTrack, "the output refused it")
            }
        }
    }

    private var watchdog: Runnable? = null
    private var passthroughWatch: PassthroughWatch? = null

    private fun stopPassthroughWatch() {
        watchdog?.let { main.removeCallbacks(it) }
        watchdog = null
        passthroughWatch?.cancel()
        passthroughWatch = null
    }

    /**
     * Safety net: a passthrough that cannot be set up, or a sound output that takes the
     * format and never plays it. mpv then waits for sound and the picture stays black. If
     * the position has not moved though the player had what it needed to play (the rule is
     * [PassthroughWatch]'s: a viewer's pause and the network do not count, a start that
     * never ends does), that codec is decoded here from then on, for this sound output,
     * and the file reopens where it was.
     */
    private fun watchPassthrough() {
        stopPassthroughWatch()
        // What goes out as a passthrough stream: the track's own codec, or the Dolby Digital
        // it is encoded to.
        val codec = when (soundWay) {
            SoundWay.Untouched, SoundWay.Core -> str("current-tracks/audio/codec")?.lowercase()?.takeIf { it in spdif }
            SoundWay.AsDolbyDigital -> "ac3"
            SoundWay.Decoded -> null
        } ?: return
        val url = lastUrl ?: return
        val w = PassthroughWatch(url, lastTranscoded, dbl("time-pos") ?: 0.0)
        passthroughWatch = w
        val r = object : Runnable {
            override fun run() {
                if (destroyed || passthroughWatch !== w) return
                val now = PassthroughWatch.Now(
                    pos = dbl("time-pos"), paused = pausedFlag, buffering = cacheFlag, starting = seekingFlag,
                    readAhead = dbl("demuxer-cache-duration"), readDone = bool("demuxer-cache-idle") == true,
                )
                when (val v = w.poll(now)) {
                    PassthroughWatch.Verdict.Wait -> main.postDelayed(this, PassthroughWatch.POLL_MS)
                    PassthroughWatch.Verdict.Done -> {}
                    is PassthroughWatch.Verdict.Failed -> {
                        Timber.w("passthrough watch: %s; at the end %s", w.counted(), now)
                        passthroughFailed(w, codec, v.at)
                    }
                }
            }
        }
        watchdog = r
        main.postDelayed(r, PassthroughWatch.POLL_MS)
    }

    private fun passthroughFailed(w: PassthroughWatch, codec: String, at: Double) {
        Timber.w("passthrough of %s did not start (pos %.1f); decoding it on the TV instead", codec, at)
        passthroughWatch = null; watchdog = null
        // Decoded on this sound output for the rest of this run; for good when it failed on an
        // earlier run too (see PassthroughMemory).
        val kept = passthroughMemory.remember(codec)
        soundEvent("passthrough of $codec did not start: decoded here " + if (kept) "from now on, for this output (the second time)" else "until the app is started again")
        spdif = spdif - codec
        // The way is chosen again without it: the track is decoded, and an encoder that
        // was sending Dolby Digital goes with it.
        setSound(soundTrack, "passthrough of $codec failed")
        // The session reopens it as one of its reloads; replaced behind its back, the old
        // file's END_FILE looked like a dropped stream (a false "Lost connection" and a
        // reconnect) or, with no length known, the end of the episode.
        if (listener?.onPassthroughFailed(at) == true) return
        play(w.url, at.toInt(), w.transcoded, sid = currentTrackId("sub"), aid = currentTrackId("audio").takeIf { it > 0 })
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        // Every line is scrubbed of media tokens / keys before it is kept or logged.
        val line = redactSecrets(text.trimEnd())
        if (line.isEmpty()) return
        if (HTTP_4XX.containsMatchIn(line)) lastOpenHttp4xx = true
        // Only while a file is opening: a subtitle file that would not load is not the stream.
        if (loading) httpErrorStatus(line)?.let { lastOpenHttpStatus = it }
        if (subtitleSurfaceRefused(prefix, line)) post { listener?.onSubtitleSurfaceRefused() }
        if (line.contains(OutputCheck.REFUSED_LINE)) post { outputCheck.refusedSeen(); scheduleOutputCheck(200) }
        if (hdrActive && nativeChainFailed(line)) post { nativeOutputFailed() }
        // A hardware decoder that had worked and failed: said, with where in the file (the stats overlay shows it).
        decoder.logLine(line, level, dbl("time-pos"))?.let { Timber.w("video decoder: %s", it) }
        val interesting = prefix.contains("libass") || prefix.contains("sub") ||
            line.contains("fontselect") || line.contains("font provider") ||
            line.contains("Glyph") || line.contains("attachment", ignoreCase = true) ||
            line.contains("hwdec", ignoreCase = true) || line.contains("Using hardware decoding") ||
            line.contains("Could not open", ignoreCase = true) || prefix.startsWith("ao") || prefix.startsWith("af")
        if (interesting) {
            synchronized(fontLog) {
                fontLog.addLast("[$prefix] $line")
                while (fontLog.size > fontLogMax) fontLog.removeFirst()
            }
        }
        // Only warnings and errors reach logcat (mpv prints its own copy when verbose).
        if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN) Timber.w("mpv[%s] %s", prefix, line)
    }

    // ---- lifecycle ----

    /** True once [destroy] ran; every property read after that returns null. */
    @Volatile var destroyed = false
        private set

    /**
     * Tear down. The surface is let go here on the main thread (while the window still has
     * it); mpv itself is destroyed on the calls' thread, because mpv_terminate_destroy
     * waits for its demuxer and a read stuck on a dead server would freeze the UI (ANR).
     */
    fun destroy() {
        if (destroyed) return
        stopPassthroughWatch()
        main.removeCallbacks(checkOutputSoon)
        if (surfaceReady) runCatching {
            if (frameRate != 0f) { frameRate = 0f; applyFrameRate() }
            // Every end of the player, not only the one the activity announces (closing):
            // "Play on" into an open player, another episode, the docked player's X.
            if (!closed) { closed = true; mpv.setPropertyString("vid", "no") }
            releaseSurface()
        }
        // Before the flag: its surface may be destroyed after this, and then says nothing.
        runCatching { mpv.detachOsdSurface() }
        destroyed = true
        listener = null
        main.removeCallbacksAndMessages(null)
        val m = mpv
        val self = this
        // The last thing asked of mpv, after everything asked before it, on the calls' thread.
        m.end {
            runCatching { m.removeLogObserver(self) }
            runCatching { m.removeObserver(self) }
            runCatching { m.commandNow(arrayOf("stop")) }
            // The stop cuts short a subtitle file that is still being added (see
            // sidecarAdder); mpv is not destroyed under that command, nor under a read
            // of the stats overlay's.
            synchronized(subAddLock) { runCatching { m.destroy() }.onFailure { Timber.w(it, "mpv destroy") } }
            Timber.i("mpv destroyed")
        }
    }

    /**
     * How libass finds the bundled fonts and the system's: through fontconfig, by name, on
     * demand ([fontsConf]). Written when it is not what it should be (once in an app's run:
     * it was written at every player's open, on the main thread), and named to fontconfig.
     */
    private fun useFontsConf(configDir: File, cacheDir: File) {
        val conf = File(configDir, "fonts.conf")
        val fcCache = File(cacheDir, "fontconfig")
        val xml = fontsConf(fontsDir.path, fcCache.path)
        synchronized(FONTS_CONF_LOCK) {
            if (fontsConfWritten != xml) {
                fcCache.mkdirs()
                if (!conf.isFile || conf.readText() != xml) conf.writeText(xml)
                fontsConfWritten = xml
            }
        }
        android.system.Os.setenv("FONTCONFIG_FILE", conf.path, true)
        android.system.Os.setenv("FONTCONFIG_PATH", conf.parent, true)
    }

    // Last in the class, on purpose: mpv calls back on its own thread, and MPVLib adds the
    // observer and dispatches to it under one lock, so that thread is only guaranteed to see
    // the fields written BEFORE addObserver. Fields declared below the old place of this
    // (trackGen, toldFiles, ...) were written after it: on the TV (ARM) the event thread
    // still saw trackGen as null 20 minutes in, at the first track-list change of a teardown
    // ("Go to Details"), and the NullPointerException aborted the app (it came back at Home).
    // Kotlin runs initialisers in order: here, every field is set. Keep no field below.
    // (On the calls' thread: what is posted there sees every field too, mpv's start with it.)
    init {
        mpv.post {
            start()
            mpv.addObserver(this)
            mpv.addLogObserver(this)
            for ((name, fmt) in OBSERVED) mpv.observeProperty(name, fmt)
        }
    }
}

/**
 * The cache settings a load is opened with. A stream is read ahead into a cache and waits
 * for a first stretch of it before it starts ("cache-pause-initial"), so it does not start
 * and stall at once. A file on this device (a download) needs neither: with them it sat
 * "buffering" for a moment at every start although nothing had to arrive.
 */
internal fun loadCacheOptions(url: String): List<Pair<String, String>> =
    if (url.startsWith("http://") || url.startsWith("https://")) listOf("cache" to "yes", "cache-pause-initial" to "yes")
    else listOf("cache" to "auto", "cache-pause-initial" to "no")

/** FFmpeg's options for a stream mpv opens (`stream-lavf-o`); [receiveBuffer]: the socket's receive buffer in bytes, from the bench switch (null: the system's own). */
internal fun streamOptions(receiveBuffer: String?): String =
    "reconnect_on_network_error=1" + (receiveBuffer?.toLongOrNull()?.takeIf { it > 0 }?.let { ",recv_buffer_size=$it" } ?: "")

/** The mpv options that each load one of its built-in Lua scripts. */
internal val BUILTIN_SCRIPTS = listOf("osc", "load-stats-overlay", "load-console", "load-auto-profiles", "load-select", "load-positioning", "load-commands", "load-context-menu")
