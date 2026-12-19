package tv.roxy.tv.player

import tv.roxy.tv.api.MediaSegment

/**
 * When auto-skip jumps over an intro or an outro: at the segment's start, not at the
 * controls' next look (twice a second), which showed up to half a second of the opening
 * before the jump. Kodi found both halves of it in 2026 for its commercial breaks: its check
 * read a position refreshed every 200 ms ("up to that much of a break was shown"), and the
 * picture is shown a little ahead of the clock, so a skip at the clock's arrival still
 * showed the break's first picture.
 */
internal object AutoSkip {
    /** The skip is made this much before the start: the picture is shown ahead of the clock. */
    const val LEAD_S = 0.04
    /** A start nearer than this, at the playing speed, gets a timer of its own (the controls look every 500 ms). */
    const val LOOK_AHEAD_MS = 750L

    /** A segment the playhead is in (from [LEAD_S] before its start) that has not been skipped yet. */
    fun due(pos: Double, segments: List<MediaSegment>, skipped: (MediaSegment) -> Boolean): MediaSegment? =
        segments.firstOrNull { pos >= it.startSec - LEAD_S && pos < it.endSec - 1.0 && !skipped(it) }

    /**
     * Milliseconds until the next segment to skip is [due], when that is sooner than the
     * controls' next look would catch it; null otherwise (paused, none near, none left).
     */
    fun msUntilNext(pos: Double, speed: Double, paused: Boolean, segments: List<MediaSegment>, skipped: (MediaSegment) -> Boolean): Long? {
        if (paused || speed <= 0.0) return null
        val next = segments.filter { it.startSec - LEAD_S > pos && !skipped(it) }.minByOrNull { it.startSec } ?: return null
        val ms = kotlin.math.round((next.startSec - LEAD_S - pos) / speed * 1000).toLong()
        return ms.takeIf { it <= LOOK_AHEAD_MS }
    }
}
