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
    // A soundbar on HDMI ARC that lists Dolby Digital and DTS; PCM reaches it as stereo.
    private val soundbar = SoundOutput(passthrough = listOf("ac3", "dts"), raw = true)
    // A receiver: the same two, and PCM with six or eight channels reaches it unmixed.
    private val receiver51 = soundbar.copy(pcmChannels = 6)
    private val receiver71 = soundbar.copy(pcmChannels = 8)
    private val speakers = SoundOutput()

    private fun way(codec: String, channels: Int, out: SoundOutput = soundbar, profile: String? = null) =
        Sound.wayFor(Sound.Track(codec, channels, profile), out)

    @Test fun whatTheSoundbarTakesGoesUntouched() {
        assertEquals(SoundWay.Untouched, way("ac3", 6))
        assertEquals(SoundWay.Untouched, way("dts", 6))
        assertEquals("stereo too: it is the track's own sound", SoundWay.Untouched, way("ac3", 2))
        assertEquals("mpv's name in any case", SoundWay.Untouched, way("AC3", 6))
        assertEquals("DTS with what is part of its core", SoundWay.Untouched, way("dts", 6, profile = "DTS-ES"))
        assertEquals("on a receiver too: it decodes the track itself", SoundWay.Untouched, way("dts", 6, receiver51))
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

    // An output that PCM surround reaches unmixed (a receiver), or no soundbar at all:
    // decoded, as before.
    @Test fun whereTheOutputTakesTheDecodedSoundNothingIsEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 6, receiver51))
        assertEquals(SoundWay.Decoded, way("eac3", 6, speakers))
        assertEquals("passthrough there is still passthrough", SoundWay.Untouched, way("ac3", 6, receiver51))
    }

    // A receiver that takes 5.1 as PCM is not one that takes 7.1: a 7.1 track is still
    // decoded for it (PCM in 5.1 is more of it than Dolby Digital in 5.1), and mpv is told
    // the layouts the output takes, so it mixes 7.1 down to 5.1 itself. Handed all eight
    // channels, the device would mix them to stereo.
    @Test fun aReceiversChannelsAreCountedNotAssumed() {
        assertEquals(SoundWay.Decoded, way("truehd", 8, receiver51))
        assertEquals(SoundWay.Decoded, way("truehd", 8, receiver71))
        assertEquals("5.1,stereo", Sound.channelsFor(receiver51))
        assertEquals("7.1,5.1,stereo", Sound.channelsFor(receiver71))
        assertEquals("no such output: mpv's own choice, as before", "auto-safe", Sound.channelsFor(soundbar))
        assertEquals("auto-safe", Sound.channelsFor(speakers))
    }

    // The encoder's sound goes out as Dolby Digital: where that cannot be sent (the
    // soundbar does not list it, or it failed on this output), there is nothing to encode for.
    @Test fun withoutAWayForDolbyDigitalNothingIsEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 6, soundbar.copy(passthrough = listOf("dts"))))
        assertEquals(SoundWay.Decoded, way("eac3", 6, soundbar.copy(passthrough = emptyList())))
    }

    // DTS-HD is DTS with more beside its core, and sent as DTS only the lossy core arrives.
    // So it goes that way only where the whole of it, decoded, would arrive as less: as
    // surround to an output that carries PCM as stereo.
    @Test fun dtsHdIsSentAsItsCoreOnlyWhereThatIsTheMostThatArrives() {
        assertEquals("surround, to the soundbar: the core's 5.1 beats stereo", SoundWay.Core, way("dts", 6, profile = "DTS-HD MA"))
        assertEquals(SoundWay.Core, way("dts", 8, profile = "DTS-HD HRA"))
        assertEquals("stereo: decoded, all of it arrives anywhere", SoundWay.Decoded, way("dts", 2, profile = "DTS-HD MA"))
        assertEquals("surround, to a receiver that takes PCM: decoded, all of it arrives", SoundWay.Decoded, way("dts", 6, receiver51, "DTS-HD MA"))
        assertEquals(SoundWay.Decoded, way("dts", 8, receiver51, "DTS-HD MA"))
        assertEquals("a profile that is not known is not taken for DTS-HD", SoundWay.Untouched, way("dts", 6))
        assertEquals("DTS Express has no core to send", SoundWay.AsDolbyDigital, way("dts", 6, profile = "DTS Express"))
        assertEquals(SoundWay.Decoded, way("dts", 2, profile = "DTS Express"))
    }

    // mpv passes a codec on its `audio-spdif` list through whatever the app thinks: a track
    // that is decoded although the output takes its codec has to be taken off that list.
    @Test fun aTrackThatIsDecodedIsTakenOffMpvsPassthroughList() {
        fun list(codec: String, channels: Int, out: SoundOutput, profile: String? = null): List<String> {
            val track = Sound.Track(codec, channels, profile)
            return Sound.passthroughFor(track, Sound.wayFor(track, out), out)
        }
        assertEquals(listOf("ac3"), list("dts", 2, soundbar, "DTS-HD MA"))
        assertEquals(listOf("ac3"), list("dts", 6, receiver51, "DTS-HD MA"))
        assertEquals("sent as its core: it stays", listOf("ac3", "dts"), list("dts", 6, soundbar, "DTS-HD MA"))
        assertEquals("untouched: it stays", listOf("ac3", "dts"), list("ac3", 6, soundbar))
        assertEquals("another codec's track changes nothing", listOf("ac3", "dts"), list("eac3", 6, soundbar))
        assertEquals(listOf("ac3", "dts"), Sound.passthroughFor(null, SoundWay.Decoded, soundbar))
    }

    @Test fun theLogSaysWhatArrives() {
        fun said(codec: String, channels: Int, out: SoundOutput, profile: String? = null): String {
            val track = Sound.Track(codec, channels, profile)
            return Sound.describe(track, Sound.wayFor(track, out))
        }
        assertEquals("ac3, 6 channels: untouched", said("ac3", 6, soundbar))
        assertEquals("dts DTS-HD MA, 6 channels: its DTS core, untouched (the rest of it does not fit the output)", said("dts", 6, soundbar, "DTS-HD MA"))
        assertEquals("dts DTS-HD MA, 6 channels: decoded", said("dts", 6, receiver51, "DTS-HD MA"))
        assertEquals("eac3, 6 channels: decoded, then encoded to Dolby Digital", said("eac3", 6, soundbar))
        assertEquals("no audio track", Sound.describe(null, SoundWay.Decoded))
    }

    @Test fun noAudioTrackIsNothingToSend() {
        assertEquals(SoundWay.Decoded, Sound.wayFor(null, soundbar))
    }

    @Test fun aTrackWhoseChannelsAreNotKnownIsNotEncoded() {
        assertEquals(SoundWay.Decoded, way("eac3", 0))
    }

    private fun audio(codec: String, channels: Int, language: String? = null, default: Boolean = false, external: Boolean = false, profile: String? = null) =
        MediaStream(type = "audio", codec = codec, channels = channels, language = language, isDefault = default, isExternal = external, profile = profile)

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
        assertEquals("with its profile, which mpv learns only from the first packets", Sound.Track("dts", 6, "DTS-HD MA"),
            Sound.expected(listOf(audio("dts", 6, "eng", profile = "DTS-HD MA")), aid = 1, langs = emptyList()))
    }

    // All of a file's tracks, by mpv's numbers: what the player looks a track up in when the
    // viewer changes to it.
    @Test fun aFilesTracksAreListedAsMpvNumbersThem() {
        val streams = listOf(MediaStream(type = "video", codec = "h264"), audio("dts", 6, "eng", profile = "DTS-HD MA"),
            MediaStream(type = "subtitle", codec = "subrip"), audio("ac3", 2, "eng"))
        assertEquals(listOf(Sound.Track("dts", 6, "DTS-HD MA"), Sound.Track("ac3", 2)), Sound.tracks(streams))
    }

    // A reconnect, a reload, the same transcode from another place: the file that was
    // playing, whose track is known. Another file's is not.
    @Test fun theSameFileAgainIsToldFromAnother() {
        assertEquals(true, Sound.sameFile("http://roxy/v1/stream/a", "http://roxy/v1/stream/a"))
        assertEquals(true, Sound.sameFile("http://roxy/v1/sources/a/transcode?start=300&mt=x", "http://roxy/v1/sources/a/transcode?start=20&mt=y"))
        assertEquals(false, Sound.sameFile("http://roxy/v1/stream/b", "http://roxy/v1/stream/a"))
        assertEquals("a transcode of the file is not the file", false, Sound.sameFile("http://roxy/v1/sources/a/transcode?start=0", "http://roxy/v1/stream/a"))
        assertEquals("the first file of a player", false, Sound.sameFile("http://roxy/v1/stream/a", null))
    }
}
