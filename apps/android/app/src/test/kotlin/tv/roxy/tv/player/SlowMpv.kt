package tv.roxy.tv.player

import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvEvent
import java.util.concurrent.CopyOnWriteArrayList

/**
 * mpv step by step, for tests of the moments between two states. The stand-in's own answers
 * are quick ones: a file asked for is open and playing at once. Here a test says when each
 * step comes (the old file let go, the new one open, its first picture, the stream lost), and
 * between them mpv says what the real one says, as read in its source (player/loadfile.c,
 * playloop.c, command.c, 2026-12-26):
 *
 * - `time-pos` is not there at all while a file opens or nothing is loaded; open and with no
 *   picture yet it is 0.0, or a file's `start` (its seek is made at once). A conversion is
 *   not started anywhere by mpv, so it says 0.0 until its first picture, wherever it begins.
 * - A `seek` with no file open is refused and forgotten.
 * - A `loadfile` ends the file that is there first (END_FILE), then begins (START_FILE). One
 *   that comes while the old file is still being let go takes the place of the one that was
 *   waiting: that one never begins, and nothing is said of it.
 * - At the end of a stream, cut short or not, mpv pauses by itself and holds the file (keep-open).
 * - A conversion cannot be gone back in: a seek is made in what is held (demux.c,
 *   find_cache_seek_range) or not at all. While its beginning is still held, every place
 *   before it means the beginning: that is where the seek lands, whatever was asked for. Once
 *   the beginning was dropped (demuxer-max-back-bytes) such a seek does nothing.
 * - A picture given up (`vid=no`) does not come back in a conversion.
 * - A track of the file that is turned on (`sid`, `aid`, `vid`; not off) has it read again from
 *   where it is: whatever was read ahead, of every track, is dropped (demux.c, select_track and
 *   initiate_refresh_seek). Not in a conversion, which cannot be gone back in.
 * - That it waits for its stream (`paused-for-cache`) is of one file: not there between two, and
 *   false once the next is open.
 * - A file whose `start` is not sought exactly (`hr-seek=no`) says that place until its first
 *   picture, and then the keyframe's, before it.
 * - A stream that was opened beside the one that played is open, with its picture, as soon as
 *   mpv has let the old one go (0.02 to 0.05 s measured; tools/libmpv-check/run.sh ahead).
 */
internal class SlowMpv(private val lib: MPVLib) : MPVLib.Core {
    /** A file asked of mpv: [url], where it is to be played from ([at]: a conversion's own beginning, a file's `start`), and where a conversion begins. */
    class Asked(val url: String, val conversion: Boolean, val begins: Double, val at: Double, /** It was open already, beside what played. */ val here: Boolean = false, /** The media token it was asked with. */ val token: String? = null) {
        override fun toString() = url.substringAfter("/v1/").substringBefore("&mt=")
    }

    /** Everything asked for, in order; [skipped]: what never began. */
    val asked = CopyOnWriteArrayList<Asked>()
    val skipped = CopyOnWriteArrayList<Asked>()
    /** What has been open. */
    val wereOpen = CopyOnWriteArrayList<Asked>()
    /** Seeks mpv refused, for want of a file or of a way back in a conversion. */
    val refusedSeeks = CopyOnWriteArrayList<String>()

    /** How long the files are, in seconds. */
    @Volatile var length = 1440.0
    /** The old file is let go only when the test says so ([letGo]): a second `loadfile` in between takes the first one's place. */
    @Volatile var holdLetGo = false
    /** A file asked for is open and playing as soon as it has begun, as on a fast line. */
    @Volatile var quick = false
    /** A seek in a file has its picture at once. */
    @Volatile var quickSeeks = true
    /**
     * The file's stream is refused from now on (the file is gone from the server, or the server
     * is): what is held plays, a seek out of it fails. mpv takes that for the end of the file and
     * goes to the last picture there is (its log of 2026-12-27: "Seek failed", "EOF reached",
     * "seeking to last frame", time-pos 150.023 of 150.023, eof-reached, no stream-pos).
     */
    @Volatile var seeksFail = false
    /** The same, asked of the file that is open at each seek. */
    @Volatile var seekFails: (Asked) -> Boolean = { false }
    /**
     * The other way it was seen to end there (the same day, the same file): the place it was sent
     * to stands, and the length of the refusal is the stream's from then on (11789526 of 86 bytes).
     */
    @Volatile var refusalIsTheFile = false
    private var failing = false
    /** Seconds held ahead of the picture, and behind it. */
    @Volatile var ahead = 30.0
    /** How many times the file was read again from where it is, for a track that was turned on. */
    @Volatile var readAgain = 0; private set
    private val tracksOn = HashMap<String, Int>()
    /** How far before its `start` a file's keyframe lies: a file opened with `hr-seek=no` begins there. */
    @Volatile var keyframe = 0.0
    @Volatile var behind = 60.0
    /** What is held began at the stream's beginning when this is it. */
    private var heldFrom = 0.0

