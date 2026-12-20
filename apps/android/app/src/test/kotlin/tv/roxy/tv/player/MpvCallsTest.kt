package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The way into mpv (MpvCalls): what the main thread asks is made on a thread of the
 * player's own, in order, and the main thread goes on without waiting, also when mpv's core
 * is busy and answers nothing (Kodi audit 2026-12-19: up to 392 ms a call during a heavy
 * seek, and for ever with a decoder that stalls). Run over the tests' stand-in for libmpv.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MpvCallsTest {
    private val lib = MPVLib.create(ApplicationProvider.getApplicationContext())!!
    private val mirror = MpvMirror(mapOf("mute" to MpvFormat.MPV_FORMAT_FLAG, "speed" to MpvFormat.MPV_FORMAT_DOUBLE, "pause" to MpvFormat.MPV_FORMAT_FLAG))
    private val calls = MpvCalls(lib, mirror)
    private val wait = MpvCalls.waitMs

    @After fun tearDown() { lib.release(); MpvCalls.waitMs = wait; calls.end {} }

    @Test fun whatIsAskedIsMadeInTheOrderAskedAndNotByTheAsker() {
        calls.setPropertyString("start", "300")
        calls.setPropertyInt("sid", 2)
        calls.command(arrayOf("loadfile", "http://x/f.mkv", "replace"))
        calls.setPropertyBoolean("pause", false)
        assertTrue(calls.drained(5_000))
        assertEquals(listOf("start=300", "sid=2", "loadfile", "pause=false"), lib.told())
        assertEquals("none of it by the main thread", emptyList<MPVLib.Call>(), lib.onMain)
        assertTrue(lib.calls.all { it.thread == "mpv-calls" || it.name == "create" })
    }

    @Test fun theAskerDoesNotWaitForAnMpvThatIsBusy() {
        lib.hold()
        val began = System.nanoTime()
        calls.setPropertyBoolean("mute", true)
        calls.command(arrayOf("seek", "10", "relative+exact"))
        calls.setPropertyDouble("speed", 1.5)
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("asked in $ms ms while mpv answers nothing", ms < 900)
        // And what was asked is what is read meanwhile.
        assertEquals(true, mirror.bool("mute"))
        assertEquals(1.5, mirror.double("speed")!!, 0.0)
        assertFalse("nothing was made yet", calls.drained(100))
        lib.release()
        assertTrue(calls.drained(5_000))
        assertEquals(listOf("mute=true", "seek", "speed=1.5"), lib.told())
        assertEquals(true, mirror.bool("mute"))
    }

    @Test fun aValueMpvReportsInAnotherFormIsNotPutInTheMirror() {
        calls.setPropertyString("pause", "yes")
        assertTrue(calls.drained(5_000))
        assertEquals("only mpv's own report says what a flag set as text became", null, mirror.bool("pause"))
    }

    @Test fun lettingASurfaceGoIsWaitedFor() {
        calls.setPropertyString("vo", "null")
        calls.detachSurface()
        // Back from the call, mpv has let go: nothing is still on its way.
        assertEquals(listOf("vo=null", "detach"), lib.told())
    }

    @Test fun butNotForEverWhenMpvDoesNotAnswer() {
        MpvCalls.waitMs = 1_000
        lib.hold()
        val began = System.nanoTime()
        calls.detachSurface()
        val first = (System.nanoTime() - began) / 1_000_000
        assertTrue("waited $first ms", first in 900..6_000)
        // Not a second time while mpv still has not answered (the player's end lets go of two surfaces).
        val again = System.nanoTime()
        calls.detachOsdSurface()
        assertTrue("the second is not waited for", (System.nanoTime() - again) / 1_000_000 < 600)
        lib.release()
        assertTrue(calls.drained(5_000))
        assertEquals("mpv is told all the same, when it answers", listOf("detach", "detach-osd"), lib.told())
        // It answers again: the next surface is waited for as usual.
        calls.detachSurface()
        assertEquals(3, lib.told().size)
    }

    @Test fun nothingIsAskedAfterTheEnd() {
        calls.setPropertyString("vid", "no")
        calls.end { calls.destroy() }
        calls.setPropertyBoolean("pause", true)
        calls.command(arrayOf("stop"))
        assertTrue(calls.drained(5_000))
        assertEquals(listOf("vid=no"), lib.told())
        assertTrue(lib.destroyed)
    }

    @Test fun aReadThatWaitsIsNotedWhenTheMainThreadMakesIt() {
        // (It is still answered: the slip is said in the log, the app goes on.)
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        assertEquals("false", calls.now.string("mute"))
        assertEquals(1, lib.onMain.size)
    }
}
