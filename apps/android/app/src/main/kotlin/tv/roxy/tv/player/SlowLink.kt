package tv.roxy.tv.player

/**
 * Whether the link is too slow for the stream that plays, measured on the stream itself (no
 * test download, as Jellyfin's web player makes): what mpv already reports. Kept apart from
 * the session so it can be tested on the JVM.
 *
 * Too slow is either
 * - the second stall within [windowMs] (mpv ran out of data while playing: paused-for-cache),
 *   or
 * - for [slowForMs] on end, the link bringing less than the stream needs (cache-speed against
 *   the stream's rate) while the reader is at work and little is read ahead: a cache that is
 *   full, or a stream read to its end, reads nothing and says nothing of the link.
 *
 * Before, a stream that kept stalling with the server answering was reopened at the same
 * quality, which stalled again: a 5-20 Mb/s original over a relayed Tailscale path or weak
 * mobile data stalled every few seconds for the whole episode.
 */
internal class SlowLink(
    private val windowMs: Long = 5 * 60_000L,
    private val slowForMs: Long = 20_000L,
    /** Read ahead past this, the player has room: a slow link shows as a stall long before. */
    private val lowAheadSec: Double = 10.0,
) {
    private val stalls = ArrayDeque<Long>()
    private var starving = false
    private var slowSince: Long? = null

    /** A fresh start: a new item, a new stream at another quality. */
    fun reset() {
        stalls.clear()
        starving = false
        slowSince = null
    }

    /**
     * Not a moment that says anything of the link (paused, a seek or a load just made, a
     * reconnect, the server away): what was being timed starts again; the stalls counted stay.
     */
    fun notLooking() {
        starving = false
        slowSince = null
    }

    /**
     * A look (every half second while the stream plays). [starved]: mpv waits for data;
     * [speedBps]: what the link brings, bytes per second (null: not known); [needBps]: what the
     * stream needs, bytes per second (0: not known); [aheadSec]: seconds read ahead;
     * [readerIdle]: the reader has stopped (cache full, or the stream read to its end).
     * True when the link is too slow for this stream (said once: [reset] after acting on it).
     */
    fun look(nowMs: Long, starved: Boolean, speedBps: Long?, needBps: Long, aheadSec: Double?, readerIdle: Boolean): Boolean {
        while (stalls.isNotEmpty() && nowMs - stalls.first() > windowMs) stalls.removeFirst()
        if (starved && !starving) stalls.addLast(nowMs)
        starving = starved
        if (stalls.size >= 2) return true
        val measuring = !readerIdle && needBps > 0 && speedBps != null && (aheadSec ?: 0.0) < lowAheadSec
        if (measuring && speedBps!! * 10 < needBps * 9) {
            val since = slowSince ?: nowMs.also { slowSince = it }
            if (nowMs - since >= slowForMs) return true
        } else slowSince = null
        return false
    }

    companion object {
        /**
         * The quality one class below what plays: the file itself ([QualityOption.Original],
         * of class height [sourceHeight]) steps to the largest conversion smaller than it, a
         * conversion to the next smaller one. Null at the lowest (never below it), and for a
         * file whose size is not known or that is no larger than the lowest.
         */
        fun stepDown(playing: QualityOption, sourceHeight: Int): QualityOption? {
            val presets = QualityOption.Presets.filter { !it.isOriginal }
            return if (playing.isOriginal) {
                if (sourceHeight <= 0) null else QualityOption.forSource(sourceHeight).drop(1).firstOrNull()
            } else presets.firstOrNull { it.height < playing.height }
        }
    }
}