    private var file: Asked? = null
    private var next: Asked? = null
    private var ending = false
    /** The file has had no picture yet. */
    private var first = false
    @Volatile var open = false; private set
    @Volatile var picture = false; private set
    @Volatile var stalled = false; private set
    /** The picture is black though the file plays: given up, or opened without one. */
    @Volatile var black = false; private set

    /** The file mpv has, opening or open. */
    val current: Asked? get() = synchronized(this) { file }
    val opening: Boolean get() = synchronized(this) { file != null && !open }
    val place: Double? get() = lib.now("time-pos") as? Double
    /** The picture moves. (Not that of a file which is being let go.) */
    val moves: Boolean get() = synchronized(this) { open && picture && !stalled && !ending && lib.now("pause") != true && lib.now("eof-reached") != true }

    init { lib.core = this; say("duration", null) }

    private fun say(name: String, value: Any?) = lib.say(name, value)
    private fun idle() = say("core-idle", !(picture && !stalled && lib.now("pause") != true && lib.now("eof-reached") != true))

    override fun command(cmd: List<String>): Unit = synchronized(this) {
        when (cmd.firstOrNull()) {
            "loadfile" -> {
                val url = cmd[1]
                val conversion = "/transcode?" in url
                val begins = if (conversion) url.substringAfter("start=", "0").substringBefore('&').toDouble() else 0.0
                val start = lib.now("start")?.toString()?.toDoubleOrNull()
                val f = Asked(url, conversion, begins, at = start ?: begins, here = lib.tookAhead, token = lib.now("http-header-fields")?.toString()?.substringAfter("Media-Token: ", ""))
                asked += f
                next?.let { skipped += it }
                next = f
                if (file == null) begin() else { ending = true; if (!holdLetGo) letGo() }
            }
            "seek" -> {
                val by = cmd[1].toDouble()
                val at = place
                if (file == null || !open || at == null) { refusedSeeks += cmd.toString(); return }
                val to = if (cmd.getOrNull(2)?.startsWith("absolute") == true) by else at + by
                if (file!!.conversion && (to > at + ahead || (to < heldFrom && heldFrom > file!!.begins))) { refusedSeeks += cmd.toString(); return }
                say("eof-reached", false)
                say("time-pos", to.coerceIn(0.0, length))
                lib.send(MpvEvent.MPV_EVENT_SEEK)
                picture = false
                say("seeking", true); idle()
                failing = (seeksFail || seekFails(file!!)) && !file!!.conversion && (to < heldFrom || to > at + ahead)
                if (quickSeeks) picture()
            }
            "stop" -> { next = null; end(); say("idle-active", true) }
        }
    }

    override fun set(name: String, value: Any): Unit = synchronized(this) {
        when (name) {
            "pause" -> idle()
            "vid" -> if (open) { if (value == "no") black = true else if (file?.conversion == false) black = false }
        }
        if (name in TRACKS) {
            val on = trackOn(name)
            // (A subtitle file beside the video is read by itself.)
            val ofTheFile = lib.tracks.none { it["type"] == TRACKS[name] && it["id"] == on && it["external"] == true }
            if (tracksOn.put(name, on) != on && on > 0 && ofTheFile && open && file?.conversion == false) { readAgain++; ahead = 0.0; cache() }
        }
    }
    private fun trackOn(name: String): Int = lib.tracks.firstOrNull { it["type"] == TRACKS[name] && it["selected"] == true }?.get("id") as? Int ?: 0

    // ---- what the test makes happen ----

    /** The old file is let go of; what was asked for last begins. */
    fun letGo(): Unit = synchronized(this) { if (ending) { end(); begin() } }

    /** What there was is over (END_FILE): mpv has no place any more. */
    private fun end() {
        ending = false
        if (file == null) return
        file = null; open = false; picture = false; stalled = false; black = false; failing = false
        for (p in listOf("time-pos", "duration", "demuxer-cache-time", "demuxer-cache-duration", "demuxer-cache-state", "seeking", "paused-for-cache")) say(p, null)
        idle()
        lib.send(MpvEvent.MPV_EVENT_END_FILE)
    }

