package tv.roxy.tv.player

/**
 * One file's passthrough watchdog (see MpvPlayer.watchPassthrough): polled every
 * [POLL_MS] while the file plays; [Verdict.Failed] when the position has not moved though
 * the player had everything it needed to play. It belongs to the file it was armed for:
 * [url] is that file, and a new file cancels it. Without that it went on polling into the
 * next file and reopened the NEW file at the OLD one's position. Main thread only.
 *
 * Two ways passthrough fails, and one limit for each:
 *  - the start is over and the clock stands still ([GIVE_UP_MS]);
 *  - the start never ends ([START_GIVE_UP_MS]): mpv has the picture and has read ahead, and
 *    waits for sound that will not come. This is what a passthrough that cannot be set up
 *    looks like (seen with a player library whose FFmpeg had no S/PDIF muxer: no sound
 *    output was opened, nothing was logged, and the start stayed open for good).
 *
 * Time a viewer's pause or the network holds the player does not count. A start counts only
 * while enough of the file is read ahead to play ([Now.read]): a start that waits for the
 * network is the network's. From 0.5.0 to 0.6.66 no start counted at all, so the second
 * kind of failure was never caught and the player showed its spinner for good.
 */
internal class PassthroughWatch(val url: String, val transcoded: Boolean, startPos: Double) {
    sealed interface Verdict {
        /** Poll again in [POLL_MS]. */
        data object Wait : Verdict
        /** Nothing more to watch: the audio clock runs, the watch was cancelled, or it gave up polling. */
        data object Done : Verdict
        /** Passthrough never started: decode the codec here and reopen [url] at [at]. */
        data class Failed(val at: Double) : Verdict
    }

    /**
     * The player at one poll. [pos]: mpv's `time-pos`; [paused]: the viewer's pause;
     * [buffering]: mpv waits for the network (`paused-for-cache`); [starting]: the file's
     * start, or a seek, is not over (`seeking`); [readAhead]: seconds of the file read past
     * the position (`demuxer-cache-duration`); [readDone]: the reader has all it will
     * read for now, as at the end of a file (`demuxer-cache-idle`).
     */
    data class Now(
        val pos: Double?,
        val paused: Boolean = false,
        val buffering: Boolean = false,
        val starting: Boolean = false,
        val readAhead: Double? = null,
        val readDone: Boolean = false,
    ) {
        /** Enough of the file is here for the player to start: what it waits for is not the network. */
        val read: Boolean get() = readDone || (readAhead ?: 0.0) >= READ_AHEAD_S
    }

    /**
     * Where the clock goes on from: the place asked for, until the file is seen before it. A
     * resume on the TV starts at the keyframe before its place (up to 10 s before), and a
     * viewer goes back 10 s as soon as they see where they are; the clock then ran for longer
     * than [GIVE_UP_MS] without passing the place asked for, and a passthrough that played was
     * taken for one that never started: the file was opened again, its sound decoded, and the
     * second time the soundbar got no surround of that codec any more.
     */
    private var from = startPos
    private var tryingMs = 0L
    private var startingMs = 0L
    private var polls = 0
    var cancelled = false
        private set

    /** Another file is loading: this one's watch is over. */
    fun cancel() { cancelled = true }

    fun poll(now: Now): Verdict {
        if (cancelled) return Verdict.Done
        polls++
        if (now.pos != null && now.pos > from + 0.5) return Verdict.Done // the audio clock runs
        if (now.pos != null && now.pos < from) from = now.pos
        when {
            now.paused || now.buffering -> {}
            now.starting -> if (now.read) startingMs += POLL_MS
            else -> tryingMs += POLL_MS
        }
        if (tryingMs < GIVE_UP_MS && startingMs < START_GIVE_UP_MS) return if (polls < MAX_POLLS) Verdict.Wait else Verdict.Done
        cancelled = true
        return Verdict.Failed(now.pos ?: from)
    }

    /** For the log: what the watch has counted so far. */
    fun counted(): String = "playing ${tryingMs / 1000.0} s, starting ${startingMs / 1000.0} s"

    companion object {
        const val POLL_MS = 1500L
        const val GIVE_UP_MS = 6000L
        /**
         * Longer than [GIVE_UP_MS]: a start with the file read ahead still has work of its
         * own (decoders, an exact seek to the place to resume at, the sound output), about a
         * second on a television, a few at worst.
         */
        const val START_GIVE_UP_MS = 9000L
        /** Seconds read ahead with which a start is no longer waiting for the network. */
        const val READ_AHEAD_S = 1.0
        private const val MAX_POLLS = 400
    }
}
