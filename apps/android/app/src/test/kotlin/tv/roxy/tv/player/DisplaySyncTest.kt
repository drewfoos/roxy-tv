package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File

/**
 * The player against the display it is on, over the tests' stand-in for libmpv:
 * - T6 (six-area audit): with a display sync (Smooth Motion) each picture waits in Android's
 *   buffer queue two refreshes longer than mpv believes, and mpv cannot see it: the sound is
 *   held back as long, by the display's rate, and not at all with the sound as the clock;
 * - T7: the display is asked for the rate the frames come at, the film's times the speed (a
 *   phone at 24 Hz showed 24 of 36 frames a second at 1.5x), but a TV keeps the film's;
 * - T8: on a phone at a whole multiple of the frames' rate Smooth Motion keeps the sound as
 *   the clock (nothing to blend; display-resample lost frames at each change of the panel's
 *   rate), and blends again when the rate is no multiple (60 Hz in the floating window).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class DisplaySyncTest {
    private class Rig(smooth: Boolean, tv: Boolean, display: Float) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = MpvPlayer(context, MpvPlayer.Options(smoothMotion = smooth, tv = tv), File(context.cacheDir, "fonts"), display)
        val lib: MPVLib = MPVLib.newest()
        fun settle() = repeat(3) { check(player.settled()); if (lib.initialised && !lib.destroyed) lib.settle(); shadowOf(Looper.getMainLooper()).idle() }
        fun playing(): Rig { player.surfaceCreated(FakeHolder()); player.play("http://127.0.0.1:9/v1/stream/one?mt=t"); settle(); return this }
        fun option(name: String): String? = lib.calls.lastOrNull { it.kind == "option" && it.name == name }?.value as String?
        fun lastSet(name: String): Any? = lib.sets(name).lastOrNull()
        fun close() { player.destroy(); settle() }
    }

    @Test fun smoothMotionHoldsTheSoundBackForTheDisplaysQueue() {
        val r = Rig(smooth = true, tv = true, display = 60f).playing()
        assertEquals("display-resample", r.option("video-sync"))
        assertEquals("1.8 refreshes at 60 Hz (measured on the TV), from the start", "0.030", r.option("audio-delay"))
        // A display that changes its rate: the hold follows it (a viewer's own offset cannot).
        r.player.setDisplayFps(24f); r.settle()
        assertEquals(1.8 / 24, r.lastSet("audio-delay") as Double, 0.0005)
        r.player.setDisplayFps(60f); r.settle()
        assertEquals(0.030, r.lastSet("audio-delay") as Double, 0.0005)
        r.close()
    }

    @Test fun withTheSoundAsTheClockNothingIsHeldBack() {
        val r = Rig(smooth = false, tv = true, display = 60f).playing()
        assertEquals("audio", r.option("video-sync"))
        assertEquals(null, r.option("audio-delay"))
        r.player.setDisplayFps(24f); r.settle()
        assertTrue("no audio-delay set: ${r.lib.sets("audio-delay")}", r.lib.sets("audio-delay").isEmpty())
        r.close()
    }

    @Test fun thePhoneIsAskedForTheFramesRateTimesTheSpeed() {
        val r = Rig(smooth = false, tv = false, display = 120f).playing()
        r.player.hintFrameRate(23.976f); r.settle()
        assertEquals(23.976f, r.player.surfaceRate, 0.001f)
        r.player.setSpeed(1.5); r.settle()
        assertEquals(35.964f, r.player.surfaceRate, 0.001f)
        r.player.setSpeed(1.0); r.settle()
        assertEquals(23.976f, r.player.surfaceRate, 0.001f)
        r.close()
    }

    @Test fun aTvKeepsTheFilmsRateAtAnySpeed() {
        val r = Rig(smooth = false, tv = true, display = 60f).playing()
        r.player.hintFrameRate(23.976f); r.settle()
        r.player.setSpeed(2.0); r.settle()
        assertEquals("a vote may switch a TV's mode: a moment of black at every change of speed", 23.976f, r.player.surfaceRate, 0.001f)
        r.close()
    }

    @Test fun aPhoneAtAWholeMultipleBlendsNothing() {
        val r = Rig(smooth = true, tv = false, display = 120f).playing()
        assertEquals("the film's rate not known yet", "display-resample", r.option("video-sync"))
        r.player.hintFrameRate(23.976f); r.settle()
        assertEquals("120 = 5 x 24", "audio", r.lastSet("video-sync"))
        assertEquals("and nothing held back for a queue", 0.0, r.lastSet("audio-delay") as Double, 0.0)
        r.player.setDisplayFps(24f); r.settle()
        assertEquals("audio", r.lastSet("video-sync"))
        r.player.setDisplayFps(60f); r.settle()
        assertEquals("60 is no multiple of 24: blended", "display-resample", r.lastSet("video-sync"))
        assertEquals(0.030, r.lastSet("audio-delay") as Double, 0.0005)
        r.player.setSpeed(1.25); r.settle()
        assertEquals("the frames now come at 29.97: 60 = 2 x 30", "audio", r.lastSet("video-sync"))
        r.player.setDisplayFps(120f); r.settle()
        r.player.setSpeed(1.5); r.settle()
        assertEquals("36 frames a second on 120 Hz", "display-resample", r.lastSet("video-sync"))
        r.close()
    }

    @Test fun aTvAlwaysBlendsWithSmoothMotion() {
        val r = Rig(smooth = true, tv = true, display = 60f).playing()
        r.player.hintFrameRate(29.97f); r.settle()
        assertFalse("a TV is left as it was: ${r.lib.sets("video-sync")}", "audio" in r.lib.sets("video-sync"))
        r.close()
    }

    @Test fun theRules() {
        assertTrue(wholeMultiple(120.0, 23.976))
        assertTrue(wholeMultiple(24.0, 23.976))
        assertTrue(wholeMultiple(60.0, 29.97))
        assertFalse(wholeMultiple(60.0, 23.976))
        assertFalse(wholeMultiple(120.0, 25.0))
        assertFalse("not known", wholeMultiple(120.0, 0.0))
        assertEquals(30, displaySyncDelayMs("display-resample", 60.0))
        assertEquals(30, displaySyncDelayMs("display-vdrop", 60.0))
        assertEquals(75, displaySyncDelayMs("display-resample", 24.0))
        assertEquals(0, displaySyncDelayMs("audio", 60.0))
        assertEquals(35.964f, surfaceFrameRate(23.976f, 1.5, tv = false), 0.001f)
        assertEquals(23.976f, surfaceFrameRate(23.976f, 1.5, tv = true), 0.001f)
    }
}
