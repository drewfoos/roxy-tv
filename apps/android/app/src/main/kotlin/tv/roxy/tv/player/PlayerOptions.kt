package tv.roxy.tv.player

// What the player asks of mpv and of the display, as rules apart from the player (MpvPlayer
// uses them; tests ask them directly).

/**
 * The options that hold for the one file a loadfile opens (mpv puts its own back after it),
 * comma-joined; null when it has none.
 * - [software]: a picture no hardware decoder can be named for, decoded in software.
 * - A stream from the server as the file it is ([http], not a [conversion]): how far a seek
 *   reads back for its subtitles (SubtitlePreroll), and a read that waits [DIRECT_READ_TIMEOUT_S]
 *   with no byte is given up, so FFmpeg's reconnect opens a fresh connection. With mpv's own
 *   60 s, a Wi-Fi that faded without the address going sent nothing until the server's TCP
 *   resent what it had in flight, its timer doubled at every try: the stream came back 14.2 s
 *   after a 20 s dropout ended, 2.2 s with 10 s (six-area audit N3). The server answers a
 *   range of a file in under a millisecond, so 10 s of nothing is a dead connection.
 *   Not a conversion: the server sends nothing until ffmpeg's first bytes and may take up to
 *   30 s to begin one; asked again, it would start a second conversion beside the first.
 * - A [conversion] is read [CONVERSION_AHEAD_S] ahead, not 64 MiB: the server encodes as fast
 *   as the player reads, and what it read ahead is thrown away at every far seek, step down
 *   or stop (180 s read ahead after half a minute of a 480p conversion: 123 s of the server's
 *   CPU against 80-90 s with a minute; six-area audit N9).
 */
internal fun loadfileOptions(software: Boolean, bytesPerSec: Long, http: Boolean, conversion: Boolean): String? {
    val direct = http && !conversion
    return (listOfNotNull("hwdec=no".takeIf { software }) +
        SubtitlePreroll.options(bytesPerSec, streamed = direct) +
        listOfNotNull(
            "network-timeout=$DIRECT_READ_TIMEOUT_S".takeIf { direct },
            "cache-secs=$CONVERSION_AHEAD_S".takeIf { conversion },
        )).joinToString(",").ifEmpty { null }
}

/**
 * The same of a stream opened beside the one that plays ([MpvPlayer.openAhead]): what is read
 * when it opens, each with mpv's own value where the file that plays may have another.
 */
internal fun openAheadOptions(bytesPerSec: Long, http: Boolean, conversion: Boolean): List<Pair<String, String>> {
    val direct = http && !conversion
    val own = SubtitlePreroll.options(bytesPerSec, streamed = direct).associate { it.substringBefore('=') to it.substringAfter('=') }
    return listOf(
        "network-timeout" to if (direct) "$DIRECT_READ_TIMEOUT_S" else "$MPV_READ_TIMEOUT_S",
        "demuxer-mkv-subtitle-preroll-secs-index" to (own["demuxer-mkv-subtitle-preroll-secs-index"] ?: "${SubtitlePreroll.MPV_INDEX_SECS}"),
        "demuxer-mkv-subtitle-preroll-secs" to (own["demuxer-mkv-subtitle-preroll-secs"] ?: "${SubtitlePreroll.MPV_SECS}"),
    )
}

/** A place in a film as mpv's options take it: whole seconds as such, else to the millisecond. */
internal fun startOption(seconds: Double): String =
    if (seconds == kotlin.math.floor(seconds)) "%.0f".format(java.util.Locale.ROOT, seconds) else "%.3f".format(java.util.Locale.ROOT, seconds)

/**
 * How much of a stream mpv holds ahead and behind. A minute ahead within 64 MiB on every
 * device (Kodi 22 caches 64 MB a file on the same TV): before, the TV (under 3 GB) held
 * 32 MiB, about 6 s of a remux (Wi-Fi dips of 12 s every 24 s: 3 stalls and 10 s stood; with
 * this 2 stalls and 3.9 s), and every device read 64 MiB of an episode at link speed, four
 * minutes of anime thrown away at every stop or far seek (Kodi audit R4, D5, D6). Measured on
 * the TV before it was made the rule (2026-12-20, TV-checks.md): +31 MB of the app's memory
 * while a 2.4 GB TV had 0.66 GB free. Behind: 16 MiB on such a device, 32 elsewhere, as
 * before. [benchBytes], [benchSecs]: the bench switches (debug.roxy.cachebytes, .cachesecs).
 */
internal fun readAheadOptions(lowRam: Boolean, benchBytes: String?, benchSecs: String?): List<Pair<String, String>> = listOf(
    "demuxer-max-bytes" to (benchBytes ?: "64MiB"),
    "demuxer-max-back-bytes" to if (lowRam) "16MiB" else "32MiB",
    "cache-secs" to (benchSecs ?: "60"),
)

