package tv.roxy.tv.music

/** Where the player was when songs began to fail: the song's place in the queue, the song, the place in it, and whether it was meant to play. */
data class Stalled(val index: Int, val id: String, val positionMs: Long, val playing: Boolean)

/** What the player does about a song it gave up on. */
sealed interface Step {
    /** The server is not answering: back to [at], paused, to go on from there when it answers again. */
    data class Wait(val at: Stalled) : Step

    /**
     * The network dropped the song and the server is there: this song once more, from where
     * it stood, [afterMs] from now. [say]: it did not help before, and the listener is told
     * what the music waits for.
     */
    data class TryAgain(val afterMs: Long, val say: Boolean) : Step

    /** This song cannot be played and the server is there: say so and play the next one. */
    data object NextSong : Step

    /** Stop on the song, to be started again by hand. */
    data object Stop : Step

    /**
     * The server is not answering and a song of the queue's that is on the phone follows: on
     * to it, at [index], and play on from there (the songs between are not on the phone). [say]:
     * the first time while the server is away, when the listener is told so (once).
     */
    data class SkipTo(val index: Int, val say: Boolean) : Step
}

/** What the listener is told while a song the line keeps dropping is tried again. */
const val NOTE_POOR_LINE = "Poor connection. Trying again…"

/**
 * How long is waited before each new try of a song the network dropped, the server being
 * there: five tries, the better part of a minute in all. The server answers a question on a
 * line that does not carry a song; tried once and passed over, one good song after another
 * was "could not be played", and the third stopped the music (music audit 2026-12-27, MA-2).
 */
val TRY_AGAIN_AFTER_MS = listOf(0L, 2_000L, 5_000L, 10_000L, 20_000L)

/** What the listener is told while the server is away. (This and what else is said here fits the two lines the bar has for it: BarNoteTest.) */
const val NOTE_SERVER_AWAY = "Server not answering. The music waits for it."

/** What the listener is told once the music no longer goes on by itself (see [RESUME_WITHIN_MS]). */
const val NOTE_SERVER_GONE = "Server not answering. Press Play to try again."

/**
 * The same with no network at all (offline audit 2026-12-20, OA-6): there is no server to
 * answer on a plane, and "the music waits for it" was not true there. What still
 * plays is said instead.
 */
const val NOTE_NO_NETWORK = "No network. Songs on this phone still play."

/** What the listener is told while the music waits for the server, with a network ([hasNetwork]) or none. */
fun noteServerAway(hasNetwork: Boolean): String = if (hasNetwork) NOTE_SERVER_AWAY else NOTE_NO_NETWORK

/** What the listener is told once the music no longer goes on by itself, with a network or none. */
fun noteServerGone(hasNetwork: Boolean): String = if (hasNetwork) NOTE_SERVER_GONE else NOTE_NO_NETWORK

/**
 * What the listener is told, once while the server is away, when the queue passes over the
 * songs that are not on the phone and plays the ones that are (offline audit 2026-12-20,
 * OM-1). It blames nobody: with or without a network, it is what the player does. Short,
 * for the bar's one line ("Skipping songs not on this phone" was cut there; "kept" is the
 * side's own word for a song on the phone).
 */
const val NOTE_SKIPPING = "Skipping songs not kept"

/** How long that is said: a little longer than a song passed over is, as it is said once for many. */
const val NOTE_SKIPPING_MS = 8_000L

/** Whether [note] is one that asks for Play, made untrue by the server's return (it is cleared then: RoxyApp). */
fun asksForPlay(note: String?): Boolean = note == NOTE_SERVER_GONE || note == NOTE_NO_NETWORK

/**
 * How long after the music stopped for a server that went away it still goes on by
 * itself when the server answers again: within Android's ten minutes in which a paused
 * player keeps its foreground service (Media3's). Later, the service has let go: on
 * Android 17 a play from the background is silenced, before it the music started out of
 * nowhere hours later when the app next ran, and Android's own word is to go on then only
 * when the listener asks (six-area audit L5). The player waits for a press of Play.
 */
const val RESUME_WITHIN_MS = 9 * 60_000L

