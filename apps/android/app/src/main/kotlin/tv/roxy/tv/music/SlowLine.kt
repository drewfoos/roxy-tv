package tv.roxy.tv.music

import java.util.ArrayDeque

/*
 * A line too slow for the songs. A song that comes slower than it plays was played in
 * pieces: a few seconds of it, silence, a few seconds more, to its end and through the next
 * one (music audit 2026-12-27, MA-9: a 24-bit FLAC is 2.8 Mbit/s, a hotel's Wi-Fi often
 * less, and only on mobile data is a lighter song asked for). So how fast it comes is
 * measured ([SongPace]), and once it runs dry it is asked for as light as the line carries
 * ([lighterFor]), from where it stands; the songs after it too, for a while ([LineLimit]).
 */

/** What a song is asked for as on a slow line, kbit/s: the best that fits. (Under Opus at 64 there is nothing worth hearing.) */
val LIGHTER = listOf(320, 192, 128, 96, 64)

/** How much of what the line was seen to carry a song may take. */
const val LINE_SHARE = 0.8

/**
 * The kbit/s to ask for when a song of [has] kbit/s comes at [part] of the speed it plays at:
 * the best of [LIGHTER] that fits in [LINE_SHARE] of what the line carries, or the lightest
 * of them when none does. Null: that is no lighter than the song is, or what the song takes
 * is not known.
 */
fun lighterFor(has: Int, part: Double): Int? {
    if (has <= 0) return null
    val fits = has * part * LINE_SHARE
    return (LIGHTER.firstOrNull { it <= fits } ?: LIGHTER.last()).takeIf { it < has }
}

/** The lighter of a quality as it is set ([QUALITY_ORIGINAL] or kbit/s) and what the line carries ([kbps]; null: anything). */
fun lighterOf(quality: String, kbps: Int?): String = when {
    kbps == null -> quality
    (quality.toIntOrNull() ?: Int.MAX_VALUE) <= kbps -> quality
    else -> kbps.toString()
}

/**
 * How fast a song comes against how fast it plays: 0.6 is three fifths of what it takes.
 * By how far it had come at each second of late, so by the song's own time, whatever its
 * bitrate does.
 */
class SongPace(private val now: () -> Long) {
    /** When it was looked at, and how far the song had come then (ms of the song). */
    private val seen = ArrayDeque<Pair<Long, Long>>()
    private var id: String? = null

    /** What was seen says nothing any more: the song was dragged to another place, or opened again. */
    fun forget() = seen.clear()

    /** Looked at every second or so while a song is meant to play. */
    fun look(id: String?, bufferedMs: Long) {
        if (id != this.id || (seen.peekLast()?.second ?: 0) > bufferedMs) seen.clear()
        this.id = id
        val last = seen.peekLast()
        if (last != null && bufferedMs > last.second) {
            // Nothing had come for a while (a line that was gone, a server still making the song ready): how fast it came
            // before says nothing of how fast it comes now, and the wait itself is no speed.
            if (now() - grew > PACE_BREAK_MS) { seen.clear(); seen.addLast(last) }
        }
        if (last == null || bufferedMs > last.second) grew = now()
        seen.addLast(now() to bufferedMs)
        while (now() - seen.first.first > PACE_WINDOW_MS) seen.removeFirst()
    }

    /** When something of it last came. */
    private var grew = 0L

    /** The song's speed of late; null: too little was seen to say, or nothing comes now ([SongStall] looks after that). */
    fun part(): Double? {
        val from = seen.peekFirst() ?: return null
        val over = grew - from.first
        return if (over < PACE_NEEDS_MS || now() - grew > PACE_BREAK_MS) null else (seen.last.second - from.second).toDouble() / over
    }
}

/** How far back the speed of a song is looked at, how much of that is needed to say one, and how long nothing may come for it to be one. */
const val PACE_WINDOW_MS = 20_000L
const val PACE_NEEDS_MS = 4_000L
const val PACE_BREAK_MS = 3_000L

/** At this part of a song's speed and above, the line is not what it ran dry for. */
const val PACE_ENOUGH = 0.95

/**
 * What songs may take on this way to the server, once one was seen to be too much for it.
 * It holds for [LINE_LIMIT_MS] and then the songs are asked for as they were again (the line
 * may be better); where one runs dry anew, it holds twice as long as the last time, a few
 * hours at most. Another network is another line, and begins with none.
 */
class LineLimit(private val now: () -> Long, private val way: () -> String) {
    private class Limit(val kbps: Int, val way: String, val since: Long, val holds: Long)
    @Volatile private var last: Limit? = null

    /** The most a song may take now, kbit/s; null: anything. */
    val kbps: Int? get() = last?.takeIf { now() - it.since < it.holds && it.way == way() }?.kbps

    fun set(kbps: Int) {
        val was = last?.takeIf { it.way == way() }
        // (Taken lower while it holds is still the same finding.)
        val holds = if (was == null) LINE_LIMIT_MS else if (this.kbps != null) was.holds else (was.holds * 2).coerceAtMost(LINE_LIMIT_MOST_MS)
        last = Limit(kbps, way(), now(), holds)
    }
}

const val LINE_LIMIT_MS = 20 * 60_000L
const val LINE_LIMIT_MOST_MS = 3 * 60 * 60_000L

/** What the listener is told, once, when songs come lighter for the line's sake. */
const val NOTE_LIGHTER = "Slow connection. Sound quality lowered."
