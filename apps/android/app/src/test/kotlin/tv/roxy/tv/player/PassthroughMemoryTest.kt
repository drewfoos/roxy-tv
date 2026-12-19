package tv.roxy.tv.player

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which codecs are no longer passed through to a sound output, and what is not believed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PassthroughMemoryTest {
    private val prefs: SharedPreferences =
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("audio", Context.MODE_PRIVATE)

    @Before fun clean() { PassthroughMemory.forgetAll(prefs) }

    private var clock = 1_000_000_000_000L
    private fun memory(output: String) = PassthroughMemory(prefs, output) { clock }
    private val day = 24 * 3600 * 1000L

    @Test fun aFailureIsRememberedForItsSoundOutputOnly() {
        val soundbar = memory("arc:soundbar")
        assertFalse(soundbar.failed("ac3"))
        soundbar.remember("ac3")
        assertTrue(soundbar.failed("ac3"))
        assertFalse("another codec", soundbar.failed("dts"))
        assertFalse("another output starts clean", memory("hdmi:receiver").failed("ac3"))
    }

    // Kodi audit K5 (audio 7, android 3): one stall can have a cause of its own (a soundbar
    // still waking up on ARC, a damaged track). Kept for good after one, every Dolby Digital
    // track and all surround encoded to it went to the soundbar as stereo from then on.
    @Test fun oneStallIsKeptForTheRunOnly() {
        assertFalse("not kept for good", memory("arc:soundbar").remember("ac3"))
        assertTrue("decoded for the rest of this run", memory("arc:soundbar").failed("ac3"))
        assertEquals("nothing kept for good", null, prefs.getStringSet("passthroughFailed2|arc:soundbar", null))
        PassthroughMemory.newRun()
        assertFalse("the next run tries again", memory("arc:soundbar").failed("ac3"))
    }

    @Test fun aStallOnALaterRunWithinTwoWeeksIsKeptForGood() {
        memory("arc:soundbar").remember("ac3")
        PassthroughMemory.newRun()
        clock += 3 * day
        assertTrue("kept for good", memory("arc:soundbar").remember("ac3"))
        PassthroughMemory.newRun()
        assertTrue("on every later run", memory("arc:soundbar").failed("ac3"))
        assertEquals(setOf("ac3"), prefs.getStringSet("passthroughFailed2|arc:soundbar", null))
        assertFalse("another codec is its own", memory("arc:soundbar").failed("dts"))
    }

    @Test fun aStallLongAfterTheFirstIsAFirstAgain() {
        memory("arc:soundbar").remember("ac3")
        PassthroughMemory.newRun()
        clock += 20 * day
        assertFalse(memory("arc:soundbar").remember("ac3"))
        PassthroughMemory.newRun()
        assertFalse(memory("arc:soundbar").failed("ac3"))
        // ...and that one counts as the first: a second within two weeks of it is kept.
        clock += day
        assertTrue(memory("arc:soundbar").remember("ac3"))
    }

    @Test fun aStallOnAnotherOutputDoesNotCount() {
        memory("arc:soundbar").remember("ac3")
        PassthroughMemory.newRun()
        assertFalse(memory("hdmi:receiver").remember("ac3"))
    }

    // Builds up to 0.6.66 could pass nothing through (their player library's FFmpeg had no
    // S/PDIF muxer), so what they remembered says nothing of the soundbar. Believed, it
    // would keep every such television on decoding for good with a library that can.
    @Test fun whatOlderBuildsRememberedIsNotBelieved() {
        prefs.edit()
            .putStringSet("passthroughFailed|arc:soundbar", setOf("ac3", "dts"))
            .putStringSet("passthroughFailed", setOf("ac3"))
            .putString("somethingElse", "kept")
            .commit()
        val soundbar = PassthroughMemory(prefs, "arc:soundbar")
        assertFalse(soundbar.failed("ac3"))
        assertFalse(soundbar.failed("dts"))
        assertFalse(PassthroughMemory(prefs, "").failed("ac3"))
        assertEquals("the old entries are gone, nothing else is", setOf("somethingElse"), prefs.all.keys)
    }

    @Test fun touchingTheSettingForgetsEveryOutput() {
        memory("arc:soundbar").remember("ac3")
        PassthroughMemory.newRun()
        memory("arc:soundbar").remember("ac3") // kept for good
        memory("").remember("dts") // noted once
        prefs.edit().putString("somethingElse", "kept").commit()
        PassthroughMemory.forgetAll(prefs)
        assertFalse(PassthroughMemory(prefs, "arc:soundbar").failed("ac3"))
        assertFalse(PassthroughMemory(prefs, "").failed("dts"))
        assertEquals(setOf("somethingElse"), prefs.all.keys)
    }
}
