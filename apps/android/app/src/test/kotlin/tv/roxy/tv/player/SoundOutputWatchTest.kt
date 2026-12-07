package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When the sound outputs are looked at again, and when the playing file is opened again
 * for an output that changed. A review, 2026-12-07: a paused player, a burst of changes
 * and a file that cannot be reopened just then all had to be right.
 */
class SoundOutputWatchTest {
    private val settle = SoundOutputWatch.SETTLE_MS

    @Test fun nothingReportedNothingToDo() {
        val w = SoundOutputWatch()
        assertEquals(false, w.lookDue(10_000))
        assertEquals(false, w.reloadNow(paused = false, canReload = true))
    }

    // A soundbar that wakes is removed, added, and lists its formats a moment later: one
    // look when it has been quiet, not one for each report (each would open the file again).
    @Test fun aBurstOfReportsIsLookedAtOnceWhenItIsQuiet() {
        val w = SoundOutputWatch()
        w.reported(1_000)
        assertEquals("too soon", false, w.lookDue(1_000 + settle - 1))
        w.reported(2_000)
        w.reported(2_400)
        assertEquals("the quiet is counted from the last report", false, w.lookDue(2_400 + settle - 1))
        assertEquals(true, w.lookDue(2_400 + settle))
        assertEquals("once", false, w.lookDue(2_400 + settle + 500))
        w.reported(9_000)
        assertEquals("a later change is another look", true, w.lookDue(9_000 + settle))
    }

    // A soundbar that goes to sleep under a paused film: opened again there and then, the
    // file would start to play by itself, on the television's speakers.
    @Test fun aPausedPlayerIsLeftPausedAndOpenedAgainWhenItPlays() {
        val w = SoundOutputWatch()
        w.changed()
        repeat(20) { assertEquals(false, w.reloadNow(paused = true, canReload = true)) }
        assertEquals(true, w.waiting)
        assertEquals("the viewer plays: now", true, w.reloadNow(paused = false, canReload = true))
        assertEquals("once", false, w.reloadNow(paused = false, canReload = true))
        assertEquals(false, w.waiting)
    }

    // The file is being opened, or its stream reconnected: the change waits for it and is not lost.
    @Test fun aFileThatCannotBeOpenedAgainJustNowIsOpenedAgainWhenItCan() {
        val w = SoundOutputWatch()
        w.changed()
        repeat(6) { assertEquals(false, w.reloadNow(paused = false, canReload = false)) }
        assertEquals(true, w.reloadNow(paused = false, canReload = true))
    }

    // Two changes before the file could be opened again are one reopening.
    @Test fun changesThatPileUpAreOneReopening() {
        val w = SoundOutputWatch()
        w.changed(); w.changed()
        assertEquals(true, w.reloadNow(paused = false, canReload = true))
        assertEquals(false, w.reloadNow(paused = false, canReload = true))
    }

    // An output that changed and changed back within the quiet time was never looked at as
    // changed: the look compares what the output takes with what the player was told.
    @Test fun aLookThatFindsNothingChangedOpensNothing() {
        val w = SoundOutputWatch()
        w.reported(0)
        assertEquals(true, w.lookDue(settle))
        // (the session calls changed() only when the player says its output is another)
        assertEquals(false, w.reloadNow(paused = false, canReload = true))
    }
}
