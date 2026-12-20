package tv.roxy.tv.player

import java.util.Locale

/**
 * How far before a seek's keyframe mpv starts reading a Matroska stream for the sake of its
 * subtitles. For an exact seek with a subtitle track on (every seek the app makes), mpv
 * starts at the cluster of the line that is on screen at the keyframe, up to 10 s earlier
 * (1 s where the file's index says nothing of the lines' lengths), and every packet of every
 * track from there to the keyframe is fetched and thrown away. For an anime episode that is
 * little (0.4 MB a second); for a remux it was 17 MB before the keyframe, and a far seek
 * over Wi-Fi took 3.6 s where 1.8 s would do (Kodi audit, 2026-12-19; mpv's own switch for
 * it does not reach exact seeks). Kodi reads back nothing, and shows no line that began
 * before the keyframe.
 *
 * So the window is held to about [BYTES] of the file: all of mpv's 10 s for an episode, under
 * a second for a remux, where a line that began longer ago than that shows from the next
 * line on. Only a stream from the server: a file on the device reads back for nothing.
 */
internal object SubtitlePreroll {
    /** What reading back before a keyframe may cost: about half a second of a 60 Mbit/s link. */
    const val BYTES = 4L * 1024 * 1024
    /** mpv's own windows: with the lines' lengths in the index, and without. */
    const val MPV_INDEX_SECS = 10.0
    const val MPV_SECS = 1.0

    /** The window in seconds for a file that takes [bytesPerSec] of the link; null: mpv's own (the file is small, or its size is not known). */
    fun secs(bytesPerSec: Long): Double? {
        if (bytesPerSec <= 0) return null
        val secs = BYTES.toDouble() / bytesPerSec
        return if (secs >= MPV_INDEX_SECS) null else secs
    }

    /** mpv's options for the one file a load opens ([streamed]: from the server, as the file it is), none when mpv's own windows stand. */
    fun options(bytesPerSec: Long, streamed: Boolean): List<String> {
        val secs = (if (streamed) secs(bytesPerSec) else null) ?: return emptyList()
        fun s(v: Double) = String.format(Locale.ROOT, "%.2f", v)
        return listOf("demuxer-mkv-subtitle-preroll-secs-index=${s(secs)}", "demuxer-mkv-subtitle-preroll-secs=${s(minOf(secs, MPV_SECS))}")
    }
}
