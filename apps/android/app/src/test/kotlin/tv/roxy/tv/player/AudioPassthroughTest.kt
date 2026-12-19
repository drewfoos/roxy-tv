package tv.roxy.tv.player

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.player.AudioPassthrough.Found

/** What is passed through to a soundbar, from what the device says of its sound outputs. */
class AudioPassthroughTest {
    private val ac3 = AudioFormat.ENCODING_AC3
    private val dts = AudioFormat.ENCODING_DTS
    private val pcm = AudioFormat.ENCODING_PCM_16BIT
    private fun names(advertised: Set<Int>, carrier: Boolean, direct: Set<Int> = emptySet()) =
        AudioPassthrough.passable(advertised, carrier) { it.encoding in direct }.map { it.mpv }

    // The living-room television, 2026-12-07: its soundbar lists Dolby Digital and DTS, and
    // its audio system has outputs for those formats' own frames only. An IEC 61937 stream
    // was refused when opened (AudioFlinger -38), so there the frames themselves are sent.
    @Test fun withoutAnIec61937OutputTheFramesThemselvesAreSent() {
        val found = Found(soundbar = true, carrier = false, formats = AudioPassthrough.passable(setOf(pcm, ac3, dts), carrier = false) { it.encoding in setOf(ac3, dts) })
        assertEquals(listOf("ac3", "dts"), found.formats.map { it.mpv })
        assertEquals(true, found.raw)
        assertEquals("only what the audio system has a raw output for", listOf("dts"), names(setOf(pcm, ac3, dts), carrier = false, direct = setOf(dts)))
        assertEquals("and only what the soundbar lists", listOf("ac3"), names(setOf(pcm, ac3), carrier = false, direct = setOf(ac3, dts)))
    }

    @Test fun withNoWayToSendItNothingIsPassedThrough() {
        assertEquals(emptyList<String>(), names(setOf(pcm, ac3, dts), carrier = false))
        assertEquals(emptyList<String>(), names(emptySet(), carrier = false))
        assertEquals(false, Found(soundbar = true, carrier = false, formats = emptyList()).raw)
    }

    // With an IEC 61937 output the stream is what is sent, as before: never raw frames.
    @Test fun anIec61937OutputIsUsedWhenThereIsOne() {
        assertEquals(false, Found(soundbar = true, carrier = true, formats = AudioPassthrough.candidates).raw)
        assertEquals("", AudioPassthrough.outputKeyEnd(raw = false))
        // A failure is remembered apart for each way of sending.
        assertEquals("|raw", AudioPassthrough.outputKeyEnd(raw = true))
    }

    @Test fun withOneWhatTheSoundbarListsIsPassedThrough() {
        assertEquals(listOf("ac3", "dts"), names(setOf(pcm, ac3, dts, AudioFormat.ENCODING_IEC61937), carrier = true))
        assertEquals(listOf("ac3"), names(setOf(pcm, ac3), carrier = true))
        assertEquals("a list without them is the soundbar's answer", emptyList<String>(), names(setOf(pcm), carrier = true, direct = setOf(ac3, dts)))
    }

    // E-AC3, TrueHD and DTS-HD are never offered: the player's sound output cannot carry them.
    @Test fun onlyWhatThePlayerCanCarryIsOffered() {
        val all = setOf(pcm, ac3, dts, AudioFormat.ENCODING_E_AC3, AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_DTS_HD)
        assertEquals(listOf("ac3", "dts"), names(all, carrier = true))
    }

    @Test fun anOutputThatListsNothingIsAskedFormatByFormat() {
        assertEquals(listOf("dts"), names(emptySet(), carrier = true, direct = setOf(dts)))
        assertEquals(emptyList<String>(), names(emptySet(), carrier = true))
    }

    // Decoded surround reaches an output whole only if the sink takes PCM with that many
    // channels AND the way there is not mixed. A sink's list alone says nothing of the way:
    // the living-room television has one stereo mixer before HDMI ARC.
    @Test fun pcmSurroundNeedsTheSinksWordAndAnUnmixedWayThere() {
        assertEquals(6, AudioPassthrough.pcmChannels(setOf(2, 6)) { true })
        assertEquals("the sink lists it, the device mixes: not surround", 0, AudioPassthrough.pcmChannels(setOf(2, 6, 8)) { false })
        assertEquals("the device has the output, the sink does not list it", 0, AudioPassthrough.pcmChannels(setOf(2)) { true })
        assertEquals(0, AudioPassthrough.pcmChannels(emptySet()) { true })
    }

    // A receiver that takes 5.1 is not one that takes 7.1.
    @Test fun aReceiversChannelsAreCounted() {
        assertEquals(8, AudioPassthrough.pcmChannels(setOf(2, 6, 8)) { true })
        assertEquals("eight listed, an output for six only", 6, AudioPassthrough.pcmChannels(setOf(2, 6, 8)) { it == 6 })
        assertEquals("a sink that lists eight takes six", 6, AudioPassthrough.pcmChannels(setOf(2, 8)) { it == 6 })
        assertEquals(6, AudioPassthrough.pcmChannels(setOf(2, 6)) { true })
    }

