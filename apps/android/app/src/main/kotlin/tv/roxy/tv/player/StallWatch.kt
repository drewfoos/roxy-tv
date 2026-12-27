package tv.roxy.tv.player

/**
 * What to do about a stream that stands buffering, looked at twice a second ([tick]); the
 * server is asked whether it is there ([Act.Ask]) and its answer handed back ([answered]).
 * Kept apart from the session so it can be tested on the JVM.
 *
 * - After [CHECK_TICKS] (8 s) of standing, the server is asked.
 * - It does not answer: the player says the connection is lost and asks again every
 *   [AWAY_TICKS] (2 s) while the picture stands; the moment it answers and nothing comes in,
 *   the stream is opened again ([Act.Reopen]). Before, nothing moved until FFmpeg's or the
 *   server's TCP timers did: a Wi-Fi that faded for 20 s without the address going sent
 *   nothing for 14.2 s after it was back, the server's resend timer doubling while it was
 *   away (six-area audit N3). A fresh connection goes through the moment the link is back.
 * - It answers and nothing has come in for the last 6 s: opened again now. It waited 45 s
 *   (a restarted server that dropped the conversion, a connection that died quietly).
 * - Bytes are coming in: nothing is opened again (a conversion slower than the picture would
 *   only be started again; a slow link is the quality's to step down, see SlowLink). After
 *   [RESTART_TICKS] (45 s) a stream that still brings nothing is opened again as before.
 */
internal class StallWatch {
    enum class Act { Nothing, Ask, Reopen }

    private var ticks = 0
    /** Ticks on end in which nothing came in (the read-ahead's end did not move). */
    private var quiet = 0
    /** The last answer said the server was away: asking again every [AWAY_TICKS]. */
    var away = false; private set
    /** An ask is out: no second one before its answer. */
    private var asking = false
    private var askedAt = 0

    /** The stream does not stand (playing, paused, reconnecting, a download): all of it starts again. */
    fun reset() {
        ticks = 0; quiet = 0; away = false; asking = false; askedAt = 0
    }

    /** A look while the stream stands buffering; [receiving]: something came in since the last look. */
    fun tick(receiving: Boolean): Act {
        ticks++
        quiet = if (receiving) 0 else quiet + 1
        if (asking) return Act.Nothing
        val due = when {
            away -> ticks - askedAt >= AWAY_TICKS
            ticks == CHECK_TICKS -> true
            ticks == RESTART_TICKS -> true
            else -> false
        }
        if (!due) return Act.Nothing
        asking = true
        askedAt = ticks
        return Act.Ask
    }

    /**
     * The server's answer to the last [Act.Ask] ([up]: it answers as Roxy); [stillStanding]:
     * the stream still stands now. [Act.Reopen] when it is to be opened again.
     */
    fun answered(up: Boolean, stillStanding: Boolean): Act {
        asking = false
        if (!stillStanding) return Act.Nothing
        if (!up) { away = true; return Act.Nothing }
        val wasAway = away
        away = false
        // Nothing came in while it stood: for the last 6 s (at the 8 s look), or for the last
        // second at least once the server was away and is back.
        val nothing = if (wasAway) quiet >= 2 else quiet >= QUIET_TICKS
        return if (nothing) { reset(); Act.Reopen } else Act.Nothing
    }

    companion object {
        /** Half-second looks before the server is first asked: 8 s. */
        const val CHECK_TICKS = 16
        /** Looks on end with nothing come in that make a stream with the server there a dead one: 6 s. */
        const val QUIET_TICKS = 12
        /**
         * What a look must find the app was sent for the stream to count as coming in: 16 KB in
         * half a second, a quarter of a megabit a second, where the lightest video needs six
         * times that. The app's own small questions (is the server there, a place saved) are
         * far under it.
         */
        const val RECEIVING_BYTES = 16_384L
        /** While the server is away, it is asked again every 2 s. */
        const val AWAY_TICKS = 4
        /** A stream that still brings nothing after 45 s is opened again however the first look went. */
        const val RESTART_TICKS = 90
    }
}
