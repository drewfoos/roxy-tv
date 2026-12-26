package tv.roxy.tv.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.math.abs

/**
 * 2026-12-26, a phone: a 480p conversion was playing, the app was left and opened again, and
 * the bar went to 0:00 before the picture came. The conversion is asked for again from where
 * it is (ConversionPictureBackTest), and until its first picture the place shown, and the one
 * a remote, the car and a page made again are told, is that place. Paused and playing, open
 * and docked, once and twice quickly; and with the tracks that were picked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class BackToTheAppPlaceTest {
    private var world: PlayerWorld? = null
    @After fun tearDown() { world?.close() }

    /** A 480p conversion that has had its picture and played to [at] (from the middle of the episode). */
    private fun playing(at: Int = 195, fullscreen: Boolean? = false): PlayerWorld {
        val w = PlayerWorld(quality = "480", start = at, fullscreen = fullscreen).also { world = it }
        w.shown().plays(3.0)
        assertTrue(w.lastAsked, "/transcode?" in w.lastAsked && "height=480" in w.lastAsked)
        assertEquals(at + 3.0, w.shown, 0.6)
        return w
    }

    private val seen = mutableListOf<String>()
    /** Looks at the place for [ms], as the page draws it and as everybody else is told it. */
    private fun PlayerWorld.watch(ms: Long, at: Double) {
        idle(ms, step = 50) {
            if (abs(shown - at) > 0.06 || abs(session.positionMs() / 1000.0 - at) > 0.06) seen += "%.1f shown, %d ms told".format(shown, session.positionMs())
        }
    }

    /** The page's way out and back (PhoneEpisode): stopped, its surface gone, and both back. */
    private fun PlayerWorld.leave(stop: Boolean) {
        if (stop) { session.reportProgress("stop"); session.player.setPaused(true); session.hostStopped() }
        session.player.surfaceDestroyed(holder)
        settle()
    }
    private fun PlayerWorld.back(stop: Boolean) {
        if (stop) session.hostStarted()
        session.player.surfaceCreated(holder)
        settle()
    }

    private fun PlayerWorld.placeStaysUntilThePicture(stop: Boolean, returns: Int = 1) {
        leave(stop)
        idle(400)
        val at = session.positionMs() / 1000.0
        assertTrue("$at", at > 195)
        val n = mpv.asked.size
        repeat(returns) { i ->
            if (i > 0) leave(stop) // away again before the picture, or before the file is even open
            back(stop)
            if (i % 2 == 0) { watch(150, at); mpv.opened() } // open, and mpv says 0:00
            watch(150, at)
        }
        answers { mpv.asked.size > n }
        mpv.opened()
        watch(6_000, at) // a slow line: the picture is a while coming
        assertEquals("the place, and only that, all the while: $seen", emptyList<String>(), seen)
        assertEquals(at, askedAt, 0.05)
        assertEquals("as it was left", stop, pausedNow)
        mpv.picture()
        idle(1_000)
        assertEquals(if (stop) at else at + 1.0, shown, 0.6)
        assertFalse("the picture is there", mpv.black)
        assertFalse("no spinner left", session.ui.buffering)
        // Played on, it goes on from there.
        if (stop) session.actions.togglePause()
        idle(5_000)
        assertEquals(if (stop) at + 5.0 else at + 6.0, shown, 1.1)
        // Nothing the server was told lies before the place.
        quiet()
        assertTrue("${reports()}", reports().isNotEmpty() && reports().all { it.second >= 195.0 })
    }

    @Test fun pausedAsThePageLeavesIt() = playing().placeStaysUntilThePicture(stop = true)
    @Test fun playingWhenOnlyTheSurfaceWent() = playing().placeStaysUntilThePicture(stop = false)
    @Test fun twiceQuicklyAfterEachOther() = playing().placeStaysUntilThePicture(stop = true, returns = 2)
    @Test fun twiceQuicklyWhilePlaying() = playing().placeStaysUntilThePicture(stop = false, returns = 2)
    @Test fun manyTimesQuickly() = playing().placeStaysUntilThePicture(stop = true, returns = 5)

    // The picks are the viewer's: the conversion that is asked for again opens on its own
    // choice, and is put on them as soon as it is open.
    @Test fun theTracksPickedAreTheTracksAfterwards() {
        val w = playing()
        w.session.actions.selectAudio(2)
        w.session.actions.selectSubtitle(2)
        w.idle(1_000)
        assertEquals(2 to 2, w.session.ui.currentAid to w.session.ui.currentSid)
        repeat(2) {
            w.leave(stop = true); w.idle(300); w.back(stop = true); w.idle(300)
            w.mpv.opened(); w.idle(300); w.mpv.picture(); w.idle(600)
            assertEquals("sound and subtitles", 2 to 2, w.session.ui.currentAid to w.session.ui.currentSid)
        }
    }

    @Test fun subtitlesTurnedOffStayOff() {
        val w = playing()
        w.session.actions.selectSubtitle(0)
        w.idle(1_000)
        w.leave(stop = true); w.idle(300); w.back(stop = true); w.idle(300)
        w.mpv.opened(); w.idle(300); w.mpv.picture(); w.idle(600)
        assertEquals(0, w.session.ui.currentSid)
    }
}
