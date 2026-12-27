package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the player does about a song it gave up on: the web player's rule (the "server
 * away" and "could not be played" cases of apps/web/src/music/player.test.ts).
 */
class RecoveryTest {
    private fun Recovery.fails(index: Int, at: Long = 0, playing: Boolean = true, serverThere: Boolean = true, hasOther: Boolean = true, network: Boolean = false, nextKept: Int? = null) =
        gaveUp(index, "t$index", at, playing, serverThere, hasOther, network, nextKept)

    @Test fun aSongThatCannotBePlayedIsPassedOverWhenTheServerIsThere() {
        assertEquals("gone from the server, or a file nothing can read", Step.NextSong, Recovery().fails(0))
        assertEquals("the last of the queue: nothing to pass on to", Step.Stop, Recovery().fails(0, hasOther = false))
        assertEquals("a paused player does not start the next song by itself", Step.Stop, Recovery().fails(0, playing = false))
    }

    @Test fun theThirdSongFailingInARowStopsThePlayer() {
        val r = Recovery()
        assertEquals("one bad file is skipped; a run of them is not raced through", listOf(Step.NextSong, Step.NextSong, Step.Stop), (0..2).map { r.fails(it) })
    }

    @Test fun aSongThatSoundedPutsWhatWentWrongBehind() {
        val r = Recovery()
        r.fails(0)
        r.fails(1)
        r.played()
        assertEquals(listOf(Step.NextSong, Step.NextSong, Step.Stop), (5..7).map { r.fails(it) })
    }

    @Test fun withTheServerAwayNothingIsPassedOverAndThePlayerWaitsWhereItWas() {
        val r = Recovery()
        assertEquals(Step.Wait(Stalled(4, "t4", 61_000, playing = true)), r.fails(4, at = 61_000, serverThere = false))
        assertEquals("it plays on from there when the server answers", Stalled(4, "t4", 61_000, playing = true), r.serverBack())
        assertNull("once", r.serverBack())
    }

    @Test fun theWaitIsOnTheSongWhereTheFailingBeganNotTheOneItHadGotTo() {
        val r = Recovery()
        // The server went while a song was fetched: one song was passed over before it was known.
        assertEquals(Step.NextSong, r.fails(4, at = 61_000))
        assertEquals("the player ran on and stopped down the queue, at a song's start", Step.Wait(Stalled(4, "t4", 61_000, playing = true)), r.fails(5, serverThere = false))
        // Back, and away again later, at another song: that one's own place.
        r.serverBack()
        r.played()
        assertEquals(Step.Wait(Stalled(9, "t9", 5_000, playing = true)), r.fails(9, at = 5_000, serverThere = false))
    }

    @Test fun whileTheServerIsAwayTheFailuresAreNotTheSongs() {
        val r = Recovery()
        // Play pressed again and again with the server away: it waits each time, and never "the third in a row stops".
        repeat(5) { assertEquals(Step.Wait(Stalled(2, "t2", 30_000, playing = true)), r.fails(2, at = 30_000, serverThere = false)) }
        assertEquals("and a song that fails once the server is back is the first of its run", Step.NextSong, r.fails(2, at = 30_000))
        // Two songs were passed over before the server was known to be away: they were not bad songs either.
        val late = Recovery()
        late.fails(0)
        late.fails(1)
        late.fails(2, serverThere = false)
        assertEquals("back, the next song to fail is the first of a run, not the third", Step.NextSong, late.fails(0))
    }

    @Test fun aPlayerThatWasPausedDoesNotStartByItselfWhenTheServerIsBack() {
        val r = Recovery()
        assertEquals(Step.Wait(Stalled(1, "t1", 0, playing = false)), r.fails(1, playing = false, serverThere = false))
        assertNull(r.serverBack())
        // Play pressed while it is away: now it is meant to play, and goes on when the server is back.
        r.fails(1, playing = true, serverThere = false)
        assertEquals(1, r.serverBack()?.index)
    }