    // The channel counts a sink lists belong to a format. A soundbar on HDMI ARC lists six
    // for Dolby Digital and two for PCM: taken together they read as "PCM, six channels".
    @Test fun aSinksChannelsBelongToTheFormatTheyAreListedFor() {
        val soundbar = listOf(AudioPassthrough.Profile(pcm, setOf(2)), AudioPassthrough.Profile(ac3, setOf(1, 2, 6)), AudioPassthrough.Profile(dts, setOf(2, 6)))
        assertEquals(setOf(2), AudioPassthrough.pcmChannelCounts(soundbar))
        val receiver = listOf(AudioPassthrough.Profile(pcm, setOf(2, 6, 8)), AudioPassthrough.Profile(AudioFormat.ENCODING_PCM_FLOAT, setOf(2)), AudioPassthrough.Profile(ac3, setOf(6)))
        assertEquals(setOf(2, 6, 8), AudioPassthrough.pcmChannelCounts(receiver))
        assertEquals("a sink that lists no PCM has not said", emptySet<Int>(), AudioPassthrough.pcmChannelCounts(listOf(AudioPassthrough.Profile(ac3, setOf(6)))))
    }

    // What the player is told of the output, and when surround is encoded for it.
    @Test fun surroundIsEncodedOnlyWhereTheOutputDoesNotTakeItDecoded() {
        val both = AudioPassthrough.candidates
        assertEquals(true, Found(soundbar = true, carrier = false, formats = both).encodeSurround)
        assertEquals(false, Found(soundbar = true, carrier = true, formats = both, pcmChannels = 6).encodeSurround)
        assertEquals("no way for Dolby Digital: nothing to encode for", false,
            Found(soundbar = true, carrier = true, formats = both.filter { it.mpv == "dts" }).encodeSurround)
        assertEquals(false, Found(soundbar = false, carrier = false, formats = emptyList()).encodeSurround)
        assertEquals(SoundOutput(passthrough = listOf("ac3", "dts"), raw = true, pcmChannels = 0, pcmFloat = true, key = "arc|raw", about = "a soundbar"),
            Found(soundbar = true, carrier = false, formats = both, key = "arc", about = "a soundbar").output())
        assertEquals(SoundOutput(passthrough = listOf("ac3", "dts"), raw = false, pcmChannels = 8, pcmFloat = false, pcmRates = setOf(48_000, 96_000), key = "hdmi"),
            Found(soundbar = true, carrier = true, formats = both, pcmChannels = 8, pcmFloat = false, pcmRates = setOf(48_000, 96_000), key = "hdmi").output())
        assertEquals("nothing passed through: nothing to remember of the output", "", Found(soundbar = true, carrier = true, formats = emptyList(), key = "hdmi").output().key)
    }

    // A review, 2026-12-07: what an output takes was asked of every HDMI output that is
    // plugged in, together. A soundbar that is plugged in while the television plays on its
    // own speakers is not where the sound goes; nor are two outputs one.
    @Test fun onlyTheOutputSoundGoesToIsAsked() {
        assertEquals("the soundbar, in use", listOf(7), AudioPassthrough.routedSinks(hdmi = listOf(7), routed = listOf(7)))
        assertEquals("plugged in, but sound goes to the speakers", emptyList<Int>(), AudioPassthrough.routedSinks(hdmi = listOf(7), routed = listOf(2)))
        assertEquals("two HDMI outputs, one in use", listOf(9), AudioPassthrough.routedSinks(hdmi = listOf(7, 9), routed = listOf(9, 2)))
        assertEquals("before Android 13 the device does not tell: all of them, as before", listOf(7, 9), AudioPassthrough.routedSinks(hdmi = listOf(7, 9), routed = null))
    }

    // The same review: before Android 12 a sink's encodings and channel counts come as two
    // lists. What the HDMI plug itself reported (the most channels of PCM) is exact there.
    @Test fun olderAndroidUsesWhatTheHdmiPlugReported() {
        val legacy = listOf(AudioPassthrough.Profile(pcm, setOf(2, 6)), AudioPassthrough.Profile(ac3, setOf(2, 6)))
        assertEquals("the plug's own word", setOf(2), AudioPassthrough.listedPcmChannels(profiles = null, plugMax = 2, legacy = legacy))
        assertEquals(setOf(8), AudioPassthrough.listedPcmChannels(profiles = null, plugMax = 8, legacy = legacy))
        assertEquals("no such report: the two lists together, as the best there is", setOf(2, 6), AudioPassthrough.listedPcmChannels(profiles = null, plugMax = null, legacy = legacy))
        assertEquals("profiles, where the Android version has them, before anything else", setOf(2),
            AudioPassthrough.listedPcmChannels(profiles = listOf(AudioPassthrough.Profile(pcm, setOf(2)), AudioPassthrough.Profile(ac3, setOf(6))), plugMax = 8, legacy = legacy))
    }

