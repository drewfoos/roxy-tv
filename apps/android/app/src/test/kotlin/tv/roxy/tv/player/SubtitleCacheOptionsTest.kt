package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How much libass may keep of what it rendered. Its own limits (10,000 outlines, 192 MB of
 * bitmaps) are what a desktop can spare: on the TV (a 32-bit process, 2.4 GB in the device)
 * an episode with heavy typesetting grew the app by as much (Kodi audit 2026-12-19,
 * subtitles 4; measured there with `dumpsys meminfo`).
 */
class SubtitleCacheOptionsTest {
    @Test fun aDeviceShortOfMemoryHoldsLibassBelowItsOwnLimits() {
        assertEquals(listOf("sub-bitmap-max-size" to "64", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = true))
    }

    @Test fun anotherDeviceLeavesLibassItsOwnLimits() {
        assertEquals(emptyList<Pair<String, String>>(), subtitleCacheOptions(lowRam = false))
    }

    // `adb shell setprop debug.roxy.subcache <MB>`: to measure a device with other limits, or none.
    @Test fun theBenchSwitchSetsTheLimitOnAnyDevice() {
        assertEquals(listOf("sub-bitmap-max-size" to "32", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = false, bench = "32"))
        assertEquals(emptyList<Pair<String, String>>(), subtitleCacheOptions(lowRam = true, bench = "0"))
        assertEquals(listOf("sub-bitmap-max-size" to "64", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = true, bench = "not a number"))
    }

    // They are mpv options, which take effect only when set before the player is initialised.
    @Test fun theLimitsAreSetBeforeThePlayerStarts() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        val at = src.indexOf("for ((name, value) in subtitleCacheOptions(options.lowRam, sysprop(\"debug.roxy.subcache\"))) opt(name, value)")
        assertTrue("the player sets them", at >= 0)
        assertTrue("before mpv.init()", at < src.indexOf("mpv.init()"))
    }
}