/** How long after a change of the display's rate mpv's measured rate is a mix of the old and the new (see MpvStats). */
internal const val DISPLAY_SETTLE_MS = 5_000L

/** Seconds a read of a file streamed as it is waits with no byte before it is given up (see [loadfileOptions]). */
internal const val DIRECT_READ_TIMEOUT_S = 10

/** The same as mpv has it by itself. */
private const val MPV_READ_TIMEOUT_S = 60

/** Seconds of a conversion read ahead (see [loadfileOptions]). */
internal const val CONVERSION_AHEAD_S = 60

/**
 * Whether an open that the server refused with a 4xx ([refused4xx]) means a server that
 * reads the media token only from the URL (one from before 2026-10-31), so the player puts
 * it there from then on. Not when a file of this player already opened with the token in the
 * header ([headerWorked]), nor when the server says an API level (every server that says one
 * is newer than the header): a 401 or 403 from a token that ran out or was taken back, a
 * file gone, sent every later stream and subtitle file of the player with its token in the
 * address, where mpv's log prints it (six-area audit N8).
 */
internal fun tokenGoesIntoTheUrl(refused4xx: Boolean, headerWorked: Boolean, serverApiLevel: Int?): Boolean =
    refused4xx && !headerWorked && (serverApiLevel ?: 0) < 1

/**
 * The rate the display is asked for: the film's times the playback speed, as the frames come
 * (Media3 does the same). At 1.5x a 23.976 film is 36 frames a second, and a phone whose
 * panel had gone to 24 Hz for it could show no more than 24: a third of them were never seen
 * (six-area audit T7). Not on a TV: a vote there may switch the display's mode, a moment of
 * black at every change of speed; it keeps the film's rate.
 */
internal fun surfaceFrameRate(film: Float, speed: Double, tv: Boolean): Float =
    if (tv || film <= 0f) film else (film * speed).toFloat()

/** The display shows [display] refreshes a second, a whole number of them for each of [frames] frames a second. */
internal fun wholeMultiple(display: Double, frames: Double): Boolean {
    if (display <= 0.0 || frames <= 1.0) return false
    val ratio = display / frames
    val n = kotlin.math.round(ratio)
    return n >= 1 && kotlin.math.abs(ratio - n) / ratio < 0.003
}

/**
 * How many of the display's refreshes a frame waits in Android's buffer queue with a display
 * sync beyond what it waits with the sound as the clock (six-area audit T6): with Smooth Motion
 * mpv hands over a frame every refresh and the swap returns while the queue has room, so each
 * frame reaches the screen later than mpv believes, and mpv, with no word from the display on
 * Android, cannot see it (its avsync reads 0). Measured on the TV (2026-12-20, My Dress-Up
 * Darling S01E02, SurfaceFlinger's record of the video layer, 20 s each): queued to on screen,
 * median 3.26 refreshes with Smooth Motion and 1.47 without (54.4 and 24.5 ms at 60 Hz).
 */
internal const val DISPLAY_QUEUE_REFRESHES = 1.8

/**
 * The sound held back for the display's queue while [videoSync] is a display sync, ms: the
 * picture is [DISPLAY_QUEUE_REFRESHES] refreshes later than mpv believes, and the sound is
 * told to wait as long (mpv's display sync takes the delay without a fight: the audit's model
 * put Smooth Motion at 60 Hz from 42 ms behind the sound to 7). 30 ms at 60 Hz, 75 at 24. Changes with the display's
 * rate, which a viewer's own offset cannot follow; with the sound as the clock, nothing.
 */
internal fun displaySyncDelayMs(videoSync: String, displayFps: Double, queueRefreshes: Double = DISPLAY_QUEUE_REFRESHES): Int =
    if (!videoSync.startsWith("display") || displayFps <= 1.0) 0 else kotlin.math.round(queueRefreshes * 1000.0 / displayFps).toInt()

/**
 * The fontconfig file libass reads ([fontsDir]: the bundled fonts; [cacheDir]: fontconfig's
 * cache). Aliases point the families subtitles ask for (Arial, Calibri, ...) at the bundled
 * font of the same widths, or the closest ([FontAliases]), so libass does not fall through
 * to whatever the OS has.
 *
 * Each alias is fontconfig's `accept`, not `prefer`: `prefer` puts the stand-in BEFORE the
 * family asked for, and libass takes the first name of that list any font has, the file's
 * own fonts included, so a font the file carries was passed over for the stand-in whenever a
 * stand-in existed for its name: 1,172 styled tracks in 356 files here carry Trebuchet MS
 * (717), Arial (532), Times New Roman (462), Verdana, Tahoma (+18% wide in DejaVu Sans),
 * Roboto, Calibri, Myriad Pro, Futura, ... and all were drawn in a stand-in (found 2026-12-20,
 * with the app's libass and this file: `accept` keeps the file's font first and the stand-in
 * next; `default` puts it after the end of the list libass reads, and it is lost).
 */