/**
 * Whether [note] is one about the server that the music playing again makes untrue: both
 * of them. "The server did not answer for a while. Press Play…" stood on the bar in place of
 * the artist after Play was pressed and the music played again, song after song (error audit
 * 2026-12-20, PM-3; the six-area L5 fix cleared only the other one).
 */
fun serverNote(note: String?): Boolean = note == NOTE_POOR_LINE || note == NOTE_SERVER_AWAY || note == NOTE_SERVER_GONE || note == NOTE_NO_NETWORK

/** What the listener is told of a song that was passed over, and for how long. (What happened first: a long title is cut on the bar, not that.) */
fun noteCouldNotPlay(title: String?): String = if (title.isNullOrBlank()) "That song could not be played." else "Could not play \"$title\"."
const val NOTE_SHOWN_MS = 6_000L

/**
 * What to do when the player gives up on a song: the web player's rule (`onError` in
 * apps/web/src/music/player.ts).
 *
 * The song, or the server? A server that is not answering (it is being restarted, the
 * phone has left the house) fails this song and every one after it: tried a few times and
 * then passed over, the player ran through the queue and stopped somewhere down it, at a
 * song's start. So the server is asked first. If it does not answer, nothing is passed
 * over: the player goes back to where it was when the failing began, and plays on from
 * there by itself when the server answers again (if it was playing).
 *
 * If the server is there, it is the song (its file is gone, nothing can read it): the next
 * one is played instead. [most] songs failing one after another stops the player where it
 * is instead of racing through the whole queue; Play then tries that song again.
 *
 * One thing is the phone's own. A phone changes network under a song (out of the door, off
 * the Wi-Fi), or is on a line that drops everything longer than a word: the player then
 * gives up on a song that is fine, while the server answers when it is asked. Such a song is
 * tried again from where it stood, at once and then after longer and longer waits
 * ([TRY_AGAIN_AFTER_MS]), before it is taken for one that cannot be played.
 *
 * And one more, for songs kept on the phone (offline audit 2026-12-20, OM-1): with the
 * server away, a queue that holds songs kept on the phone after the one that failed goes on
 * to the next of them, instead of waiting at the first song that is not here. A queue started
 * before a flight (an album, the liked songs, a playlist kept in part) then plays what is on
 * the phone for the whole flight; it stopped about ten minutes in, where the read-ahead ran
 * out. The queue itself stays as it is: when the server is back, nothing in it moves and the
 * songs not kept play again when they come round. It is said once while the server is away.
 */
