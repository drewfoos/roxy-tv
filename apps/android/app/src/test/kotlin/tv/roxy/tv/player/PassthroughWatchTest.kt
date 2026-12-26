package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.player.PassthroughWatch.Now
import tv.roxy.tv.player.PassthroughWatch.Verdict

/** The passthrough watchdog's decisions (MpvPlayer only polls it and acts on the verdict). */
class PassthroughWatchTest {
    private fun watch(startPos: Double = 120.0) = PassthroughWatch("http://roxy/ep1", transcoded = false, startPos = startPos)

    private fun stuck(w: PassthroughWatch, polls: Int): Verdict {
        var v: Verdict = Verdict.Wait
        repeat(polls) { v = w.poll(Now(120.0)) }
        return v
    }

    /** What mpv says while a start has not ended and [readAhead] seconds of the file are read. */
    private fun starting(pos: Double = 0.0, readAhead: Double? = 8.0, readDone: Boolean = false) =
        Now(pos, starting = true, readAhead = readAhead, readDone = readDone)

    @Test fun aClockThatNeverMovesFailsAfterSixSecondsOfTrying() {
        val w = watch()
        assertEquals(Verdict.Wait, stuck(w, 3))
        assertEquals(Verdict.Failed(120.0), w.poll(Now(120.0)))
        assertEquals("one failure per watch", Verdict.Done, w.poll(Now(120.0)))
    }

    @Test fun pausedOrBufferingTimeDoesNotCount() {
        val w = watch()
        repeat(10) { assertEquals(Verdict.Wait, w.poll(Now(120.0, paused = true))) }
        repeat(10) { assertEquals(Verdict.Wait, w.poll(Now(120.0, buffering = true))) }
        // Nor while the start is open as well: the pause or the network holds the player.
        repeat(10) { assertEquals(Verdict.Wait, w.poll(starting(120.0).copy(paused = true))) }
        repeat(10) { assertEquals(Verdict.Wait, w.poll(starting(120.0).copy(buffering = true))) }
        assertEquals(Verdict.Wait, stuck(w, 3))
    }

    /** A resume that starts at the keyframe before its place, or a step back right after it: the clock runs, before the place asked for. */
    @Test fun aClockThatRunsBeforeThePlaceAskedForEndsTheWatch() {
        val w = watch()
        assertEquals("the start is over, at the keyframe", Verdict.Wait, w.poll(Now(112.0)))
        assertEquals("and it plays", Verdict.Done, w.poll(Now(113.5)))
    }

    @Test fun aClockThatStandsBeforeThePlaceAskedForFailsThere() {
        val w = watch()
        repeat(3) { assertEquals(Verdict.Wait, w.poll(Now(112.0))) }
        assertEquals(Verdict.Failed(112.0), w.poll(Now(112.0)))
    }

    @Test fun aRunningClockEndsTheWatch() {
        val w = watch()
        assertEquals(Verdict.Done, w.poll(Now(121.0)))
    }

    // An episode with a Dolby Digital track, 2026-12-07: the player library could not set up AC3
    // passthrough (no S/PDIF muxer in its FFmpeg). mpv showed the first picture, read the
    // file ahead and waited for sound: `seeking` stayed true for good. The watch held every
    // poll of a start, so it never failed, and the television showed a spinner until the
    // viewer gave up (the 45 s "stream stuck" reopen met the same thing each time).
    @Test fun aStartThatNeverEndsFails() {
        val w = watch(startPos = 0.0)
        repeat(5) { assertEquals("poll ${it + 1}", Verdict.Wait, w.poll(starting())) }
        assertEquals(Verdict.Failed(0.0), w.poll(starting()))
        assertEquals("one failure per watch", Verdict.Done, w.poll(starting()))
    }

    // A start has work of its own to do with the file read ahead (decoders, an exact seek,
    // the sound output), so it is given longer than a clock that stands still.
    @Test fun aStartIsGivenLongerThanAStandingClock() {
        assertTrue(PassthroughWatch.START_GIVE_UP_MS > PassthroughWatch.GIVE_UP_MS)
        val w = watch(startPos = 0.0)
        val polls = (PassthroughWatch.GIVE_UP_MS / PassthroughWatch.POLL_MS).toInt()
        repeat(polls) { assertEquals(Verdict.Wait, w.poll(starting())) }
        assertEquals("it started after all", Verdict.Done, w.poll(Now(0.9)))
    }

    // A start with nothing read ahead waits for the network: a slow link is no reason to
    // stop passing a codec through.
    @Test fun aStartThatWaitsForTheNetworkDoesNotCount() {
        val w = watch(startPos = 0.0)
        repeat(40) { assertEquals(Verdict.Wait, w.poll(starting(readAhead = 0.2))) }
        repeat(40) { assertEquals(Verdict.Wait, w.poll(starting(readAhead = null))) }
        // And what was read then is still counted from nothing.
        repeat(5) { assertEquals(Verdict.Wait, w.poll(starting())) }
        assertEquals(Verdict.Failed(0.0), w.poll(starting()))
    }

    // The last seconds of a file: less than a second is left to read, and the reader says
    // it is done. That is all there is, not the network.
    @Test fun aReaderThatIsDoneCountsAsRead() {
        val w = watch(startPos = 1440.0)
        repeat(5) { assertEquals(Verdict.Wait, w.poll(starting(1440.0, readAhead = 0.3, readDone = true))) }
        assertEquals(Verdict.Failed(1440.0), w.poll(starting(1440.0, readAhead = 0.3, readDone = true)))
    }

    // The two limits are counted apart: a start that took a while and a clock that then
    // stood still for a moment are not one failure.
    @Test fun theTwoLimitsAreCountedApart() {
        val w = watch(startPos = 0.0)
        repeat(5) { assertEquals(Verdict.Wait, w.poll(starting())) }
        repeat(3) { assertEquals(Verdict.Wait, w.poll(Now(0.0))) }
        assertEquals("the standing clock's own limit", Verdict.Failed(0.0), w.poll(Now(0.0)))
    }

    // The audit: the watch went on into the next episode (the old clock's 120 s, the new file
    // opening at 0 looked "stuck") and reopened the NEW file at the OLD file's position.
    @Test fun aNewFileCancelsTheWatch() {
        val w = watch()
        assertEquals(Verdict.Wait, stuck(w, 3))
        w.cancel() // loadPending for episode 2
        assertEquals(Verdict.Done, w.poll(Now(0.0)))
        assertEquals(Verdict.Done, w.poll(Now(0.0)))
    }

    @Test fun theReloadNamesTheFileTheWatchWasArmedFor() {
        val w = PassthroughWatch("http://roxy/ep1", transcoded = true, startPos = 300.0)
        assertEquals("http://roxy/ep1", w.url)
        assertEquals(true, w.transcoded)
    }
}