    // The same review: an unmixed output that takes 5.1 at 48 kHz says nothing of 44.1 or 96.
    @Test fun pcmRatesAreAskedOneByOne() {
        assertEquals(setOf(44_100, 48_000), AudioPassthrough.pcmRates { it <= 48_000 })
        assertEquals(setOf(48_000, 96_000, 192_000), AudioPassthrough.pcmRates { it % 48_000 == 0 })
        assertEquals(emptySet<Int>(), AudioPassthrough.pcmRates { false })
    }

    // The line the diagnostics panel and the setting show: which output, what it takes.
    @Test fun theOutputIsSaidInOneLine() {
        val both = AudioPassthrough.candidates
        assertEquals("HDMI ARC \"Bar\": takes Dolby Digital, DTS as raw frames; PCM surround: no (it lists no PCM channels)",
            AudioPassthrough.about("HDMI ARC \"Bar\"", true, both, carrier = false, listed = emptySet(), pcm = 0, rates = emptySet()))
        assertEquals("HDMI \"AVR\": takes Dolby Digital, DTS as an IEC 61937 stream; PCM surround: 8 channels unmixed at 44.1 kHz/48 kHz/96 kHz",
            AudioPassthrough.about("HDMI \"AVR\"", true, both, carrier = true, listed = setOf(2, 6, 8), pcm = 8, rates = setOf(48_000, 44_100, 96_000)))
        assertEquals("HDMI: takes neither Dolby Digital nor DTS from the player; PCM surround: no (it lists PCM with 2/6 channels, but the device has no unmixed way there)",
            AudioPassthrough.about("HDMI", true, emptyList(), carrier = false, listed = setOf(2, 6), pcm = 0, rates = emptySet()))
        assertEquals(true, AudioPassthrough.about("HDMI", false, both, true, emptySet(), 0, emptySet()).contains("where sound goes is not told by this Android"))
    }

    @Test fun theSettingSaysWhatAutoComesTo() {
        val both = AudioPassthrough.candidates
        assertEquals("Auto (no soundbar found)", AudioPassthrough.autoLabel(Found(soundbar = false, carrier = false, formats = emptyList())))
        assertEquals("Auto (not possible on this device)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = false, formats = emptyList())))
        assertEquals("Auto (nothing the soundbar takes)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = emptyList())))
        assertEquals("Auto (Dolby Digital, DTS; other surround as Dolby Digital)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = both)))
        assertEquals("Auto (Dolby Digital, DTS)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = both, pcmChannels = 6)))
    }

    // Kodi audit K5: a codec whose passthrough failed is decoded, and the setting still said
    // "Auto (Dolby Digital, DTS)" (only the stats overlay told). It names it now, and the
    // encoding to Dolby Digital goes with a failed Dolby Digital.
    @Test fun theSettingSaysWhatIsDecodedAfterAFailure() {
        val both = AudioPassthrough.candidates
        val bar = Found(soundbar = true, carrier = false, formats = both)
        assertEquals("Auto (DTS; Dolby Digital decoded here: it did not play)", AudioPassthrough.autoLabel(bar, setOf("ac3")))
        assertEquals("Auto (Dolby Digital; other surround as Dolby Digital; DTS decoded here: it did not play)", AudioPassthrough.autoLabel(bar, setOf("dts")))
        assertEquals("Auto (Dolby Digital, DTS decoded here: they did not play)", AudioPassthrough.autoLabel(bar, setOf("ac3", "dts")))
        assertEquals("nothing failed", "Auto (Dolby Digital, DTS; other surround as Dolby Digital)", AudioPassthrough.autoLabel(bar, emptySet()))
    }

    // Kodi audit L7 (audio 11): whether the soundbar takes Dolby Digital Plus was never
    // asked, so 162 E-AC-3 surround tracks are re-encoded on the TV's CPU without anyone
    // knowing whether that is needed. Asked now and said (it is still sent as Dolby Digital:
    // the player's library sends no E-AC-3 stream).
    @Test fun theOutputLineSaysWhetherDolbyDigitalPlusIsListed() {
        val both = AudioPassthrough.candidates
        assertEquals("HDMI ARC \"Bar\": takes Dolby Digital, DTS as raw frames; PCM surround: no (it lists no PCM channels); " +
            "it lists Dolby Digital Plus too (sent as Dolby Digital: the player sends no Dolby Digital Plus stream)",
            AudioPassthrough.about("HDMI ARC \"Bar\"", true, both, carrier = false, listed = emptySet(), pcm = 0, rates = emptySet(), eac3 = true))
        assertEquals("not listed: not said", false,
            AudioPassthrough.about("HDMI ARC \"Bar\"", true, both, carrier = false, listed = emptySet(), pcm = 0, rates = emptySet(), eac3 = false).contains("Plus"))
    }
}
