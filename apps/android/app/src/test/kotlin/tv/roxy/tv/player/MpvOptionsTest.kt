package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Options the player is made with that need a real libmpv to take effect, so they are
 * checked in the source (as NoBuiltinScriptsTest does): each set before `mpv.init()`.
 */
class MpvOptionsTest {
    private val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()

    private fun setBeforeInit(option: String) {
        val at = src.indexOf(option)
        assertTrue("$option is set", at >= 0)
        assertTrue("$option is set before mpv.init()", at < src.indexOf("mpv.init()"))
    }

    // Kodi plays ordered-chapter files linearly, by the file's clock; so do the server, the
    // web and every conversion (the linked opening and ending files are never served). mpv's
    // default built a timeline of the file's own parts, opening the stream a second time
    // to look for the others: about 100 ms more a start at 100 ms round trip.
    @Test fun aFileIsPlayedByItsOwnClockNotAnOrderedChapterTimeline() = setBeforeInit("opt(\"ordered-chapters\", \"no\")")

    // With no track in the viewer's language mpv's own choice at the open was any track
    // flagged default, in any language: Vinland Saga S02E02 opened on its French track until
    // the English file beside it was added (Kodi: only an untagged track is a fallback).
    @Test fun mpvItselfOpensNoSubtitleOfAnotherLanguage() = setBeforeInit("opt(\"subs-fallback\", \"no\")")

    // Kodi audit 2026-12-19 (audio 4): mpv's Android output opens a float track only for a
    // decoder that gives floats and 16 bits for all others, so a DTS-HD MA, TrueHD or 24-bit
    // FLAC track (32-bit integers from their decoders) was cut to 16 bits without dither: a
    // -80 dBFS tone came out with 12.7% distortion. As floats (24 bits exactly) it is exact.
    @Test fun decodedSoundGoesOutAsFloatsNotCutToSixteenBits() {
        setBeforeInit("opt(\"audio-format\", \"float\")")
        // An output found to take surround only as 16 bits still gets 16 bits.
        setBeforeInit("if (!output.pcmFloat) opt(\"audiotrack-pcm-float\", \"no\")")
    }

    // The same audit (audio 5): mpv's resampler defaults (16 taps, cutoff 0.80) took the top
    // octave off every track resampled, which with Smooth Motion is every decoded one:
    // -3.3 dB at 18 kHz, -9.2 dB at 20 kHz. Kodi's default is flat within 0.4 dB to 22 kHz.
    @Test fun theResamplerKeepsTheTreble() {
        setBeforeInit("opt(\"audio-swresample-o\", RESAMPLER)")
        assertEquals("filter_size=64,cutoff=0.985", MpvPlayer.RESAMPLER)
    }

    // Decoding audit H3 (2026-12-20): the fast profile sets dither=no, and a 10-bit picture
    // written into the 8-bit surface was rounded into bands (23 of 79 steps of a ramp kept).
    @Test fun tenBitPicturesAreDithered() {
        setBeforeInit("opt(\"dither\", sysprop(\"debug.roxy.dither\") ?: \"ordered\")")
        assertTrue("after the profile, which would turn it off again", src.indexOf("opt(\"dither\"") > src.indexOf("opt(\"profile\", \"fast\")"))
    }

    // Measured on the TV (2026-12-20, My Dress-Up Darling S01E02): with Smooth Motion the
    // video got a new picture at 48 of 60 refreshes with nothing else on screen and 32 of 60
    // under a heavy sign, and each of the app's own frames waited ~20 ms for the graphics
    // chip; without it the film's 2/3 cadence was clean. Off unless the viewer turns it on
    // (Drew: "turn it off by default"), on the TV and the phone alike.
    @Test fun smoothMotionIsOffUnlessChosen() {
        assertEquals(false, tv.roxy.tv.data.PlayerSettings().smoothMotion)
        val prefs = File("src/main/kotlin/tv/roxy/tv/data/Prefs.kt").readText()
        assertTrue("a device where it was never chosen reads the default", "smoothMotion = this[KEY_SMOOTH] ?: d.smoothMotion," in prefs)
    }

    // The same audit (clocks 6): with Smooth Motion the sound starts about a frame off the
    // picture after every seek or stall, and mpv's default brings it back by an eighth of a
    // percent of speed at most: 13-18 s each time.
    @Test fun smoothMotionSettlesSoonerAfterASeek() {
        val smooth = src.substring(src.indexOf("        if (options.smoothMotion) {\n            // Blends frames")).substringBefore("        } else {")
        assertTrue("opt(\"video-sync-max-audio-change\", SMOOTH_MAX_AUDIO_CHANGE)" in smooth)
        assertEquals("0.5", MpvPlayer.SMOOTH_MAX_AUDIO_CHANGE)
        assertTrue("only with Smooth Motion: nothing is resampled to the display without it", src.indexOf("opt(\"video-sync-max-audio-change\"") == src.lastIndexOf("opt(\"video-sync-max-audio-change\""))
    }

