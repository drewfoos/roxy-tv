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

    @Test fun aFailureIsRememberedForItsSoundOutputOnly() {
        val soundbar = PassthroughMemory(prefs, "arc:soundbar")
        assertFalse(soundbar.failed("ac3"))
        soundbar.remember("ac3")
        assertTrue(soundbar.failed("ac3"))
        assertFalse("another codec", soundbar.failed("dts"))
        assertFalse("another output starts clean", PassthroughMemory(prefs, "hdmi:receiver").failed("ac3"))
        // Kept for the next start of the app, not only for this run.
        assertEquals(setOf("ac3"), prefs.getStringSet("passthroughFailed2|arc:soundbar", null))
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
        PassthroughMemory(prefs, "arc:soundbar").remember("ac3")
        PassthroughMemory(prefs, "").remember("dts")
        prefs.edit().putString("somethingElse", "kept").commit()
        PassthroughMemory.forgetAll(prefs)
        assertFalse(PassthroughMemory(prefs, "arc:soundbar").failed("ac3"))
        assertFalse(PassthroughMemory(prefs, "").failed("dts"))
        assertEquals(setOf("somethingElse"), prefs.all.keys)
    }
}