class Recovery(private val most: Int = 3, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var failures = 0
    private var stalled: Stalled? = null
    private var resumeWhenBack = false

    /** When the player stopped to wait for the server (null: it is not waiting). */
    private var waitingSince: Long? = null

    /** The song that is tried again, and how often it was. */
    private var tried: String? = null
    private var tries = 0

    /** The places passed on to since a song last sounded: a kept song that fails too is not gone round to again and again. */
    private val skippedTo = HashSet<Int>()

    /** Whether the listener was told, while the server is away, that the songs not on the phone are passed over. */
    private var saidSkipping = false

    /** A song sounded: whatever went wrong before is over. */
    fun played() {
        failures = 0
        stalled = null
        resumeWhenBack = false
        tried = null
        waitingSince = null
        skippedTo.clear()
    }

    /** The server answers again: the next time it is away, the songs passed over are said again. */
    fun serverHere() {
        saidSkipping = false
    }

    /**
     * The player gave up on the song [id] at [index] of the queue, [positionMs] into it.
     * [playing]: it was meant to play. [serverThere]: the server answered when asked just
     * now. [hasOther]: another song follows (not this same one again). [network]: it was
     * the connection that failed, not an answer of the server's or the song's own data.
     * [nextKept]: the place of the next song of the queue that is on the phone ([nextKeptIndex]),
     * null when none follows.
     */
    fun gaveUp(index: Int, id: String, positionMs: Long, playing: Boolean, serverThere: Boolean, hasOther: Boolean, network: Boolean = false, nextKept: Int? = null): Step {
        if (serverThere) saidSkipping = false
        // Paused only because it waits for the server: another song gone to meanwhile (Next) that fails as the server comes
        // back is still music that is to go on (it was "could not be played", and stopped).
        val meant = playing || resumeWhenBack && waits()
        // Away, with a song on the phone further on: on to it, if the music was meant to play (a paused player waits, and
        // goes on to it when Play is pressed). Not where it went already with nothing sounding since (a kept copy that fails too).
        if (!serverThere && meant && nextKept != null && nextKept != index && skippedTo.add(nextKept)) {
            failures = 0
            stalled = null
            resumeWhenBack = false
            waitingSince = null
            val say = !saidSkipping
            saidSkipping = true
            return Step.SkipTo(nextKept, say)
        }
        // Where the failing began: the first of a run of failures, not the song it has got to since.
        val at = stalled?.takeIf { failures > 0 } ?: Stalled(index, id, positionMs, playing).also { stalled = it }
        if (!serverThere) {
            resumeWhenBack = resumeWhenBack || at.playing
            failures = 0
            if (waitingSince == null) waitingSince = now()
            return Step.Wait(at)
        }
        if (network && meant) {
            if (tried != id) tries = 0
            tried = id
            if (tries < TRY_AGAIN_AFTER_MS.size) return Step.TryAgain(TRY_AGAIN_AFTER_MS[tries], say = tries > 0).also { tries++ }
        }
        // Not the network's doing, or it was tried enough: were it to come round again, it is tried anew.
        tried = null
        failures++
        return if (meant && hasOther && failures < most) Step.NextSong else Step.Stop
    }

    /**
     * Whether the server is still to be waited for: for [RESUME_WITHIN_MS] from when the player
     * stopped for it. Past that, the music no longer goes on by itself, and nothing more is
     * asked of the server for it.
     */
    fun stillWaiting(): Boolean {
        if (waits()) return true
        resumeWhenBack = false
        return false
    }

    private fun waits(): Boolean = waitingSince?.let { now() - it < RESUME_WITHIN_MS } == true

    /**
     * The music does not go on by itself any more: a video was opened while the server is
     * waited for (it waits for Play, as after any video), or Pause was pressed.
     */
    fun giveWay() {
        resumeWhenBack = false
        waitingSince = null
    }

    /** The server answers again: where to play on from, if the player was playing when it went away and that was not too long ago (asked once). */
    fun serverBack(): Stalled? {
        val since = waitingSince
        waitingSince = null
        if (!resumeWhenBack || since == null || now() - since >= RESUME_WITHIN_MS) {
            resumeWhenBack = false
            return null
        }
        resumeWhenBack = false
        return stalled
    }
}

/**
 * Whether a song that is waited for has stopped coming: a server that hangs, a line that
 * drops everything without closing anything. The player itself waits for its connection's
 * own limit, half a minute each time and four times over, and says "loading" all the while
 * (music audit 2026-12-27, MA-3; the web's player looks into it after the same time: STALL_MS
 * in apps/web/src/music/player.ts). A song that does come, however slowly, is not taken for
 * one: what counts is that nothing more of it arrived.
 */
class SongStall(private val now: () -> Long) {
    private var was: Pair<String, Long>? = null
    private var since = 0L

    /** Asked every second of a song that is meant to play. [waiting]: it is and does not sound. [bufferedMs]: how far it has come. True: look into it (said once, and watched anew from then). */
    fun look(waiting: Boolean, id: String?, bufferedMs: Long): Boolean {
        val at = if (waiting && id != null) id to bufferedMs else null
        if (at == null || at != was) {
            was = at
            since = now()
            return false
        }
        if (now() - since < SONG_STALL_MS) return false
        was = null
        return true
    }
}

/** How long nothing more of a song may arrive while it is waited for. */
const val SONG_STALL_MS = 15_000L

/**
 * The place of the first song after [from] in a queue of [count] songs that is on the
 * phone ([kept]), in the queue's order (which is the order it plays: shuffle is the queue's),
 * going round to its start when the queue repeats ([round]); null when none is. The song at
 * [from] itself is never it.
 */
fun nextKeptIndex(count: Int, from: Int, round: Boolean, kept: (Int) -> Boolean): Int? {
    var i = from
    repeat((count - 1).coerceAtLeast(0)) {
        i++
        if (i >= count) {
            if (!round) return null
            i = 0
        }
        if (i != from && kept(i)) return i
    }
    return null
}