    // Kodi audit R4/D5/D6, decided on the TV's figures (six-area audit, 2026-12-20): a minute
    // within 64 MiB on every device (the TV held 32 MiB, 6 s of a remux; others read four
    // minutes of an episode ahead), the back buffer as before. +31 MB on the TV, measured.
    @Test fun everyDeviceReadsAMinuteAheadWithin64MiB() {
        setBeforeInit("for ((name, value) in readAheadOptions(options.lowRam, sysprop(\"debug.roxy.cachebytes\"), sysprop(\"debug.roxy.cachesecs\"))) opt(name, value)")
        assertEquals(listOf("demuxer-max-bytes" to "64MiB", "demuxer-max-back-bytes" to "16MiB", "cache-secs" to "60"), readAheadOptions(lowRam = true, benchBytes = null, benchSecs = null))
        assertEquals(listOf("demuxer-max-bytes" to "64MiB", "demuxer-max-back-bytes" to "32MiB", "cache-secs" to "60"), readAheadOptions(lowRam = false, benchBytes = null, benchSecs = null))
        assertEquals("the bench switches", listOf("demuxer-max-bytes" to "32MiB", "demuxer-max-back-bytes" to "32MiB", "cache-secs" to "1000"), readAheadOptions(lowRam = false, benchBytes = "32MiB", benchSecs = "1000"))
        setBeforeInit("opt(\"stream-lavf-o\", streamOptions(sysprop(\"debug.roxy.rcvbuf\")))")
        assertEquals("as it was, without the switch", "reconnect_on_network_error=1", streamOptions(null))
        assertEquals("reconnect_on_network_error=1,recv_buffer_size=1048576", streamOptions("1048576"))
        assertEquals("a switch that is no number changes nothing", "reconnect_on_network_error=1", streamOptions("big"))
    }

    // Six-area audit N3 (part 1): a read of a file streamed as it is gives up after 10 s of
    // nothing, and FFmpeg's reconnect opens a fresh connection; mpv's 60 s left a faded Wi-Fi
    // waiting for the server's TCP resends (14.2 s after a 20 s dropout ended; 2.2 s so).
    @Test fun aDirectStreamGivesUpAReadAfterTenSeconds() {
        assertEquals("network-timeout=10", loadfileOptions(software = false, bytesPerSec = 0, http = true, conversion = false))
        assertEquals("a file on the device: none", null, loadfileOptions(software = false, bytesPerSec = 0, http = false, conversion = false))
        // A conversion keeps mpv's 60 s: the server sends nothing until ffmpeg's first bytes.
        assertFalse("network-timeout" in loadfileOptions(software = false, bytesPerSec = 0, http = true, conversion = true).orEmpty())
        val load = src.substring(src.indexOf("    private fun loadPending() {")).substringBefore("\n    }\n")
        assertTrue("loadfileOptions(software, bytesPerSec, http = loadUrl.startsWith(\"http\"), conversion = pendingTranscode)" in load)
        assertTrue("arrayOf(\"loadfile\", loadUrl, \"replace\", \"-1\", perFile)" in load)
    }

    // Six-area audit N9: a conversion was read 64 MiB ahead at the encoder's speed (180 s of a
    // 480p conversion after half a minute), thrown away at every far seek, step down or stop:
    // a minute (123 s of the server's CPU -> 80-90 s in that half minute).
    @Test fun aConversionIsReadAMinuteAhead() {
        assertEquals("cache-secs=60", loadfileOptions(software = false, bytesPerSec = 0, http = true, conversion = true))
        assertFalse("cache-secs" in loadfileOptions(software = false, bytesPerSec = 0, http = true, conversion = false).orEmpty())
        assertEquals("hwdec=no,network-timeout=10", loadfileOptions(software = true, bytesPerSec = 0, http = true, conversion = false))
    }

    // The same audit (clocks 7): mpv is told the display's rate; where the display runs a
    // little off it the cadence breaks every few seconds, and nothing showed the two rates.
    @Test fun theStatsOverlayShowsTheDisplaysRateAsMeasured() {
        assertTrue("estimatedDisplayFps = mpv.now.double(\"estimated-display-fps\")," in src)
        fun stats(measured: Double?, sync: String? = "display-resample", justChanged: Boolean = false) = MpvStats(null, null, null, null, null, null, 23.976, 23.976, 60.0, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            fontLog = emptyList(), estimatedDisplayFps = measured, videoSync = sync, displayJustChanged = justChanged).lines(0.0, 4).first { it.startsWith("fps:") }
        assertTrue(stats(59.94), "display=60.00 (measured 59.940)" in stats(59.94))
        assertTrue("nothing where mpv cannot tell", "display=60.00  avsync" in stats(null))
        // Six-area audit T9: with the sound as the clock mpv's "measured" means nothing, and
        // after the display changed its rate it is a mix of both (38.5 Hz on a 24/120 panel).
        assertTrue("display=60.00  avsync" in stats(59.94, sync = "audio"))
        assertTrue("display=60.00  avsync" in stats(38.5, justChanged = true))
    }

    // Six-area audit T9: what avsync cannot show is said beside it: the sound held back for the
    // display's queue in a display sync, and that the cadence is not measured with the sound
    // as the clock.
    @Test fun theStatsOverlaySaysWhatAvsyncCannotSee() {
        fun sync(v: String?, ms: Int) = MpvStats(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            fontLog = emptyList(), videoSync = v, syncDelayMs = ms).lines(0.0, 4).firstOrNull { it.startsWith("sync:") }
        assertEquals("sync: display-resample  sound held 33 ms for the display's queue (avsync does not see it)", sync("display-resample", 33))
        assertEquals("sync: audio  frames timed by the sound (a 3:2 cadence is not measured here)", sync("audio", 0))
        assertEquals(null, sync(null, 0))
        assertTrue("videoSync = mpv.now.string(\"video-sync\")," in src)
    }
}