    // Music audit 2026-12-27, MA-2: on a line that answered a question and carried no song, one good song after another was
    // tried once and passed over as one that "could not be played", and the third stopped the music.
    @Test fun aSongTheNetworkDroppedIsTriedAgainAfterLongerAndLongerWaitsBeforeItIsPassedOver() {
        val r = Recovery()
        // At once first (the phone left the Wi-Fi under the song; the server answers on the new network), and nothing is said of that.
        assertEquals(Step.TryAgain(0, say = false), r.fails(3, at = 40_000, network = true))
        assertEquals("then after a while each time, and said", TRY_AGAIN_AFTER_MS.drop(1).map { Step.TryAgain(it, say = true) }, TRY_AGAIN_AFTER_MS.drop(1).map { r.fails(3, at = 40_000, network = true) })
        assertEquals("in the end it is the song", Step.NextSong, r.fails(3, at = 40_000, network = true))
        assertEquals("and the next song has tries of its own", Step.TryAgain(0, say = false), r.fails(4, network = true))
        r.fails(4, network = true)
        r.played()
        assertEquals("as has a song that sounded since", Step.TryAgain(0, say = false), r.fails(4, at = 90_000, network = true))
        assertEquals("the waits add up to the better part of a minute", true, TRY_AGAIN_AFTER_MS.sum() in 30_000..60_000)
    }

    /** The queue changed around the song (one before it was taken out): it is still that song, and its tries go on. */
    @Test fun aSongTriedAgainIsKnownByItsNameNotItsPlace() {
        val r = Recovery()
        r.gaveUp(3, "a", 0, playing = true, serverThere = true, hasOther = true, network = true)
        assertEquals(Step.TryAgain(TRY_AGAIN_AFTER_MS[1], say = true), r.gaveUp(2, "a", 0, playing = true, serverThere = true, hasOther = true, network = true))
    }

    @Test fun onlyTheNetworksDoingIsTriedAgainAndNotForAPausedPlayer() {
        assertEquals("the server said no, or nothing can read the file", Step.NextSong, Recovery().fails(0, network = false))
        assertEquals(Step.Stop, Recovery().fails(0, playing = false, network = true))
        assertEquals("with the server away it waits, whatever failed", Step.Wait(Stalled(0, "t0", 0, playing = true)), Recovery().fails(0, serverThere = false, network = true))
    }

    @Test fun triesThatDidNotHelpCountTheSongOnce() {
        val r = Recovery()
        val passed = (0..2).map { song -> repeat(TRY_AGAIN_AFTER_MS.size) { r.fails(song, network = true) }; r.fails(song, network = true) }
        assertEquals(listOf(Step.NextSong, Step.NextSong, Step.Stop), passed)
        assertEquals("Play pressed on the song it stopped at: tried anew", Step.TryAgain(0, say = false), r.fails(2, network = true))
    }

    // MA-4: the music waits for the server, to go on when it is back; Next is pressed on the lock screen meanwhile. The song
    // gone to was fetched by a player that stood paused, failed as the server came back, and that was the end of the music.
    @Test fun anotherSongGoneToWhileItWaitsStillGoesOnWhenTheServerIsBack() {
        var clock = 0L
        val r = Recovery(now = { clock })
        r.fails(1, serverThere = false)
        clock += 60_000
        assertEquals(Step.TryAgain(0, say = false), r.fails(2, playing = false, network = true))
        assertEquals("one that cannot be played is passed over", Step.NextSong, r.fails(2, playing = false))
        // Paused by hand while the server is asked once more: that is a pause.
        val paused = Recovery(now = { clock })
        paused.fails(1, serverThere = false)
        paused.giveWay()
        assertEquals(Step.Wait(Stalled(1, "t1", 0, playing = false)), paused.fails(1, playing = false, serverThere = false))
        assertNull(paused.serverBack())
        // And after the nine minutes nothing starts by itself this way either.
        val late = Recovery(now = { clock })
        late.fails(1, serverThere = false)
        clock += RESUME_WITHIN_MS
        assertEquals(Step.Stop, late.fails(2, playing = false, network = true))
    }

