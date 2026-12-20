package tv.roxy.tv.player

import android.os.Process
import android.os.SystemClock

/** Snapshot of the mpv properties the spike measures. All nullable: mpv returns null before a file is loaded. */
data class MpvStats(
    val hwdecCurrent: String?,
    val videoCodec: String?,
    val videoFormat: String?,
    val pixelFormat: String?,
    val width: Int?,
    val height: Int?,
    val containerFps: Double?,
    val estimatedVfFps: Double?,
    val displayFps: Double?,
    val frameDropCount: Int?,
    val decoderFrameDropCount: Int?,
    val voDelayedFrameCount: Int?,
    val mistimedFrameCount: Int?,
    val avSync: Double?,
    val timePos: Double?,
    val duration: Double?,
    val paused: Boolean?,
    val pausedForCache: Boolean?,
    val cacheDuration: Double?,
    val cacheSpeedBytes: Int?,
    val subCodec: String?,
    val subTitle: String?,
    val subLang: String?,
    val audioCodec: String?,
    val audioParams: String?,
    val audioChannels: String?,
    val vo: String?,
    val ao: String?,
    val videoOutParams: String?,
    val gamma: String?,
    val primaries: String?,
    val fontLog: List<String>,
    /** What became of this file's hardware decoder when it failed (see DecoderWatch); null: nothing happened to it. */
    val decoderNote: String? = null,
    /**
     * The display's rate as mpv works it out from when its frames were shown (with Smooth
     * Motion); null where it cannot. mpv is told the display's rate by the app ([displayFps]),
     * and a display that runs a little off what it says (59.94 for 60) breaks the cadence
     * every few seconds: the two side by side show it.
     */
    val estimatedDisplayFps: Double? = null,
    /** mpv's `video-sync` as the player set it (null: not known). */
    val videoSync: String? = null,
    /** What the sound is held back for the display's queue, ms (see displaySyncDelayMs). */
    val syncDelayMs: Int = 0,
    /** The display's rate changed in the last few seconds: mpv's measured rate is still a mix of both. */
    val displayJustChanged: Boolean = false,
) {
    /**
     * mpv's measured display rate, when it means something: only with a display sync (with
     * the sound as the clock mpv measures nothing worth showing), and not in the seconds after
     * the display changed its rate (it keeps its old samples: 38.5 Hz was shown on a phone
     * panel at 24/120; six-area audit T9).
     */
    private val measured: Double? get() = estimatedDisplayFps.takeIf { videoSync?.startsWith("display") == true && !displayJustChanged }

    fun lines(cpuPercent: Double, cores: Int): List<String> = listOfNotNull(
        "video: ${videoCodec ?: "-"} ${width ?: 0}x${height ?: 0} ${pixelFormat ?: ""}  hwdec=${hwdecCurrent ?: "none (software)"}",
        decoderNote?.let { "  $it" },
        "fps: container=${fmt(containerFps)} output=${fmt(estimatedVfFps)} display=${fmt(displayFps)}${measured?.let { " (measured ${fmt(it, 3)})" } ?: ""}  avsync=${fmt(avSync, 3)}",
        // What avsync cannot see (T9): with a display sync the picture waits in the display's
        // queue, and the sound is held back for it; with the sound as the clock, the cadence.
        videoSync?.let { v -> "sync: $v" + when {
            syncDelayMs > 0 -> "  sound held $syncDelayMs ms for the display's queue (avsync does not see it)"
            v == "audio" -> "  frames timed by the sound (a 3:2 cadence is not measured here)"
            else -> ""
        } },
        "drops: vo=${frameDropCount ?: 0} decoder=${decoderFrameDropCount ?: 0} delayed=${voDelayedFrameCount ?: 0} mistimed=${mistimedFrameCount ?: 0}",
        "pos: ${fmtTime(timePos)} / ${fmtTime(duration)}  ${if (paused == true) "PAUSED" else ""}${if (pausedForCache == true) " BUFFERING" else ""}  cache=${fmt(cacheDuration)}s @${(cacheSpeedBytes ?: 0) / 1024} KiB/s",
        "sub: ${subCodec ?: "-"} ${subTitle ?: ""} ${subLang ?: ""}   audio: ${audioCodec ?: "-"} ${audioParams ?: ""} ch=${audioChannels ?: "-"}",
        "out: vo=${vo ?: "-"} ao=${ao ?: "-"} matrix=${videoOutParams ?: "-"} gamma=${gamma ?: "-"} primaries=${primaries ?: "-"}",
        "cpu: ${"%.0f".format(cpuPercent)}% of one core ($cores cores)",
    )

    private fun fmt(d: Double?, digits: Int = 2) = if (d == null) "-" else "%.${digits}f".format(d)
    private fun fmtTime(d: Double?): String {
        if (d == null) return "-"
        val s = d.toLong()
        return "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    }
}

/** Process CPU usage sampler: percent of one core used by this process since the last sample. */
class CpuSampler {
    private var lastCpuMs = Process.getElapsedCpuTime()
    private var lastWallMs = SystemClock.elapsedRealtime()

    fun sample(): Double {
        val cpu = Process.getElapsedCpuTime()
        val wall = SystemClock.elapsedRealtime()
        val dCpu = (cpu - lastCpuMs).toDouble()
        val dWall = (wall - lastWallMs).toDouble().coerceAtLeast(1.0)
        lastCpuMs = cpu
        lastWallMs = wall
        return dCpu / dWall * 100.0
    }
}
