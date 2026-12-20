package tv.roxy.tv.player

/**
 * A hardware decoder that fails in the middle of a file. mpv then goes on to its next way of
 * decoding for the rest of the file: the copy mode, then software. A 4K HEVC film in
 * software on the TV is a slide show, and nothing said why: the file had started in
 * hardware (Kodi audit, 2026-12-19; Kodi resets its codec and stays in hardware).
 *
 * mpv says it in its log, as a warning only when the decoder had worked before ("Attempting
 * next decoding method after failure of mediacodec."), and its `hwdec-current` then names
 * where it landed. Both are kept here as one line, for the stats overlay and the app's log,
 * until the next file. Called on mpv's event thread; read by any.
 */
internal class DecoderWatch {
    /** What happened to this file's decoder ("hardware decoding (mediacodec) gave up at 0:12:34: now software"); null: nothing. */
    @Volatile var note: String? = null
        private set
    private var gaveUp: String? = null

    @Synchronized fun newFile() { note = null; gaveUp = null }

    /**
     * A line of mpv's log at [level] (mpv's numbers: 30 is a warning). The line to say when it
     * is the one about a decoder that had worked and failed, at [atSec] of the file.
     */
    @Synchronized fun logLine(line: String, level: Int, atSec: Double?): String? {
        if (level > WARNING) return null // while mpv tries its ways at a file's start it says the same, quietly: not a failure
        val method = FAILED.find(line)?.groupValues?.get(1) ?: return null
        gaveUp = "hardware decoding ($method) gave up at ${clock(atSec)}"
        note = gaveUp
        return note
    }

    /** mpv's `hwdec-current` is [now] (null: no decoder is open). The line to say when that is where a failed decoder landed. */
    @Synchronized fun decoderIs(now: String?): String? {
        val before = gaveUp ?: return null
        if (now.isNullOrEmpty()) return null
        val said = "$before: now " + if (now == "no") "software" else now
        if (said == note) return null
        note = said
        return said
    }

    private fun clock(sec: Double?): String {
        val s = (sec ?: return "an unknown place").toLong().coerceAtLeast(0)
        return "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    }

    companion object {
        private const val WARNING = 30
        private val FAILED = Regex("""Attempting next decoding method after failure of (.+?)\.?\s*$""")
    }
}
