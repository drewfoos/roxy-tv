package tv.roxy.tv.player

import dev.jdtech.mpv.MPVLib
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What mpv is told when a surface goes and comes back, and at the player's end, in the
 * order it is told (over the tests' stand-in for libmpv). The picture is given up before the
 * surface, whatever takes it away: left selected, mpv rebuilt its decoder at every change of
 * the output, for a surface that was gone, and on the emulator's hardware decoder the app
 * froze for good (7 of 7 pause-and-Home cycles, 2 of 3 changes of episode: Kodi audit,
 * 2026-12-19).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SurfaceCallsTest {
    private val wait = MpvCalls.waitMs
    private var made: PlayerOverStandIn? = null
    private fun playing() = PlayerOverStandIn().playing().also { made = it; it.lib.calls.clear() }

    @After fun tearDown() { MpvCalls.waitMs = wait; made?.let { it.lib.release(); it.player.destroy(); it.player.settled() } }

    @Test fun aSurfaceThatGoesTakesThePictureWithItFirst() {
        val p = playing()
        p.player.surfaceDestroyed(p.holder)
        // Back from the call, all of it is done: Android destroys the surface now.
        assertEquals(listOf("vid=no", "vo=null", "force-window=no", "detach"), p.lib.told())
    }

    @Test fun theSurfaceThatComesBackBringsThePictureBackOnceItsOutputIsUp() {
        val p = playing()
        p.player.surfaceDestroyed(p.holder)
        p.lib.calls.clear()
        p.player.surfaceCreated(p.holder)
        p.settle()
        assertEquals(listOf("android-surface-size=1920x1080", "attach", "force-window=yes", "vo=gpu", "vid=auto"), p.lib.told())
    }

    @Test fun aSurfaceThatGoesTwiceGivesThePictureUpOnce() {
        val p = playing()
        p.player.surfaceDestroyed(p.holder)
        p.player.surfaceDestroyed(p.holder)
        assertEquals(1, p.lib.sets("vid").size)
    }

    @Test fun everyEndOfThePlayerGivesThePictureUpBeforeTheSurface() {
        // "Play on" into an open player, another episode, the docked player's X: destroy() with no closing() before it.
        val p = playing()
        p.player.destroy()
        assertTrue(p.player.settled())
        assertEquals(listOf("vid=no", "vo=null", "force-window=no", "detach", "detach-osd", "stop"), p.lib.told())
        assertTrue("and then mpv itself goes", p.lib.destroyed)
        assertEquals("destroy", p.lib.calls.last().name)
    }

    @Test fun aPlayerToldItIsClosingGivesThePictureUpOnceAndDoesNotTakeItBack() {
        val p = playing()
        p.player.closing()
        p.player.surfaceDestroyed(p.holder)
        p.player.surfaceCreated(p.holder) // (a surface that comes back to a closing page)
        p.settle()
        assertEquals(listOf<Any?>("no"), p.lib.sets("vid"))
    }

    @Test fun aSurfaceThatGoesWithNoFileIsGivenBackItsPictureBeforeAFileIsLoaded() {
        // The option holds for the files after: a file loaded on the next surface would have none.
        val p = PlayerOverStandIn().also { made = it }
        p.player.surfaceCreated(p.holder)
        p.player.surfaceDestroyed(p.holder)
        p.player.play("http://127.0.0.1:9/v1/stream/one?mt=t")
        p.settle()
        assertEquals("nothing is loaded without a surface", 0, p.lib.loads)
        p.player.surfaceCreated(p.holder)
        p.settle()
        val told = p.lib.told()
        assertTrue("the picture is back before the load: $told", told.indexOf("vid=auto") in 0 until told.indexOf("loadfile"))
    }

    @Test fun noneOfItIsACallByTheMainThread() {
        val p = PlayerOverStandIn().also { made = it }.playing()
        p.player.surfaceDestroyed(p.holder)
        p.player.surfaceCreated(p.holder)
        p.settle()
        p.player.destroy()
        assertTrue(p.player.settled())
        assertEquals(emptyList<MPVLib.Call>(), p.lib.onMain)
    }

    @Test fun aSurfaceIsNotWaitedForForEverWhenMpvDoesNotAnswer() {
        // A decoder that stalls holds mpv's core for good: the main thread used to wait with it.
        val p = playing()
        MpvCalls.waitMs = 1_000
        p.lib.hold()
        val began = System.nanoTime()
        p.player.surfaceDestroyed(p.holder)
        p.player.destroy()
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("the surface's end and the player's took $ms ms: a wait with an end", ms in 900..6_000)
        assertFalse(p.lib.destroyed)
        p.lib.release()
        assertTrue(p.player.settled())
        assertTrue("mpv ends when it answers again", p.lib.destroyed)
    }
}
