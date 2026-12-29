package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MediaSegment
import java.io.File

/**
 * Kodi audit L7 (player 7): auto-skip looked twice a second, so up to half a second of an
 * opening showed before the jump. Now the skip is made as the playhead reaches it (a
 * picture's time before, as the picture is shown ahead of the clock: Kodi, 2026), by a
 * timer set from the position and the speed.
 */
class AutoSkipTimingTest {
    private val intro = MediaSegment("intro", 90_000, 180_000)
    private val none: (MediaSegment) -> Boolean = { false }

    @Test fun aStartSoonerThanTheNextLookGetsATimer() {
        assertEquals(260L, AutoSkip.msUntilNext(89.7, 1.0, false, listOf(intro), none))
        assertEquals("at twice the speed, half the wait", 130L, AutoSkip.msUntilNext(89.7, 2.0, false, listOf(intro), none))
        assertNull("the next look catches it", AutoSkip.msUntilNext(85.0, 1.0, false, listOf(intro), none))
        assertNull("paused", AutoSkip.msUntilNext(89.7, 1.0, true, listOf(intro), none))
        assertNull("skipped already", AutoSkip.msUntilNext(89.7, 1.0, false, listOf(intro)) { true })
        assertNull("inside it", AutoSkip.msUntilNext(95.0, 1.0, false, listOf(intro), none))
    }

    @Test fun theSkipIsDueAPicturesTimeBeforeTheStart() {
        assertEquals(intro, AutoSkip.due(89.97, listOf(intro), none))
        assertNull(AutoSkip.due(89.8, listOf(intro), none))
        assertEquals(intro, AutoSkip.due(120.0, listOf(intro), none))
        assertNull("its last second is not skipped", AutoSkip.due(179.5, listOf(intro), none))
        assertNull(AutoSkip.due(90.0, listOf(intro)) { true })
    }

    @Test fun theSessionSkipsByIt() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("val seg = AutoSkip.due(position.positionSec, ui.segments, done)" in session)
        assertTrue("AutoSkip.msUntilNext(position.positionSec, ui.speed, ui.paused, ui.segments, done)?.let { main.postDelayed(skipAtStart, it) }" in session)
        assertTrue("set again at every look", "main.removeCallbacks(skipAtStart)\n        if (autoSkip && !player.isPaused()) {" in session)
    }
}
