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
        assertEquals(listOf("sub-bitmap-max-size" to "80", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = true))
    }

    @Test fun anotherDeviceLeavesLibassItsOwnLimits() {
        assertEquals(emptyList<Pair<String, String>>(), subtitleCacheOptions(lowRam = false))
    }

    // `adb shell setprop debug.roxy.subcache <MB>`: to measure a device with other limits, or none.
    @Test fun theBenchSwitchSetsTheLimitOnAnyDevice() {
        assertEquals(listOf("sub-bitmap-max-size" to "32", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = false, bench = "32"))
        assertEquals(emptyList<Pair<String, String>>(), subtitleCacheOptions(lowRam = true, bench = "0"))
        assertEquals(listOf("sub-bitmap-max-size" to "80", "sub-glyph-limit" to "3000"), subtitleCacheOptions(lowRam = true, bench = "not a number"))
    }

    // A page of text that scrolls comes back to eight places, 37 MB of finished lines (My Dress-Up
    // Darling S01E07 at 12:38). With less room each was drawn anew for every frame, too slowly for
    // the TV, and the text moved in jerks. libass gives finished lines three fifths (libass/0007).
    @Test fun aPageOfTextThatScrollsFits() {
        val limit = subtitleCacheOptions(lowRam = true).toMap().getValue("sub-bitmap-max-size").toInt()
        val patch = File("../tools/libmpv-patches/libass/0007-more-room-for-finished-lines.patch").readText()
        assertTrue("three fifths of the limit", patch.contains("+        composite_cache = bitmap_cache / 5 * 3;"))
        assertTrue("${limit / 5 * 3} MB for a page of 37", limit / 5 * 3 >= 40)
    }

    // They are mpv options, which take effect only when set before the player is initialised.
    @Test fun theLimitsAreSetBeforeThePlayerStarts() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        val at = src.indexOf("for ((name, value) in subtitleCacheOptions(options.lowRam, sysprop(\"debug.roxy.subcache\"))) opt(name, value)")
        assertTrue("the player sets them", at >= 0)
        assertTrue("before mpv.init()", at < src.indexOf("mpv.init()"))
    }
}