    private fun begin() {
        file = next ?: return
        next = null
        say("idle-active", false); say("eof-reached", false)
        lib.send(MpvEvent.MPV_EVENT_START_FILE)
        if (quick || file?.here == true) { opened(); picture() }
    }

    /** The file is open (FILE_LOADED), with no picture yet. */
    fun opened(): Unit = synchronized(this) {
        val f = file ?: return
        if (open || ending) return
        open = true
        wereOpen += f
        first = true
        heldFrom = f.begins
        black = lib.now("vid") == "no"
        lib.openTracks()
        for (name in TRACKS.keys) tracksOn[name] = trackOn(name)
        lib.say("time-pos", 0.0)
        if (!f.conversion) say("duration", length)
        say("seeking", true); say("paused-for-cache", false)
        lib.send(MpvEvent.MPV_EVENT_FILE_LOADED)
        // A file's `start` is a seek made at once, before anything is decoded.
        lib.now("start")?.toString()?.toDoubleOrNull()?.let { say("time-pos", it) }
    }

    /** The first picture of the file, or of the place it was sent to: the clock is its own from here. */
    fun picture(): Unit = synchronized(this) {
        val f = file ?: return
        if (!open || picture || ending) return
        if (failing) { seekRefused(); return }
        picture = true
        if (f.conversion && (place ?: 0.0) < f.begins) say("time-pos", f.begins)
        if (first && !f.conversion && lib.now("hr-seek") == "no") place?.let { say("time-pos", (it - keyframe).coerceAtLeast(0.0)) }
        first = false
        cache()
        say("seeking", false)
        lib.send(MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
        idle()
    }

    private fun cache() {
        val at = place ?: return
        val end = (at + ahead).coerceAtMost(length)
        heldFrom = maxOf(heldFrom, at - behind)
        say("demuxer-cache-time", end); say("demuxer-cache-duration", ahead.coerceAtMost(length - at))
        say("demuxer-cache-state", """{"cache-end":$end,"reader-pts":$at,"bof-cached":${heldFrom == file?.begins},"seekable-ranges":[{"start":$heldFrom,"end":$end}]}""")
    }

    /** The file plays on for [seconds] of its own time, if it plays; at its length it has ended. */
    fun plays(seconds: Double): Unit = synchronized(this) {
        if (!moves) return
        val to = (place ?: return) + seconds
        say("time-pos", to.coerceAtMost(length)); cache()
        if (to >= length) ranOut(atBytes = 1_000_000_000.0)
    }

    /** The file is read to its end, and its last picture is far on from where it was: a hole in its clock. */
    fun leapsToItsEnd(): Unit = synchronized(this) { if (moves) { say("time-pos", length); ranOut(atBytes = 1_000_000_000.0) } }

    /** Nothing more comes in: the picture stands and mpv waits for its stream. */
    fun stall(on: Boolean): Unit = synchronized(this) {
        if (file == null || (on && !picture)) return
        stalled = on
        say("paused-for-cache", on); idle()
    }

    /** An open stream is over before its end: the server went, the connection was cut. */
    fun lost(): Unit = synchronized(this) { if (open && !ending) { if (!picture) picture(); ranOut(atBytes = 400_000_000.0) } }

    /** The seek under way was refused by the stream (see [seeksFail]). */
    fun seekRefused(): Unit = synchronized(this) {
        failing = false
        if (!open || picture || ending) return
        picture = true
        if (!refusalIsTheFile) say("time-pos", length)
        say("seeking", false)
        ranOut(atBytes = if (refusalIsTheFile) 11_789_526.0 else null, of = 86.0)
    }

    private fun ranOut(atBytes: Double?, of: Double = 1_000_000_000.0) {
        stalled = false
        say("paused-for-cache", false)
        say("stream-end", atBytes?.let { of }); say("stream-pos", atBytes)
        // keep-open: the last picture stands, and mpv pauses by itself.
        say("eof-reached", true); say("pause", true); idle()
    }

    /** The file that is opening does not open: refused by the server with [status], or nobody there (null). */
    fun refused(status: Int? = null): Unit = synchronized(this) {
        if (file == null || open || ending) return
        // (FFmpeg passes over a 401 without a word: check_http_code in its http.c.)
        if (status != null && status != 401) lib.log("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN, "http: HTTP error $status Refused")
        file = null; black = false
        for (p in listOf("time-pos", "duration", "seeking")) say(p, null)
        lib.send(MpvEvent.MPV_EVENT_END_FILE)
        say("idle-active", true); idle()
    }

    private companion object { val TRACKS = mapOf("sid" to "sub", "aid" to "audio", "vid" to "video") }
}
