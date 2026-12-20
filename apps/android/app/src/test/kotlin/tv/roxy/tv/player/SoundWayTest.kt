package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MediaStream
import java.io.File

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
        assertEquals("no such output: mpv's own choice, as before, until a track says otherwise", "auto-safe", Sound.channelsFor(soundbar))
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

    // An unmixed output that was found for 48 kHz says nothing of other rates: a track at a
    // rate it takes goes out at its own, any other is resampled to one that is known to
    // arrive. Nothing else is ever resampled for this.
    @Test fun decodedSurroundGoesOutAtARateTheOutputTakes() {
        val out = receiver51.copy(pcmRates = setOf(44_100, 48_000))
        fun rate(codec: String, channels: Int, rate: Int, o: SoundOutput = out, profile: String? = null): Int {
            val track = Sound.Track(codec, channels, profile, rate)
            return Sound.rateFor(track, Sound.wayFor(track, o), o)
        }
        assertEquals("its own rate, which the output takes", 0, rate("flac", 6, 44_100))
        assertEquals(0, rate("eac3", 6, 48_000))
        assertEquals("96 kHz is not a rate this output takes: to 48", 48_000, rate("flac", 6, 96_000))
        assertEquals("a rate that is not known is not trusted", 48_000, rate("aac", 6, 0))
        assertEquals("an output that takes 96 only", 96_000, rate("flac", 6, 48_000, receiver51.copy(pcmRates = setOf(96_000))))
        assertEquals("stereo goes through any output as it is", 0, rate("flac", 2, 96_000))
        assertEquals("passthrough is not PCM", 0, rate("ac3", 6, 44_100))
        assertEquals("at any rate: its frames go out as they are", 0, rate("ac3", 6, 32_000))
        assertEquals("rates without an unmixed output for surround mean nothing", 0,
            rate("flac", 6, 96_000, SoundOutput(pcmChannels = 0, pcmRates = setOf(48_000))))
        assertEquals("nor is what is encoded", 0, rate("eac3", 6, 96_000, soundbar))
        assertEquals("no unmixed output: mpv's own choice, as before", 0, rate("flac", 6, 96_000, speakers))
        assertEquals("DTS-HD decoded for a receiver is PCM like any other", 48_000, rate("dts", 6, 96_000, out, "DTS-HD MA"))
        assertEquals(0, Sound.rateFor(null, SoundWay.Decoded, out))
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
        assertEquals("with its profile, which mpv learns only from the first packets, and its rate", Sound.Track("dts", 6, "DTS-HD MA", 48_000),
            Sound.expected(listOf(audio("dts", 6, "eng", profile = "DTS-HD MA").copy(sampleRate = 48_000)), aid = 1, langs = emptyList()))
    }

    // All of a file's tracks, by mpv's numbers: what the player looks a track up in when the
    // viewer changes to it.
    @Test fun aFilesTracksAreListedAsMpvNumbersThem() {
        val streams = listOf(MediaStream(type = "video", codec = "h264"), audio("dts", 6, "eng", profile = "DTS-HD MA"),
            MediaStream(type = "subtitle", codec = "subrip"), audio("ac3", 2, "eng"))
        assertEquals(listOf(Sound.Track("dts", 6, "DTS-HD MA"), Sound.Track("ac3", 2)), Sound.tracks(streams))
        assertEquals(listOf(Sound.Track("flac", 6, null, 96_000)), Sound.tracks(listOf(audio("flac", 6).copy(sampleRate = 96_000))))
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

    // Kodi audit K3: a Dolby Digital or DTS stream cannot be stretched, so at another speed
    // mpv drops whole frames of it (1.5x: 51 in 3 s, a third) or repeats them (0.75x), and
    // the soundbar's sound is chopped. Kodi never passes through at another speed. Decoded,
    // the sound is stretched as any decoded sound is; at 1 it goes back to its way.
    @Test fun aTrackPlayedFasterOrSlowerIsDecoded() {
        for (speed in listOf(0.5, 0.75, 1.25, 1.5, 2.0)) {
            assertEquals("ac3 at $speed", SoundWay.Decoded, Sound.wayFor(Sound.Track("ac3", 6), soundbar, speed))
            assertEquals("encoded opus 5.1 at $speed", SoundWay.Decoded, Sound.wayFor(Sound.Track("opus", 6), soundbar, speed))
            assertEquals("a DTS core at $speed", SoundWay.Decoded, Sound.wayFor(Sound.Track("dts", 6, "DTS-HD MA"), soundbar, speed))
        }
        assertEquals("at its own speed again", SoundWay.Untouched, Sound.wayFor(Sound.Track("ac3", 6), soundbar, 1.0))
        assertEquals(SoundWay.AsDolbyDigital, Sound.wayFor(Sound.Track("opus", 6), soundbar, 1.0))
        // Decoded, mpv is told not to pass its codec through, and nothing is encoded.
        val ac3 = Sound.Track("ac3", 6)
        assertEquals(listOf("dts"), Sound.passthroughFor(ac3, Sound.wayFor(ac3, soundbar, 1.5), soundbar))
        val opus = Sound.Track("opus", 6)
        assertEquals("", Sound.filtersFor(opus, Sound.wayFor(opus, soundbar, 1.5), soundbar, limiter = false))
    }

    // Kodi audit K12: Smooth Motion blends frames to the display by resampling the sound,
    // which mpv cannot do to a passthrough stream: it turned display sync off for one (and
    // the blending with it), silently, for every track sent to the soundbar. For those the
    // display keeps the clock by dropping or repeating frames, and the blending stays.
    @Test fun smoothMotionKeepsItsBlendingWithAPassthroughStream() {
        assertEquals("display-resample", Sound.videoSyncFor(SoundWay.Decoded, smooth = true))
        for (way in listOf(SoundWay.Untouched, SoundWay.Core, SoundWay.AsDolbyDigital))
            assertEquals("$way", "display-vdrop", Sound.videoSyncFor(way, smooth = true))
        for (way in SoundWay.entries) assertEquals("Smooth Motion off: $way", "audio", Sound.videoSyncFor(way, smooth = false))
    }

    // Kodi audit K11: mpv folds 7.1 to 5.1 for the Dolby Digital encoder and for an output
    // that takes 5.1 but not 7.1 unmixed, by summing the back and side channels: +3.6 dBFS
    // from a -1 dBFS tone in both. Folded first and then held by the server's limiter.
    @Test fun aFoldOfMoreThanSixChannelsIsHeldUnderFullScale() {
        val fold = "format=channels=5.1,lavfi=[alimiter=limit=0.891251:level=false:latency=true]"
        val seven = Sound.Track("eac3", 8)
        assertEquals("$fold,${Sound.ENCODE_FILTER}", Sound.filtersFor(seven, SoundWay.AsDolbyDigital, soundbar, limiter = true))
        assertEquals("decoded for an output that takes 5.1 unmixed", fold, Sound.filtersFor(Sound.Track("truehd", 8), SoundWay.Decoded, receiver51, limiter = true))
        assertEquals("not for one that takes 7.1", "", Sound.filtersFor(Sound.Track("truehd", 8), SoundWay.Decoded, receiver71, limiter = true))
        assertEquals("for one that takes stereo it is folded to stereo (see surroundToAStereoOutputIsFoldedHereUnderFullScale)",
            "format=channels=stereo,lavfi=[${Sound.LIMITER}]", Sound.filtersFor(Sound.Track("truehd", 8), SoundWay.Decoded, speakers, limiter = true))
        assertEquals("5.1 is not folded", Sound.ENCODE_FILTER, Sound.filtersFor(Sound.Track("eac3", 6), SoundWay.AsDolbyDigital, soundbar, limiter = true))
        assertEquals("a bench chain stays first", "x,$fold,${Sound.ENCODE_FILTER}", Sound.filtersFor(seven, SoundWay.AsDolbyDigital, soundbar, limiter = true, bench = "x"))
        // A library without FFmpeg's limiter could not open that chain: the track would
        // have no sound. Only the fold mpv makes itself then, as before.
        assertEquals(Sound.ENCODE_FILTER, Sound.filtersFor(seven, SoundWay.AsDolbyDigital, soundbar, limiter = false))
        assertTrue("the server's own limiter", Sound.LIMITER in File("../../../server/internal/transcode/transcode.go").readText())
    }

    // Kodi audit 2026-12-19 (audio 2): surround handed to an output that takes stereo was
    // folded by Android, which sums the channels as they are: 23 of the library's 69 surround
    // titles went over full scale in ten minutes each, by up to +6.0 dBFS (Spider-Man, AAC
    // 5.1), and were cut off there. Folded by mpv and held by the server's limiter: -1.00 dBFS,
    // the loudness within 0.4 dB.
    @Test fun surroundToAStereoOutputIsFoldedHereUnderFullScale() {
        val fold = "format=channels=stereo,lavfi=[alimiter=limit=0.891251:level=false:latency=true]"
        for (track in listOf(Sound.Track("aac", 6), Sound.Track("eac3", 6), Sound.Track("opus", 6), Sound.Track("truehd", 8), Sound.Track("flac", 3))) {
            // A phone's speaker, Bluetooth, a TV's own speakers.
            assertEquals(SoundWay.Decoded, Sound.wayFor(track, speakers))
            assertEquals("${track.codec} ${track.channels}", "stereo", Sound.channelsFor(speakers, track, SoundWay.Decoded))
            assertEquals("${track.codec} ${track.channels}", fold, Sound.filtersFor(track, SoundWay.Decoded, speakers, limiter = true))
            assertTrue(Sound.foldsToStereo(track, SoundWay.Decoded, speakers))
        }
        // The soundbar's output with its surround decoded after all (another speed, a refused stream): PCM arrives there as stereo.
        val fast = Sound.wayFor(Sound.Track("eac3", 6), soundbar, 1.5)
        assertEquals(SoundWay.Decoded, fast)
        assertEquals("stereo", Sound.channelsFor(soundbar, Sound.Track("eac3", 6), fast))
        assertEquals(fold, Sound.filtersFor(Sound.Track("eac3", 6), fast, soundbar, limiter = true))
        // A bench chain stays first.
        assertEquals("x,$fold", Sound.filtersFor(Sound.Track("aac", 6), SoundWay.Decoded, speakers, limiter = true, bench = "x"))
    }

    @Test fun everythingElseGoesOutAsItDid() {
        // Stereo and mono are the device's, at its own level (mpv would put mono 3 dB down on each side).
        for (track in listOf(Sound.Track("aac", 2), Sound.Track("opus", 1), Sound.Track("flac", 2))) {
            assertEquals("auto-safe", Sound.channelsFor(speakers, track, SoundWay.Decoded))
            assertEquals("", Sound.filtersFor(track, SoundWay.Decoded, speakers, limiter = true))
        }
        // A track not known yet (a conversion, a play without the server's list).
        assertEquals("auto-safe", Sound.channelsFor(speakers, null, SoundWay.Decoded))
        assertEquals("auto-safe", Sound.channelsFor(speakers, Sound.Track("aac", 0), SoundWay.Decoded))
        // The soundbar's ways that send a stream: untouched, the core, encoded to Dolby Digital.
        assertEquals("auto-safe", Sound.channelsFor(soundbar, Sound.Track("ac3", 6), SoundWay.Untouched))
        assertEquals("", Sound.filtersFor(Sound.Track("ac3", 6), SoundWay.Untouched, soundbar, limiter = true))
        assertEquals("", Sound.filtersFor(Sound.Track("dts", 6, "DTS-HD MA"), SoundWay.Core, soundbar, limiter = true))
        assertEquals("auto-safe", Sound.channelsFor(soundbar, Sound.Track("eac3", 6), SoundWay.AsDolbyDigital))
        assertEquals(Sound.ENCODE_FILTER, Sound.filtersFor(Sound.Track("eac3", 6), SoundWay.AsDolbyDigital, soundbar, limiter = true))
        // An output that takes the surround unmixed gets it unmixed.
        assertEquals("5.1,stereo", Sound.channelsFor(receiver51, Sound.Track("flac", 6), SoundWay.Decoded))
        assertEquals("", Sound.filtersFor(Sound.Track("flac", 6), SoundWay.Decoded, receiver51, limiter = true))
        assertEquals("7.1,5.1,stereo", Sound.channelsFor(receiver71, Sound.Track("truehd", 8), SoundWay.Decoded))
        // A library without the limiter folds nothing itself: Android's fold, as before.
        assertEquals("", Sound.filtersFor(Sound.Track("aac", 6), SoundWay.Decoded, speakers, limiter = false))
        assertTrue("the library has it", Libmpv.HAS_LIMITER)
    }

    // Kodi audit 2026-12-19 (audio 6): the soundbar's own decoder turns an AC-3 track down by
    // what its dialogue level says, mpv's does not: a Teen Titans episode at dialnorm -25 was
    // 6 dB louder the moment it was decoded here (played at 1.25x, or after a refused
    // passthrough) and dropped back when passed through again. 70 of the 128 AC-3 tracks.
    @Test fun anAc3TrackDecodedOnASoundbarKeepsTheSoundbarsLevel() {
        val ac3 = Sound.Track("ac3", 6)
        val fast = Sound.wayFor(ac3, soundbar, 1.25)
        assertEquals(SoundWay.Decoded, fast)
        assertEquals("target_level=-31", Sound.decoderOptionsFor(ac3, fast, takesAc3 = true))
        assertEquals("stereo too", "target_level=-31", Sound.decoderOptionsFor(Sound.Track("ac3", 2), SoundWay.Decoded, takesAc3 = true))
        // Passed through, the soundbar does it itself.
        assertEquals("", Sound.decoderOptionsFor(ac3, SoundWay.Untouched, takesAc3 = true))
        // What never reaches the soundbar's decoder is as it was recorded.
        for (other in listOf(Sound.Track("eac3", 6), Sound.Track("aac", 2), Sound.Track("opus", 6), Sound.Track("dts", 6)))
            assertEquals(other.codec, "", Sound.decoderOptionsFor(other, SoundWay.Decoded, takesAc3 = true))
        assertEquals("encoded to Dolby Digital", "", Sound.decoderOptionsFor(Sound.Track("eac3", 6), SoundWay.AsDolbyDigital, takesAc3 = true))
        // An output that decodes nothing itself (a phone, the TV's speakers, passthrough off).
        assertEquals("", Sound.decoderOptionsFor(ac3, SoundWay.Decoded, takesAc3 = false))
        assertEquals("", Sound.decoderOptionsFor(null, SoundWay.Decoded, takesAc3 = true))
    }

    @Test fun thePlayerSetsBothBeforeTheSoundIsOpened() {
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        val setSound = mpv.substring(mpv.indexOf("    private fun setSound(")).substringBefore("\n    }\n")
        assertTrue("val channels = Sound.channelsFor(out, track, way)" in setSound)
        assertTrue("mpv.setPropertyString(\"audio-channels\", channels)" in setSound)
        assertTrue("the soundbar's level by what the output is found to take", "val decoder = Sound.decoderOptionsFor(track, way, \"ac3\" in output.passthrough)" in setSound)
        val level = setSound.indexOf("mpv.setPropertyString(\"ad-lavc-o\", decoder)")
        assertTrue("the decoder's option before the change that opens the decoder again", level in 0 until setSound.indexOf("mpv.setPropertyString(\"audio-spdif\""))
        assertTrue("nothing is set when nothing changed", "af == afSet && channels == channelsSet && decoder == decoderSet" in setSound)
        assertTrue("a new output starts from its own layouts", "channelsSet = Sound.channelsFor(now)" in mpv.substring(mpv.indexOf("fun soundOutputChanged(")).substringBefore("\n    }\n"))
        // The library's AC-3 decoder has the option (a decoder without it would only log that it has not).
        val aar = Regex("""implementation\(files\("(libs/libmpv-roxy-[^"]+\.aar)"\)\)""").find(File("build.gradle.kts").readText())!!.groupValues[1].let(::File)
        java.util.zip.ZipFile(aar).use { zip ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
                val lib = zip.getInputStream(zip.getEntry("jni/$abi/libavcodec.so")).readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("$abi: FFmpeg's AC-3 decoder takes target_level", "target level in -dBFS" in lib)
            }
        }
    }

    // Kodi audit K5: a passthrough the output refused is decoded by mpv for the rest of the
    // file while the way still says untouched; what the output has open tells.
    @Test fun whatTheOutputHasOpenIsComparedWithTheWay() {
        assertEquals(true, Sound.outputMatches(SoundWay.Untouched, "spdif-ac3"))
        assertEquals(true, Sound.outputMatches(SoundWay.AsDolbyDigital, "spdif-ac3"))
        assertEquals(true, Sound.outputMatches(SoundWay.Core, "spdif-dts"))
        assertEquals("refused: decoded", false, Sound.outputMatches(SoundWay.Untouched, "floatp"))
        assertEquals(false, Sound.outputMatches(SoundWay.AsDolbyDigital, "s16"))
        assertEquals(true, Sound.outputMatches(SoundWay.Decoded, "floatp"))
        assertNull("nothing open yet", Sound.outputMatches(SoundWay.Untouched, ""))
        assertNull(Sound.outputMatches(SoundWay.Untouched, null))
    }
}
