package tv.roxy.tv.player

/**
 * When to ask the display for a film's frame rate: only once the file's first frame is up.
 *
 * Found on the TV (November 2026): the request went out as the file loaded, and when the
 * display answered before the first frame, mpv's video output waited 2.6 to 3.4 s for it
 * (the display stayed at 60 Hz either way). Starts where the answer came after the first
 * frame took 1.3 s. Holding the request until the first frame makes that order certain.
 * Main thread only.
 */
internal class FrameRateGate {
    private var fps = 0f
    private var shown = false
    /** A file was handed to mpv and its START_FILE has not come yet: frames up now are the old file's. */
    private var awaitingStart = false

    /**
     * A file was handed to mpv (loadfile). Nothing is reset yet: mpv still plays the old
     * file, and its queued playback-restart must not count as the new file's first frame.
     * Only a real load calls this (a surface coming back with nothing to load does not).
     */
    fun loadRequested() { awaitingStart = true }

    /** mpv's START_FILE, in event order: the new file is opening; hold its rate until its first frame. */
    fun fileStarted() { awaitingStart = false; shown = false; fps = 0f }

    /** The file's rate is known: the rate to ask for now, or null while held. */
    fun hint(rate: Float): Float? { fps = rate; return if (shown && !awaitingStart) rate else null }

    /** A frame is up (mpv's playback-restart, also after seeks): the held rate, the first time only. */
    fun firstFrame(): Float? {
        if (shown || awaitingStart) return null
        shown = true
        return fps.takeIf { it != 0f }
    }
}

/**
 * The rate to ask the display for: the server's, worked out from the whole file (its own
 * statistics, its packet times), else mpv's container rate with a whole-millisecond frame
 * snapped to the standard rate it stands for; none for a file of no one rate.
 *
 * mkvmerge writes a frame's length in whole milliseconds when the source gave no exact
 * rate, and 23.976 becomes 42 ms, which mpv reads as 23.81 (15 files here, 11 of them
 * Gachiakuta; 29.97 becomes 33 ms = 30.30, 59.94 17 ms = 58.82). Asked for 23.81, a
 * display that switches picks a mode for that, and mpv measures the real rate only seconds
 * after the hint has gone (Kodi: "Snap ms-quantised Matroska frame rates", 2026).
 */
internal fun frameRateHint(serverRate: Double?, variableRate: Boolean, mpvRate: Double?): Float? = when {
    variableRate -> null
    serverRate != null && serverRate > 1.0 -> serverRate.toFloat()
    mpvRate != null && mpvRate > 1.0 -> snapWholeMilliseconds(mpvRate).toFloat()
    else -> null
}

/** The standard rates, the NTSC ones first: a whole millisecond stands for those (23.976 was cut to 42 ms far more often than 24 was). */
private val STANDARD_RATES = listOf(24000.0 / 1001, 30000.0 / 1001, 60000.0 / 1001, 48000.0 / 1001, 25.0, 50.0, 24.0, 30.0, 60.0, 48.0)

/** [rate] when it is a standard rate or not a whole millisecond a frame; else the standard rate whose frame rounds to that millisecond. */
internal fun snapWholeMilliseconds(rate: Double): Double {
    if (STANDARD_RATES.any { kotlin.math.abs(it - rate) < 1e-3 }) return rate
    val ms = 1000.0 / rate
    val whole = kotlin.math.round(ms)
    if (kotlin.math.abs(ms - whole) > 1e-3) return rate
    return STANDARD_RATES.firstOrNull { kotlin.math.round(1000.0 / it) == whole } ?: rate
}
