package tv.roxy.tv.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * The file that plays goes while it plays (audit of 2026-12-27): deleted from the phone,
 * deleted from the server, or another one put in its place there. What is open plays on; the
 * trouble came with whatever asks for the file again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class FileGoneTest {
    private var world: PlayerWorld? = null
    @After fun over() { world?.close() }
    private fun playing(onPhone: Set<Int> = emptySet(), start: Int = 100, quality: String = "original") =
        PlayerWorld(quality, start = start, onPhone = onPhone, fullscreen = true, settings = { it.copy(autoplay = true, nextCard = false) }).also { world = it }.shown().plays()

    private val PlayerWorld.now get() = session.itemId
    private fun PlayerWorld.shows(at: Double, why: String = "") = assertEquals(why, at, shown, 1.2)
    private fun PlayerWorld.local() = lastAsked.startsWith("/")
    private fun PlayerWorld.watched(n: Int) = server.seen.any { it.path == "/v1/me/played/i$n" }

    /** The file is asked for again, and the server says it has none: as often as it is asked. */
    private fun PlayerWorld.refusedWhileLooking(ms: Long) = idle(ms, step = 250) { if (mpv.opening && "/s1?" in lastAsked + "?") mpv.refused(404) }

    /** To [t], past what is held: the answer to that is some moments away, and is a refusal. */
    private fun PlayerWorld.jumpsAndIsRefused(t: Double) {
        mpv.quickSeeks = false
        session.actions.seekTo(t); quiet(); idle(600)
        mpv.seekRefused(); quiet()
        mpv.quickSeeks = true
    }

    // ---- on the server ----

    /** (Each look is an answer of the server's, which takes real time beside the clock of the test.) */
    private fun PlayerWorld.untilItGivesUp() { var n = 0; while (session.refused == null && n++ < 30) { idle(1_000, step = 250); quiet() } }

    @Test fun aJumpInAFileThatIsGoneIsNotTheEnd() {
        val w = playing()
        w.goesFromTheServer(1)
        w.plays(2.0)
        assertFalse("what is held plays on", w.pausedNow)
        w.jumpsAndIsRefused(700.0)
        w.refusedWhileLooking(90_000)
        assertEquals("the episode after it was played", "i1", w.now)
        assertFalse("marked watched", w.watched(1))
        assertEquals("file_gone", w.session.refused?.code)
        assertEquals("it stands where it was sent", 700.0, w.session.positionMs() / 1000.0, 1.2)
        assertFalse("a spinner under the words", w.session.ui.buffering)
    }

    @Test fun norWhenMpvTakesTheRefusalForTheFile() {
        val w = playing()
        w.goesFromTheServer(1)
        w.mpv.refusalIsTheFile = true
        w.jumpsAndIsRefused(700.0)
        w.refusedWhileLooking(3_000)
        w.untilItGivesUp()
        assertEquals("the episode after it was played", "i1", w.now)
        assertFalse("marked watched", w.watched(1))
        assertEquals("file_gone", w.session.refused?.code)
        assertEquals("it stands where it was sent", 700.0, w.session.positionMs() / 1000.0, 1.2)
    }

    @Test fun aJumpWhileTheServerIsAwayGoesOnThere() {
        val w = playing()
        w.away = true; w.mpv.seeksFail = true
        w.jumpsAndIsRefused(700.0)
        w.idle(3_000, step = 250) { if (w.mpv.opening) w.mpv.refused() }
        assertEquals("i1", w.now)
        w.away = false; w.mpv.seeksFail = false
        w.idle(60_000, step = 250) { if (w.mpv.opening) { w.mpv.opened(); w.mpv.picture() } }
        assertEquals("i1", w.now)
        assertTrue("goes on from ${w.mpv.asked.last().at}", w.mpv.asked.last().at in 698.0..702.0)
        assertFalse(w.pausedNow)
    }

    @Test fun aJumpToTheLastSecondsIsStillTheEnd() {
        val w = playing(start = 1_300)
        w.mpv.ahead = 200.0
        w.session.actions.seekTo(1_437.0); w.quiet()
        w.idle(6_000, step = 250); w.quiet()
        assertEquals("i2", w.now)
    }

    @Test fun aFileReadToItsEndHasEndedWhateverItsClockSays() {
        val w = playing()
        w.mpv.leapsToItsEnd(); w.quiet()
        w.idle(6_000, step = 250); w.quiet()
        assertEquals("i2", w.now)
    }

    @Test fun aFileThatWasReplacedGoesOnInTheNewOne() {
        val w = playing()
        w.isReplaced(1)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(404); w.quiet(); w.idle(500); w.quiet()
        assertTrue("${w.mpv.asked}", "/stream/s1b" in w.lastAsked)
        assertEquals(700.0, w.askedAt, 1.2)
        w.plays()
        assertEquals("i1", w.now)
        w.shows(701.0)
        assertNull(w.session.refused)
        assertTrue("says \"${w.session.osd}\"", w.session.osd.orEmpty().contains("replaced"))
        assertTrue("Next is still there", w.session.ui.hasNext)
    }

    @Test fun theNewFileMayComeAMomentLater() {
        val w = playing()
        w.goesFromTheServer(1)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(404); w.quiet()
        w.idle(3_000, step = 250)
        assertNull("given up at once, in the middle of an import", w.session.refused)
        assertTrue("says \"${w.session.osd}\"", w.session.osd.orEmpty().contains("Looking for"))
        w.isReplaced(1)
        w.idle(20_000, step = 250); w.quiet()
        assertTrue("${w.mpv.asked}", "/stream/s1b" in w.lastAsked)
        w.plays()
        w.shows(701.0)
    }

    // The library reads a changed folder once it has been still for half a minute: the words
    // stood there for good, with the better copy in the library ten seconds later.
    @Test fun theNewFileMayComeAfterTheFinalWords() {
        val w = playing()
        w.goesFromTheServer(1)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(404); w.quiet()
        w.untilItGivesUp()
        assertEquals("file_gone", w.session.refused?.code)
        assertNull(w.session.osd)
        repeat(18) { w.idle(1_000, step = 250); w.quiet() }
        w.isReplaced(1)
        repeat(6) { w.idle(1_000, step = 250); w.quiet() }
        assertNull(w.session.refused)
        assertTrue("${w.mpv.asked}", "/stream/s1b" in w.lastAsked)
        w.plays()
        w.shows(701.0)
        assertFalse("plays on by itself", w.session.ui.paused)
    }

    @Test fun aFileThatIsGoneForGoodIsNotAskedForForEver() {
        val w = playing()
        w.goesFromTheServer(1)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(404); w.quiet()
        w.untilItGivesUp()
        repeat(60) { w.idle(1_000, step = 250); w.quiet() }
        fun facts() = w.server.seen.count { it.path == "/v1/items/i1" }
        val then = facts()
        repeat(60) { w.idle(1_000, step = 250); w.quiet() }
        assertEquals(then, facts())
        assertEquals("file_gone", w.session.refused?.code)
    }

    @Test fun nextWhileTheNewFileIsLookedForPlaysTheNext() {
        val w = playing()
        w.goesFromTheServer(1)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(404); w.quiet(); w.idle(1_000)
        w.session.actions.next(); w.quiet(); w.plays()
        w.isReplaced(1)
        w.idle(20_000, step = 500); w.quiet()
        assertEquals("i2", w.now)
        assertTrue("${w.mpv.asked}", "/stream/s2" in w.lastAsked)
    }

    // The server ends the media token of a file that is another one by now: 403 at the next request.
    @Test fun anotherFileUnderTheSameNameIsReadAnew() {
        val w = playing()
        fun facts() = w.server.seen.count { it.path == "/v1/items/i1" }
        val read = facts()
        w.isReplaced(1, sameName = true)
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(403); w.quiet(); w.idle(500); w.quiet()
        assertTrue("${w.mpv.asked}", "/stream/s1" in w.lastAsked)
        assertEquals(700.0, w.askedAt, 1.2)
        w.plays()
        w.shows(701.0)
        assertTrue("its tracks and length were not read again", facts() > read)
    }

    // A 401 is the one answer FFmpeg says nothing of: it was taken for nobody there, and the same
    // token sent again for two minutes.
    @Test fun aTokenRefusedWithoutAWordIsAskedForAnew() {
        val w = playing()
        fun tokens() = w.server.seen.count { it.path == "/v1/sources/s1/token" }
        w.jumpsAndIsRefused(700.0)
        w.mpv.refused(401); w.quiet()
        val had = tokens()
        w.idle(6_000, step = 250); w.quiet()
        assertTrue("the old one is sent again", tokens() > had)
        w.plays()
        w.shows(701.0)
    }

    // ---- on the phone ----

    @Test fun theDownloadThatPlaysIsDeletedAndPlaysOn() {
        val w = playing(onPhone = setOf(1))
        val asked = w.mpv.asked.size
        w.goesFromThePhone(1)
        w.quiet(); w.plays(5.0)
        assertEquals("opened again", asked, w.mpv.asked.size)
        w.shows(106.0)
        assertFalse(w.pausedNow)
    }

    @Test fun backToTheOriginalOfADeletedDownloadComesFromTheServer() {
        val w = playing(onPhone = setOf(1))
        w.goesFromThePhone(1); w.quiet()
        w.session.actions.setQuality("480"); w.quiet(); w.plays()
        assertTrue(w.mpv.current!!.conversion)
        w.session.actions.setQuality("original"); w.quiet()
        assertFalse("a file that is not there: ${w.lastAsked}", w.local())
        w.plays()
        w.shows(103.0)
        assertTrue("the menu names ${w.session.ui.qualityKey}", w.session.ui.qualityKey == "original")
    }

    @Test fun aLostConversionOfADeletedDownloadIsAskedForAgain() {
        val w = playing(onPhone = setOf(1))
        w.goesFromThePhone(1); w.quiet()
        w.session.actions.setQuality("480"); w.quiet(); w.plays()
        w.mpv.lost(); w.quiet()
        w.idle(5_000, step = 250)
        assertFalse("a file that is not there: ${w.lastAsked}", w.local())
        w.plays()
        assertTrue("another quality than was picked: ${w.lastAsked}", w.mpv.current!!.conversion)
        assertEquals("i1", w.now)
        assertNull(w.session.refused)
    }

    // Headphones, or a sound the soundbar would not take: the file is opened again.
    @Test fun aDeletedDownloadOpenedAgainForItsSoundComesFromTheServer() {
        val w = playing(onPhone = setOf(1))
        w.goesFromThePhone(1); w.quiet()
        val at = w.shown
        w.session.player.listener!!.onPassthroughFailed(at); w.quiet(); w.idle(500); w.quiet()
        assertFalse("a file that is not there: ${w.lastAsked}", w.local())
        w.plays()
        w.shows(at + 1)
    }

    @Test fun aDownloadDeletedAsItOpensComesFromTheServer() {
        val w = PlayerWorld(start = 100, onPhone = setOf(1), fullscreen = true).also { world = it }.shown()
        w.goesFromThePhone(1)
        w.mpv.refused(); w.quiet(); w.idle(500); w.quiet()
        assertFalse("a file that is not there: ${w.lastAsked}", w.local())
        w.plays()
        w.shows(101.0)
    }

    @Test fun aDownloadThatDoesNotOpenComesFromTheServer() {
        val w = PlayerWorld(start = 100, onPhone = setOf(1), fullscreen = true).also { world = it }.shown()
        w.mpv.refused(); w.quiet(); w.idle(500); w.quiet()
        assertFalse(w.local())
        w.plays()
        w.shows(101.0)
        assertTrue("says \"${w.session.osd}\"", w.session.osd.orEmpty().contains("download"))
    }

    @Test fun aDownloadThatDoesNotOpenAwayFromTheServerIsNoEndlessSpinner() {
        val w = PlayerWorld(start = 100, onPhone = setOf(1), fullscreen = true).also { world = it }
        w.away = true
        w.shown()
        w.idle(5_000, step = 500)
        w.mpv.refused(); w.quiet(); w.idle(2_000)
        assertNotNull("nothing is said", w.session.refused)
        assertFalse("a spinner for ever", w.session.ui.buffering)
        assertEquals("the place is kept", 100.0, w.session.positionMs() / 1000.0, 1.2)
        // Try again is asked of the server once it is back.
        w.away = false; w.idle(20_000, step = 500)
        w.session.refusalAction(); w.quiet(); w.idle(500); w.quiet()
        w.plays()
        w.shows(101.0)
    }

    @Test fun aDownloadDeletedOnAPlaneKeepsItsPlace() {
        val w = playing(onPhone = setOf(1))
        w.away = true; w.idle(20_000, step = 500)
        w.goesFromThePhone(1); w.quiet()
        w.plays(20.0)
        val at = w.shown
        w.session.reportProgress("stop"); w.quiet()
        assertEquals("the place is lost", at, w.queued().last { it.first == "i1" }.second, 2.0)
    }
}
