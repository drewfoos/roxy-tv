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
 *
 * A refusal can also leave NO output open (Kodi #31292, its report's item 4, seen on mpv
 * 0.42 as the app builds it): mpv gives the passthrough up, says it falls back to PCM, and
 * opens nothing until its audio chain is made again. At a file's open the start then waits
 * for that sound for good (mpv's "seeking" stays true, the picture held: the passthrough
 * watch decoded it 6-9 s later); in the middle of a film the picture runs on in silence. An
 * `ao-reload` does nothing then (there is no output to reload), a seek does: an exact seek
 * to where it stands opens the decoded output, and the reload that follows tries the stream
 * again ([Act.Kick]). Refused once more with nothing open, the track is decoded at once: a
 * change of mpv's `audio-spdif` opens the output by itself.
 * Main thread only.
 */
internal class OutputCheck {
    /**
     * [Later]: look again in a while (nothing open yet, or paused: not judged then).
     * [Kick]: refused with nothing open: an exact seek to where it stands opens the output.
     */
    enum class Act { Nothing, Later, Kick, Reload, Decode }

    private var reloaded = false
    private var done = false
    private var later = 0
    /** mpv said it gave a passthrough format up ([REFUSED_LINE]) and no output has opened since. */
    private var refused = false
    private var kicked = false

    /** Another file is opened: it gets its own reload. */
    fun newFile() { reloaded = false; done = false; later = 0; refused = false; kicked = false }

    /** mpv's [REFUSED_LINE] was seen: what it leaves open (it may be nothing) is a refusal. */
    fun refusedSeen() { refused = true }

    /**
     * The start (or a seek) waits for sound that a refusal left nothing open for: mpv's
     * "seeking" then stays true for good, so it is not waited out (see MpvPlayer.checkOutput).
     */
    fun heldByRefusal(aoFormat: String?): Boolean = refused && aoFormat.isNullOrEmpty()

    /**
     * What to do, the output having [aoFormat] open (mpv's `audio-out-params/format`) for a
     * track going [way]. Nothing open yet, or [paused] (a paused player may not have opened
     * the output for a track chosen meanwhile), is looked at again, [LATER_MAX] times a file;
     * nothing open after a refusal, playing, is that refusal ([Act.Kick] the first time).
     */
    fun look(way: SoundWay, aoFormat: String?, paused: Boolean = false): Act {
        if (done || way == SoundWay.Decoded) return Act.Nothing
        val matches = Sound.outputMatches(way, aoFormat)
        if (matches != null) refused = false // an output is open: it is what is judged
        if (matches == true) return Act.Nothing
        if (matches == null && refused && !paused) {
            refused = false
            if (!kicked && !reloaded) { kicked = true; return Act.Kick }
            done = true
            return Act.Decode
        }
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
