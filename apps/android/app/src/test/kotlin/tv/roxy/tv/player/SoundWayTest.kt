package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.roxy.tv.api.MediaStream

/**
 * How a track's sound goes out: as it is where the output takes it, decoded where that
 * arrives whole, and encoded once only where surround would otherwise arrive as stereo.
 */
class SoundWayTest {
    // A soundbar on HDMI ARC that lists Dolby Digital and DTS.
    private val soundbar = listOf("ac3", "dts")
    private fun way(codec: String, channels: Int, passthrough: List<String> = soundbar, encode: Boolean = true) =
        Sound.wayFor(Sound.Track(codec, channels), passthrough, encode)

    @Test fun whatTheSoundbarTakesGoesUntouched() {
        assertEquals(SoundWay.Untouched, way("ac3", 6))
        assertEquals(SoundWay.Untouched, way("dts", 6))
        assertEquals("stereo too: it is the track's own sound", SoundWay.Untouched, way("ac3", 2))
        assertEquals("mpv's name in any case", SoundWay.Untouched, way("AC3", 6))
    }

    // Nothing is encoded again that arrives whole when decoded: PCM carries two channels
    // on any output.
    @Test fun stereoIsDecodedAndNeverEncoded() {
        for (codec in listOf("aac", "opus", "eac3", "flac", "vorbis", "truehd", "pcm_s16le")) {
            assertEquals(codec, SoundWay.Decoded, way(codec, 2))
            assertEquals("$codec, mono", SoundWay.Decoded, way(codec, 1))
        }
    }

    // The one case for the encoder: decoded, this would reach the soundbar as stereo.
    @Test fun surroundTheSoundbarDoesNotTakeIsEncodedToDolbyDigital() {
        for (codec in listOf("eac3", "aac", "opus", "flac", "truehd"))
            assertEquals(codec, SoundWay.AsDolbyDigital, way(codec, 6))
        assertEquals("7.1", SoundWay.AsDolbyDigital, way("eac3", 8))
        assertEquals("three channels are more than PCM carries there", SoundWay.AsDolbyDigital, way("aac", 3))
    }

    // An output that takes PCM surround (a receiver), or no soundbar at all: decoded, as before.
    @Test fun whereTheOutputTakesTheDecodedSoundNothingIsEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 6, encode = false))
        assertEquals(SoundWay.Decoded, way("eac3", 6, passthrough = emptyList(), encode = false))
        assertEquals("passthrough there is still passthrough", SoundWay.Untouched, way("ac3", 6, encode = false))
    }

    // The encoder's sound goes out as Dolby Digital: where that cannot be sent (the
    // soundbar does not list it, or it failed on this output), there is nothing to encode for.
    @Test fun withoutAWayForDolbyDigitalNothingIsEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 6, passthrough = listOf("dts")))
        assertEquals(SoundWay.Decoded, way("eac3", 6, passthrough = emptyList()))
    }

    @Test fun noAudioTrackIsNothingToSend() {
        assertEquals(SoundWay.Decoded, Sound.wayFor(null, soundbar, encodeSurround = true))
    }

    @Test fun aTrackWhoseChannelsAreNotKnownIsNotEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 0))
    }

    private fun audio(codec: String, channels: Int, language: String? = null, default: Boolean = false, external: Boolean = false) =
        MediaStream(type = "audio", codec = codec, channels = channels, language = language, isDefault = default, isExternal = external)

    // The track is known before the file is opened, so the sound goes out the right way
    // from its first frame (changed after, mpv opens the sound output a second time).
    @Test fun theTrackAFileOpensOnIsKnownBeforehand() {
        val streams = listOf(
            MediaStream(type = "video", codec = "hevc"),
            audio("opus", 2, "ger", default = true), audio("opus", 2, "jpn"), audio("eac3", 6, "eng"),
            MediaStream(type = "subtitle", codec = "ass", language = "eng"),
        )
        assertEquals("the one asked for, by mpv's number", Sound.Track("opus", 2), Sound.expected(streams, aid = 2, langs = listOf("eng")))
        assertEquals("else mpv's own choice by language", Sound.Track("eac3", 6), Sound.expected(streams, aid = null, langs = listOf("en")))
        assertEquals("in the order of the languages", Sound.Track("opus", 2), Sound.expected(streams, aid = null, langs = listOf("ja", "en")))
        assertEquals("else the default track", Sound.Track("opus", 2), Sound.expected(streams, aid = null, langs = listOf("fra")))
        assertEquals("which need not be the first", Sound.Track("eac3", 6),
            Sound.expected(listOf(audio("aac", 2, "ger"), audio("eac3", 6, "eng", default = true)), aid = null, langs = listOf("fra")))
        assertEquals("else the first", Sound.Track("aac", 6), Sound.expected(listOf(audio("aac", 6), audio("ac3", 2)), aid = null, langs = emptyList()))
        assertNull("a number the file does not have", Sound.expected(streams, aid = 7, langs = listOf("eng")))
        assertNull("no audio", Sound.expected(listOf(MediaStream(type = "video", codec = "hevc")), aid = null, langs = listOf("eng")))
    }
}
