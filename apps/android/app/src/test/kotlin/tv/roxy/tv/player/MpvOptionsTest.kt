package tv.roxy.tv.player

import org.junit.Assert.assertEquals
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

    // The same audit (demux 4 to 6) left the read-ahead and the socket's receive buffer to be
    // measured on the TV and the phone first: bench switches, and nothing changed without them.
    @Test fun whatIsToBeMeasuredOnADeviceFirstHasItsBenchSwitch() {
        setBeforeInit("opt(\"demuxer-max-bytes\", sysprop(\"debug.roxy.cachebytes\") ?: if (options.lowRam) \"32MiB\" else \"64MiB\")")
        setBeforeInit("sysprop(\"debug.roxy.cachesecs\")?.let { opt(\"cache-secs\", it) }")
        setBeforeInit("opt(\"stream-lavf-o\", streamOptions(sysprop(\"debug.roxy.rcvbuf\")))")
        assertEquals("as it was, without the switch", "reconnect_on_network_error=1", streamOptions(null))
        assertEquals("reconnect_on_network_error=1,recv_buffer_size=1048576", streamOptions("1048576"))
        assertEquals("a switch that is no number changes nothing", "reconnect_on_network_error=1", streamOptions("big"))
    }

    // The same audit (clocks 7): mpv is told the display's rate; where the display runs a
    // little off it the cadence breaks every few seconds, and nothing showed the two rates.
    @Test fun theStatsOverlayShowsTheDisplaysRateAsMeasured() {
        assertTrue("estimatedDisplayFps = mpv.now.double(\"estimated-display-fps\")," in src)
        fun stats(measured: Double?) = MpvStats(null, null, null, null, null, null, 23.976, 23.976, 60.0, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            fontLog = emptyList(), estimatedDisplayFps = measured).lines(0.0, 4).first { it.startsWith("fps:") }
        assertTrue(stats(59.94), "display=60.00 (measured 59.940)" in stats(59.94))
        assertTrue("nothing where mpv cannot tell", "display=60.00  avsync" in stats(null))
    }
}
