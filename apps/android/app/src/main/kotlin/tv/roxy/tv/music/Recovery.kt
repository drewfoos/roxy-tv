package tv.roxy.tv.music

/** What the player does about a song it gave up on. */
enum class Step { TryAgain, NextSong, Stop }

/**
 * What to do when the player gives up on a song. A song the network dropped is tried again
 * where it stood, [triesASong] times; after that, and at once for a song that cannot be
 * played at all (gone from the server, a file nothing can read), the next song is played
 * instead. [songsInARow] songs failing one after another is not the songs: it is the
 * server or the network, and going through the whole queue would only mark every song
 * as tried. The player then stops where it is, to be started again by hand.
 */
class Recovery(private val triesASong: Int = 3, private val songsInARow: Int = 4) {
    private var tries = 0
    private var failed = 0

    /** A song sounded: whatever went wrong before is over. */
    fun played() {
        tries = 0
        failed = 0
    }

    fun gaveUp(network: Boolean, hasNext: Boolean): Step {
        if (network && tries < triesASong) {
            tries++
            return Step.TryAgain
        }
        tries = 0
        failed++
        return if (hasNext && failed < songsInARow) Step.NextSong else Step.Stop
    }
}