    // MA-3: a server that hangs, or a line that drops everything, left the page "loading" for two minutes with no word.
    @Test fun aSongThatStopsComingIsSeenAfterAWhile() {
        var clock = 0L
        val s = SongStall(now = { clock })
        fun second(buffered: Long, waiting: Boolean = true, id: String = "a"): Boolean { clock += 1_000; return s.look(waiting, id, buffered) }
        assertEquals("it plays", false, (1..60).any { second(10_000, waiting = false) })
        assertEquals("it comes, slowly", false, (1..60).any { second(10_000L + it / 10 * 100) })
        val seen = (1..40).map { second(20_000) }
        assertEquals("nothing more of it for fifteen seconds: once, and again only after as long", listOf(15, 31), seen.indices.filter { seen[it] })
        repeat(10) { second(20_000) }
        assertEquals("another song starts a watch of its own", false, (1..14).any { second(0, id = "b") } || second(0, waiting = false) || (1..14).any { second(0, id = "b") })
    }

    @Test fun whatIsTheNetworksDoingAndWhatIsTheSongs() {
        assertEquals(true, MusicService.networkFault(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(true, MusicService.networkFault(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals("the server answered that it will not send it", false, MusicService.networkFault(androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals("a file nothing can read", false, MusicService.networkFault(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    @Test fun theListenerIsToldWhichSongWasPassedOver() {
        assertEquals("Could not play \"Blue Hour\".", noteCouldNotPlay("Blue Hour"))
        assertEquals("That song could not be played.", noteCouldNotPlay(null))
        assertEquals("That song could not be played.", noteCouldNotPlay(" "))
    }

    // Six-area audit L5: the music went on by itself whenever the server answered again, however long later: past
    // Android's ten minutes for a paused player's service, from the background (silenced on Android 17) or hours later.
    @Test fun theMusicGoesOnByItselfOnlyIfTheServerIsBackWithinMinutes() {
        var clock = 0L
        val r = Recovery(now = { clock })
        r.fails(4, at = 61_000, serverThere = false)
        clock += 5 * 60_000
        assertEquals("waited for, five minutes on", true, r.stillWaiting())
        assertEquals(Stalled(4, "t4", 61_000, playing = true), r.serverBack())

        // Back a little past the window, between two looks: it does not go on by itself.
        val past = Recovery(now = { clock })
        past.fails(3, serverThere = false)
        clock += RESUME_WITHIN_MS - 1_000
        assertEquals(true, past.stillWaiting())
        clock += 20_000
        assertNull("back after the window", past.serverBack())

        val late = Recovery(now = { clock })
        late.fails(2, serverThere = false)
        clock += RESUME_WITHIN_MS
        assertEquals("no longer waited for", false, late.stillWaiting())
        assertNull("and when it answers after all, nothing starts by itself", late.serverBack())
        // Play pressed by hand later: what went wrong is behind it.
        late.played()
        assertEquals(false, late.stillWaiting())
    }

    @Test fun aWaitThatBeganBeforeIsCountedFromItsStart() {
        var clock = 0L
        val r = Recovery(now = { clock })
        r.fails(1, serverThere = false)
        clock += 8 * 60_000
        r.fails(1, serverThere = false) // the player gave up again meanwhile
        clock += 2 * 60_000
        assertEquals("ten minutes from when the music stopped", false, r.stillWaiting())
    }

    // Offline audit 2026-12-20, OM-1: a queue started before a flight stopped at the first song that was not on the phone,
    // about ten minutes in (where the read-ahead ran out), and waited for a server there was no reaching, with songs kept
    // on the phone after it in the same queue.
    @Test fun awayTheMusicGoesOnToTheNextSongOnThePhone() {
        val r = Recovery()
        assertEquals("on to it, and said", Step.SkipTo(5, say = true), r.fails(2, at = 30_000, serverThere = false, nextKept = 5))
        r.played()
        assertEquals("said once while the server is away, not at every song passed over", Step.SkipTo(9, say = false), r.fails(6, serverThere = false, nextKept = 9))
        r.played()
        r.serverHere()
        assertEquals("away again later: said again", Step.SkipTo(3, say = true), r.fails(1, serverThere = false, nextKept = 3))
    }

    @Test fun withNothingOnThePhoneFurtherOnItWaitsAsBefore() {
        assertEquals(Step.Wait(Stalled(2, "t2", 30_000, playing = true)), Recovery().fails(2, at = 30_000, serverThere = false, nextKept = null))
        assertEquals("a paused player is not moved on by itself", Step.Wait(Stalled(2, "t2", 0, playing = false)), Recovery().fails(2, playing = false, serverThere = false, nextKept = 5))
        assertEquals("with the server there it is the song: the next one plays, kept or not", Step.NextSong, Recovery().fails(2, nextKept = 5))
    }

    @Test fun nothingJumpsWhenTheServerIsBackAfterSongsWerePassedOver() {
        val r = Recovery()
        r.fails(2, serverThere = false, nextKept = 5)
        assertNull("the player is not taken back to the song that was not on the phone", r.serverBack())
        assertEquals(false, r.stillWaiting())
        // And a song that failed with the server away, before the passing over, is not where it goes back to either.
        val after = Recovery()
        after.fails(1, serverThere = false, nextKept = null)
        after.fails(1, serverThere = false, nextKept = 4)
        assertNull(after.serverBack())
    }

    @Test fun aKeptCopyThatFailsTooIsNotGoneRoundToForEver() {
        val r = Recovery()
        // Songs 3 and 5 are on the phone and neither can be read: round the queue once, then wait.
        assertEquals(Step.SkipTo(3, say = true), r.fails(1, serverThere = false, nextKept = 3))
        assertEquals(Step.SkipTo(5, say = false), r.fails(3, serverThere = false, nextKept = 5))
        assertEquals(Step.Wait(Stalled(5, "t5", 0, playing = true)), r.fails(5, serverThere = false, nextKept = 3))
    }

    @Test fun theNextSongOnThePhoneIsFoundInTheQueuesOrder() {
        val kept = setOf(1, 4, 6)
        assertEquals(4, nextKeptIndex(8, 2, round = false) { it in kept })
        assertEquals("not the song that failed itself", 6, nextKeptIndex(8, 4, round = false) { it in kept })
        assertNull("at the queue's end with no repeat: none", nextKeptIndex(8, 6, round = false) { it in kept })
        assertEquals("round to the start when the queue repeats", 1, nextKeptIndex(8, 6, round = true) { it in kept })
        assertNull("the only one kept is the one that failed", nextKeptIndex(8, 4, round = true) { it == 4 })
        assertNull(nextKeptIndex(1, 0, round = true) { true })
        assertNull(nextKeptIndex(0, 0, round = true) { true })
    }

    @Test fun theNotesWithNoNetworkDoNotBlameTheServer() {
        assertEquals(NOTE_SERVER_AWAY, noteServerAway(hasNetwork = true))
        assertEquals(NOTE_SERVER_GONE, noteServerGone(hasNetwork = true))
        for (n in listOf(noteServerAway(false), noteServerGone(false), NOTE_SKIPPING)) {
            assertEquals(n, false, "server" in n.lowercase())
            assertEquals(n, false, "when it is back" in n)
        }
    }

    // The player's service goes by that rule: it asks for the next song on the phone with the server away, and goes to it.
    @Test fun theServiceGoesOnToTheNextSongOnThePhone() {
        val service = java.io.File("src/main/kotlin/tv/roxy/tv/music/MusicService.kt").readText()
        val at = service.indexOf("override fun onPlayerError(")
        val body = service.substring(at, service.indexOf("// The music's notification wears", at))
        assertEquals(body, true, "nextKeptIndex(player.mediaItemCount, index, round = player.repeatMode == Player.REPEAT_MODE_ALL) { app.keptSongs.file(player.getMediaItemAt(it).mediaId) != null }" in body)
        assertEquals(true, "nextKept = nextKept)" in body)
        assertEquals("on to it from its start, still meant to play", true, Regex("""is Step\.SkipTo -> \{[^}]*player\.seekTo\(step\.index, 0\)\s*goOn\(\)""").containsMatchIn(body))
        assertEquals("said once, for its own time", true, "if (step.say) say(NOTE_SKIPPING, NOTE_SKIPPING_MS)" in body)
        assertEquals("with no network, its own words", true, "say(noteServerAway(hasNetwork))" in body)
    }
}
