package tv.roxy.tv.music

/** Where the player was when songs began to fail: the song's place in the queue, the song, the place in it, and whether it was meant to play. */
data class Stalled(val index: Int, val id: String, val positionMs: Long, val playing: Boolean)

/** What the player does about a song it gave up on. */
sealed interface Step {
    /** The server is not answering: back to [at], paused, to go on from there when it answers again. */
    data class Wait(val at: Stalled) : Step

    /** The network dropped the song and the server is there: this song once more, from where it stood. */
    data object TryAgain : Step

    /** This song cannot be played and the server is there: say so and play the next one. */
    data object NextSong : Step

    /** Stop on the song, to be started again by hand. */
    data object Stop : Step
}

/** What the listener is told while the server is away. */
const val NOTE_SERVER_AWAY = "The server is not answering. The music goes on when it is back."

/** What the listener is told once the music no longer goes on by itself (see [RESUME_WITHIN_MS]). */
const val NOTE_SERVER_GONE = "The server did not answer for a while. Press Play when it is back."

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
fun serverNote(note: String?): Boolean = note == NOTE_SERVER_AWAY || note == NOTE_SERVER_GONE

/** What the listener is told of a song that was passed over, and for how long. */
fun noteCouldNotPlay(title: String?): String = if (title.isNullOrBlank()) "That song could not be played." else "\"$title\" could not be played."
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
 * the Wi-Fi): the player then gives up on a song that is fine, and the server answers a
 * moment later on the new network. Such a song is tried once more from where it stood
 * before it is taken for one that cannot be played.
 */
class Recovery(private val most: Int = 3, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var failures = 0
    private var stalled: Stalled? = null
    private var resumeWhenBack = false

    /** When the player stopped to wait for the server (null: it is not waiting). */
    private var waitingSince: Long? = null

    /** The song that was tried once more already (its place in the queue and its id). */
    private var retried: Pair<Int, String>? = null

    /** A song sounded: whatever went wrong before is over. */
    fun played() {
        failures = 0
        stalled = null
        resumeWhenBack = false
        retried = null
        waitingSince = null
    }

    /**
     * The player gave up on the song [id] at [index] of the queue, [positionMs] into it.
     * [playing]: it was meant to play. [serverThere]: the server answered when asked just
     * now. [hasOther]: another song follows (not this same one again). [network]: it was
     * the connection that failed, not an answer of the server's or the song's own data.
     */
    fun gaveUp(index: Int, id: String, positionMs: Long, playing: Boolean, serverThere: Boolean, hasOther: Boolean, network: Boolean = false): Step {
        // Where the failing began: the first of a run of failures, not the song it has got to since.
        val at = stalled?.takeIf { failures > 0 } ?: Stalled(index, id, positionMs, playing).also { stalled = it }
        if (!serverThere) {
            resumeWhenBack = resumeWhenBack || at.playing
            failures = 0
            if (waitingSince == null) waitingSince = now()
            return Step.Wait(at)
        }
        if (network && playing && retried != index to id) {
            retried = index to id
            return Step.TryAgain
        }
        failures++
        return if (playing && hasOther && failures < most) Step.NextSong else Step.Stop
    }

    /**
     * Whether the server is still to be waited for: for [RESUME_WITHIN_MS] from when the player
     * stopped for it. Past that, the music no longer goes on by itself, and nothing more is
     * asked of the server for it.
     */
    fun stillWaiting(): Boolean {
        val since = waitingSince ?: return false
        if (now() - since < RESUME_WITHIN_MS) return true
        resumeWhenBack = false
        return false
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