internal fun fontsConf(fontsDir: String, cacheDir: String): String {
    fun alias(from: String, to: List<String>) =
        "<alias binding=\"same\"><family>$from</family><accept>" + to.joinToString("") { "<family>$it</family>" } + "</accept></alias>"
    val aliases = FontAliases.all().map { (from, to) -> alias(from, to) }
    // Colour bitmap emoji fonts (CBDT/sbix) cannot be rasterised by libass; if
    // fontconfig offers one for a missing glyph the glyph is lost. Hide them so
    // fallback reaches the bundled monochrome Noto Emoji / Symbols fonts instead.
    val reject = listOf(
        "/system/fonts/NotoColorEmoji*.ttf",
        "/system/fonts/*ColorEmoji*.ttf",
        "/system/fonts/*Emoji*.ttf",
        // The OS CJK collection sorts its SC/TC faces ahead of our JP one for kana and
        // CJK punctuation; anime subs want Japanese glyph forms, so use the bundled JP.
        "/system/fonts/NotoSansCJK*.ttc",
        "/system/fonts/NotoSerifCJK*.ttc",
    )
    // Assembled line by line: the XML declaration must be the first byte of the file,
    // and a trimIndent'ed template with multi-line insertions does not guarantee that.
    return buildString {
        appendLine("<?xml version=\"1.0\"?>")
        appendLine("<!DOCTYPE fontconfig SYSTEM \"fonts.dtd\">")
        appendLine("<fontconfig>")
        appendLine("  <dir>$fontsDir</dir>")
        appendLine("  <dir>/system/fonts</dir>")
        appendLine("  <cachedir>$cacheDir</cachedir>")
        appendLine("  <selectfont><rejectfont>")
        reject.forEach { appendLine("    <glob>$it</glob>") }
        appendLine("  </rejectfont></selectfont>")
        aliases.forEach { appendLine("  $it") }
        appendLine("</fontconfig>")
    }
}

/** An Android system property (`adb shell setprop debug.roxy.<name> <value>`), the app's bench switches; null when not set. */
internal fun benchSwitch(name: String): String? = runCatching {
    Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
}.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Whether a resumed file starts at the keyframe at or before its saved place rather than
 * exactly there. Exactly, the decoder first decodes and drops every frame from that keyframe
 * to the place: on the TV (MediaTek, about 157 frames a second of 1080p HEVC Main 10) that was
 * the start's largest part, 1.37-1.51 s from the file's opening to its picture for You and I
 * Are Polar Opposites S01E02 at 1:00 (its keyframe 7 s before) against 0.33-0.42 s at the
 * keyframe; 0.45-0.52 against 0.37-0.39 s for My Dress-Up Darling S01E02 at 5:22 (3 s before)
 * (six-area audit N6, measured 2026-12-20). The picture then starts up to a GOP earlier (most
 * players resume a little before the place). On the TV; a phone decodes faster, and is left
 * exact until measured. [bench]: `debug.roxy.resumeseek keyframe|exact`.
 */
internal fun resumeAtKeyframe(tv: Boolean, bench: String?): Boolean = when (bench) {
    "keyframe" -> true
    "exact" -> false
    else -> tv
}

/** The furthest before its place a start at the keyframe may stand (a GOP; the library's longest are about 10 s). */
internal const val KEYFRAME_BACK_S = 20.0

/**
 * The file has reached where it was asked to start ([want]), so the place it shows is its
 * own: within 3 s of it, or, started at the keyframe before it ([atKeyframe]), anywhere from
 * a GOP before it on (it was shown as the saved place until the picture got there, the bar
 * standing still for seconds while it played).
 */
internal fun startReached(want: Double, at: Double, atKeyframe: Boolean): Boolean =
    at >= want - 3.0 || (atKeyframe && at >= want - KEYFRAME_BACK_S && at <= want + 1.0)

/**
 * Where what mpv holds of a stream begins, around the picture at [at]: the start of the range
 * of its `demuxer-cache-state` ([state], as mpv prints it: JSON) that the picture stands in.
 * Null when it says none.
 */
internal fun heldFrom(state: String?, at: Double): Double? {
    if (state.isNullOrEmpty()) return null
    return runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(state) as kotlinx.serialization.json.JsonObject)["seekable-ranges"]
            .let { it as kotlinx.serialization.json.JsonArray }.map { it as kotlinx.serialization.json.JsonObject }
            .map { r -> r.number("start") to r.number("end") }
            .firstOrNull { (from, to) -> at >= from - 1.0 && at <= to + 1.0 }?.first
    }.getOrNull()
}

private fun kotlinx.serialization.json.JsonObject.number(name: String): Double = (getValue(name) as kotlinx.serialization.json.JsonPrimitive).content.toDouble()
