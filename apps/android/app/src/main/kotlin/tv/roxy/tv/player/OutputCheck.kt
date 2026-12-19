package tv.roxy.tv.player

/**
 * Whether the sound output took the passthrough stream the track's way sends, one file at a
 * time (see MpvPlayer.checkOutput). When the output refuses the stream at its open (or
 * changes it: a device that lowers the rate to its own), mpv decodes the track for the rest
 * of the file and tries passthrough again only when its output is reloaded; a seek does not
 * bring it back. The app went on believing the track went out untouched (its log, the stats
 * overlay's "sound:" line), while the soundbar got stereo PCM.
 *
 * So: the first refusal of a file reloads mpv's sound output once (Kodi retries a
 * passthrough open that failed once, after a firmware raced it during a seek); a second one
 * decodes the track for this file, and says so. Neither is remembered past the file: a
 * stream that never starts at all is the passthrough watch's (PassthroughMemory).
 * Main thread only.
 */
internal class OutputCheck {
    /** [Later]: look again in a while (nothing open yet, or paused: not judged then). */
    enum class Act { Nothing, Later, Reload, Decode }

    private var reloaded = false
    private var done = false
    private var later = 0

    /** Another file is opened: it gets its own reload. */
    fun newFile() { reloaded = false; done = false; later = 0 }

    /**
     * What to do, the output having [aoFormat] open (mpv's `audio-out-params/format`) for a
     * track going [way]. Nothing open yet, or [paused] (a paused player may not have opened
     * the output for a track chosen meanwhile), is looked at again, [LATER_MAX] times a file.
     */
    fun look(way: SoundWay, aoFormat: String?, paused: Boolean = false): Act {
        if (done || way == SoundWay.Decoded) return Act.Nothing
        val matches = Sound.outputMatches(way, aoFormat)
        if (matches == true) return Act.Nothing
        if (matches == null || paused) return if (later++ < LATER_MAX) Act.Later else Act.Nothing
        if (!reloaded) { reloaded = true; return Act.Reload }
        done = true
        return Act.Decode
    }

    companion object {
        /** How long after a file opens, its way changes or a seek, the output is looked at: it is open by then. */
        const val SETTLE_MS = 2_500L
        /** What mpv says when it gives up a passthrough format at the output's open: look at once. */
        const val REFUSED_LINE = "Passthrough format unsupported"
        /** Looks again a file at most, while nothing is open or the player is paused. */
        const val LATER_MAX = 8
    }
}
