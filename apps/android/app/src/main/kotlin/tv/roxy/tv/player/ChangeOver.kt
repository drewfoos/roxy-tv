package tv.roxy.tv.player

/**
 * Another quality without a break in the film (2026-12-26). The new stream is opened beside
 * the one that plays ([MpvPlayer.openAhead]), from a few seconds AHEAD of the viewer's place,
 * and read while the film plays on. When the film comes to a place where the new one can be
 * begun (a keyframe) and enough of it is here, mpv goes on with that one. Before, the film
 * was gone, with a spinner in its place, from the choice until the new stream had its first
 * picture: 3 to 8 seconds on a slow line.
 *
 * mpv shows one file at a time, so the change itself is a file change: the last picture
 * stands while the decoder begins with the new one. (The web has two videos and none of
 * this: player/changeOver.ts, whose times these are where both have them.)
 *
 * This is the watching and the timing alone, without a clock or a player of its own: the
 * session looks ten times a second and does what [look] says. What the new stream is, and
 * what else changes with it, is the session's.
 */
internal class ChangeOver(
    /** Where the new stream is read from, in the film. */
    val begins: Double,
) {
    /** What there is to see at a look; the figures of the new stream are mpv's (see [MpvPlayer.aheadHeld]). */
    data class Look(
        val nowMs: Long,
        /** Where the picture is in the film. */
        val place: Double,
        val speed: Double = 1.0,
        /** The film is meant to go on, with a surface to be seen on. */
        val plays: Boolean = true,
        /** There is nothing left of the old stream: the picture stands and waits for it. */
        val starved: Boolean = false,
        /** Seconds of the new one that are here from [begins] on; below 0: it could not be opened. */
        val held: Double? = null,
        /** Its last keyframe at or before [place], and the first one after it. */
        val last: Double? = null,
        val next: Double? = null,
    )

    sealed interface Act {
        /** The film plays on; look again. */
        data object Wait : Act
        /** Go on with the new stream from [at] in the film, [inMs] from now. */
        data class Take(val at: Double, val inMs: Long) : Act
        /** Nothing comes of it: the new stream is opened in the old one's place. */
        data class GiveUp(val why: Why) : Act
    }

    /** The new stream could not be opened; it took too long; the old one ran out before it was there; nobody has watched for a while. */
    enum class Why { Failed, Late, Dry, Stood }

    private var lookedMs: Long? = null
    private var waitedMs = 0L
    private var dryMs = 0L
    private var stoodMs = 0L

    fun look(l: Look): Act {
        val since = lookedMs?.let { l.nowMs - it } ?: 0L
        lookedMs = l.nowMs
        if (l.held != null && l.held < 0) return Act.GiveUp(Why.Failed)
        if (!l.plays) {
            dryMs = 0
            stoodMs += since
            return if (stoodMs >= STOOD_MS) Act.GiveUp(Why.Stood) else Act.Wait
        }
        stoodMs = 0
        waitedMs += since
        val speed = l.speed.coerceAtLeast(0.1)
        val upTo = begins + (l.held ?: 0.0)
        fun held(from: Double, sec: Double) = l.held != null && upTo - from >= sec * maxOf(1.0, speed)
        // In a stretch of it that is here: begun at the keyframe before, and decoded up to the place.
        if (l.last != null && l.place >= l.last) {
            if (l.place - l.last <= PASSED_SEC && held(l.place, HELD_SEC)) return Act.Take(l.place, 0)
            // (Nothing plays meanwhile, however far back that keyframe is.)
            if (l.starved && held(l.place, LEAST_HELD_SEC)) return Act.Take(l.place, 0)
        }
        // The film comes to the next one before the next look.
        if (l.next != null && l.next > l.place && held(l.next, HELD_SEC)) {
            val inMs = ((l.next - l.place) / speed * 1000).toLong()
            // (A little past the keyframe: asked for from before it, mpv would begin at the one before.)
            if (inMs <= LOOK_MS + LOOK_LATE_MS) return Act.Take(l.next + 0.002, (inMs - TOLD_MS).coerceAtLeast(0))
        }
        // Standing short of where the new one begins, the film never gets there.
        dryMs = if (l.starved && l.place < begins) dryMs + since else 0
        if (dryMs >= DRY_MS) return Act.GiveUp(Why.Dry)
        return if (waitedMs >= LATE_MS) Act.GiveUp(Why.Late) else Act.Wait
    }

    companion object {
        /** Off, every change is made in the place of what plays (tests; on a device: `setprop debug.roxy.changeover no`). */
        @Volatile var allowed = true

        /** Between two looks, and how much later than that one may come. */
        const val LOOK_MS = 100L
        private const val LOOK_LATE_MS = 60L
        /** mpv is told this long before the film is there: it takes about that to let the old stream go. */
        private const val TOLD_MS = 20L

        /** How much of the new stream is here when the film goes over to it, and the least where nothing plays (mpv waits for a second of a stream it opens). */
        const val HELD_SEC = 2.5
        private const val LEAST_HELD_SEC = 1.2

        /** This far past a keyframe the new stream is still gone over to at once: what lies between is decoded first, with the picture standing. */
        private const val PASSED_SEC = 1.5

        /** With no end to the wait in sight (its keyframes are up to ten seconds apart, and one may be missed). */
        const val LATE_MS = 30_000L
        const val DRY_MS = 2_000L
        /** A film paused for longer is not worth a second connection. */
        const val STOOD_MS = 60_000L

        /** How far ahead of the viewer's place the new stream begins: the time one takes on a slow line, and a little. */
        const val LEAD_SEC = 8.0
        private const val LEAST_LEAD_SEC = 3.0
        /** The least of the old stream that must be here for the film to play on at all. */
        private const val LEAST_AHEAD_SEC = 1.5
        /** This close to the end nothing is changed over any more. */
        private const val LAST_SEC = 15.0

        /**
         * How far ahead of the place it is to begin, in seconds of the film; null: not this
         * way (the film would stand before it was there, or is nearly over).
         * [tookMs]: what the last stream took to open on this line (null: not known); at home
         * that is a third of a second, and nobody waits eight for a change that is there in
         * one. [ahead]: seconds of the old stream that are here (null: all of it, a file on this
         * device). [left]: seconds of the film after the place (null: not known).
         */
        fun lead(tookMs: Long?, ahead: Double?, left: Double?, speed: Double = 1.0): Double? {
            if (ahead != null && ahead < LEAST_AHEAD_SEC) return null
            val wanted = (if (tookMs == null) LEAD_SEC else (2.0 + 3.0 * tookMs / 1000).coerceIn(LEAST_LEAD_SEC, LEAD_SEC)) * maxOf(1.0, speed)
            // No further than the old one lasts, whatever the line does with two of them on it:
            // where the film stands then, the new one begins.
            val lead = if (ahead == null) wanted else minOf(wanted, ahead - 0.5)
            return lead.takeIf { left == null || left - it >= LAST_SEC }
        }

        /**
         * The same for a stream that is only tried ([AutoQuality]): far enough ahead to see how
         * fast it comes in, and with two seconds of the old one left when the film is there.
         */
        fun tryLead(ahead: Double?, left: Double?, speed: Double): Double? {
            val lead = minOf(AutoQuality.TRY_LEAD_SEC * maxOf(1.0, speed), (ahead ?: return null) - 2.0)
            return lead.takeIf { it >= LEAD_SEC / 2 && (left == null || left - it >= LAST_SEC) }
        }
    }
}
