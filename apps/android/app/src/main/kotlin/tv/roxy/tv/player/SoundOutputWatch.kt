package tv.roxy.tv.player

/**
 * When to look at the sound outputs again, and when to open the playing file again for an
 * output that changed (a soundbar switched off or on, headphones, another output chosen).
 * The session reports and asks; the decisions are here, so they can be tested without a
 * device. Main thread only.
 *
 *  - Outputs change in bursts (a soundbar that wakes is removed, added, and lists its
 *    formats a moment later): they are looked at once they have been quiet for [settleMs],
 *    not at every report.
 *  - A paused player is left paused: the file is opened again when the viewer plays, not
 *    under the pause (opened then, it would start to play by itself: a soundbar that goes
 *    to sleep under a paused film would have set it going on the television's speakers).
 *  - A file that cannot be opened again just now (it is being opened, or the stream is
 *    being reconnected) is opened again when it can be: the change is not lost.
 */
internal class SoundOutputWatch(private val settleMs: Long = SETTLE_MS) {
    private var reportedAt: Long? = null
    private var reloadDue = false

    /** The outputs, or the route among them, were reported to have changed at [now]. */
    fun reported(now: Long) { reportedAt = now }

    /** True once per burst of reports, when it has been quiet for [settleMs]: look at the outputs now. */
    fun lookDue(now: Long): Boolean {
        val at = reportedAt ?: return false
        if (now - at < settleMs) return false
        reportedAt = null
        return true
    }

    /** The look found that the output takes other things than the player was told. */
    fun changed() { reloadDue = true }

    /** A reload is waited for (the diagnostics panel says so). */
    val waiting: Boolean get() = reloadDue

    /**
     * True when the playing file is to be opened again now: the output changed, the
     * player is not paused, and a file is playing that can be reopened ([canReload]).
     */
    fun reloadNow(paused: Boolean, canReload: Boolean): Boolean {
        if (!reloadDue || paused || !canReload) return false
        reloadDue = false
        return true
    }

    companion object {
        const val SETTLE_MS = 1500L
    }
}
