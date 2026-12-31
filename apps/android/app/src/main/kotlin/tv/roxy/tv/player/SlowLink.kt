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
 *   full, or a stream read to its end, reads nothing and says nothing of the link. For
 *   [farTooSlowForMs] where the line was measured to carry not even half of it: an 8.6 Mb/s
 *   file on a line of 1.7 showed its first picture after 27 s, all of them waited in vain, or
 * - so little that what is read ahead will be gone in three seconds: the other quality is
 *   opened beside this one ([ChangeOver]), which plays on meanwhile, on what is left of it.
 *
 * Before, a stream that kept stalling with the server answering was reopened at the same
 * quality, which stalled again: a 5-20 Mb/s original over a relayed Tailscale path or weak
 * mobile data stalled every few seconds for the whole episode.
 */
internal class SlowLink(
    private val windowMs: Long = 5 * 60_000L,
    private val slowForMs: Long = 20_000L,
    private val farTooSlowForMs: Long = 5_000L,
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
     * Not a moment that says anything of the link (paused, a seek or a load just made, another
     * track, a reconnect, the server away): what was being timed starts again; the stalls counted
     * stay. [starved]: mpv waits for data. A wait that began now is that moment's doing however
     * long it takes, and is no stall when looking goes on: two changes of the subtitles whose
     * waits were longer than the quiet after them sent a good line down to 1080p light.
     */
    fun notLooking(starved: Boolean) {
        starving = starved
        slowSince = null
    }

    /**
     * A look (every half second while the stream plays). [starved]: mpv waits for data;
     * [speedBps]: what the link brings, bytes per second (null: not known); [needBps]: what the
     * stream needs, bytes per second (0: not known); [aheadSec]: seconds read ahead;
     * [readerIdle]: the reader has stopped (cache full, or the stream read to its end);
     * [lineKbps]: what the line carried lately ([LineRate]; null: not measured); [lateKbps]: in
     * the last moments (null: not measured, or nothing came: an outage is no slow line).
     * True when the link is too slow for this stream (said once: [reset] after acting on it).
     */
    fun look(nowMs: Long, starved: Boolean, speedBps: Long?, needBps: Long, aheadSec: Double?, readerIdle: Boolean, lineKbps: Int? = null, lateKbps: Int? = null): Boolean {
        while (stalls.isNotEmpty() && nowMs - stalls.first() > windowMs) stalls.removeFirst()
        if (starved && !starving) stalls.addLast(nowMs)
        starving = starved
        if (stalls.size >= 2) return true
        // What is left of it is gone in three seconds: another stream needs that to be opened beside this one.
        if (!readerIdle && needBps > 0 && lateKbps != null && aheadSec != null && aheadSec < 5) {
            val pace = lateKbps * 1000.0 / 8 / needBps
            if (pace < 0.9 && aheadSec / (1 - pace) < 3) return true
        }
        val measuring = !readerIdle && needBps > 0 && speedBps != null && (aheadSec ?: 0.0) < lowAheadSec
        if (measuring && speedBps!! * 10 < needBps * 9) {
            val since = slowSince ?: nowMs.also { slowSince = it }
            val far = lineKbps != null && lineKbps * 1000L / 8 * 2 < needBps
            if (nowMs - since >= (if (far) farTooSlowForMs else slowForMs)) return true
        } else slowSince = null
        return false
    }

    companion object {
        /**
         * The quality to go down to on a line that carries [lineKbps] (null: not measured) from
         * what plays: the file itself ([QualityOption.Original], [fileKbps], of class height
         * [sourceHeight]) or a conversion. The best one the line has room for, a light one at a
         * lower rate where it takes that ([QualityOption.within]); the lightest where none fits.
         * Of a line not measured, the next one down. Null: nothing lighter than what plays, or a
         * file whose size is not known.
         *
         * It went one picture size down at a time: a 6.5 Mb/s file on a line of 3 went to 720p,
         * which took 4.3, and twenty stalling seconds later to 480p (2026-12-26 audit, KQ2).
         */
        fun stepDown(playing: QualityOption, sourceHeight: Int, fileKbps: Int = 0, lineKbps: Int? = null): QualityOption? {
            if (playing.isOriginal && sourceHeight <= 0) return null
            val now = if (playing.isOriginal) fileKbps else playing.streamKbps
            fun lighter(q: QualityOption) = now <= 0 || q.streamKbps < now * 0.95
            val offered = QualityOption.forSource(sourceHeight, fileKbps).filter { !it.isOriginal }
            if (lineKbps == null) return offered.firstOrNull { it.key != playing.key && lighter(it) }
            val room = (lineKbps * LINE_SHARE).toInt().coerceAtLeast(1)
            return offered.firstNotNullOfOrNull { q -> q.within(room)?.takeIf(::lighter) }
                ?: offered.lastOrNull { it.key != playing.key && lighter(it) }
        }

        /** How much of the line a stream may take: the rest is for what else goes over it, and for its bad moments. */
        private const val LINE_SHARE = 0.9
    }
}

/**
 * What the line has carried lately, from the bytes the app was sent while the player's reader
 * was at work. (mpv's cache-speed is one second's, and is not worked out while a read is under
 * way.) An outage is not a rate: a stretch in which nothing came for [outageMs] is left out, so
 * that a tunnel does not send the picture to the lowest quality for the rest of the evening.
 */
internal class LineRate(private val windowMs: Long = 30_000L, private val outageMs: Long = 3_000L) {
    private class Stretch(val endMs: Long, val ms: Long, val bytes: Long)
    private val stretches = ArrayDeque<Stretch>()
    private var sinceMs = -1L
    private var sinceBytes = 0L

    /** A look while the reader is at work: [totalBytes] is a count that only grows. */
    fun look(nowMs: Long, totalBytes: Long) {
        while (stretches.isNotEmpty() && nowMs - stretches.first().endMs > windowMs) stretches.removeFirst()
        // From one move of the count to the next: Android may keep a count for a second.
        if (sinceMs >= 0 && totalBytes == sinceBytes) return
        if (sinceMs >= 0 && totalBytes > sinceBytes && nowMs - sinceMs in 1 until outageMs) stretches.addLast(Stretch(nowMs, nowMs - sinceMs, totalBytes - sinceBytes))
        sinceMs = nowMs
        sinceBytes = totalBytes
        lately(nowMs, LEAST_MS)?.let { if (it > (best ?: 0)) best = it }
    }

    /** The reader stands (paused, the cache full, no stream): what comes now says nothing of the line. */
    fun rest() { sinceMs = -1L }

    /** It is another line, or not what it was. */
    fun begin() { stretches.clear(); sinceMs = -1L; best = null }

    /** The most it was seen to carry for four seconds, in kb/s, since [begin]; null: not measured. */
    var best: Int? = null
        private set

    /** In kb/s; null until four seconds of it were seen. */
    fun kbps(): Int? = over(Long.MAX_VALUE, LEAST_MS)

    /** The same of the last [forMs] alone; null where nothing came in the last [outageMs]. */
    fun lately(nowMs: Long, forMs: Long): Int? = if (stretches.isEmpty() || nowMs - stretches.last().endMs > outageMs) null else over(forMs, minOf(forMs, LEAST_MS))

    private fun over(forMs: Long, leastMs: Long): Int? {
        var ms = 0L
        var bytes = 0L
        for (s in stretches.asReversed()) { if (ms >= forMs) break; ms += s.ms; bytes += s.bytes }
        return if (ms < leastMs) null else (bytes * 8 / ms).toInt()
    }

    private companion object { const val LEAST_MS = 4_000L }
}
