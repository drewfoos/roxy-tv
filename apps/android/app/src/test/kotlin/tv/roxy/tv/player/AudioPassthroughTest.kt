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

    // The living-room television's ARC output lists Dolby Digital and DTS and says nothing
    // of PCM: decoded surround arrives there as stereo, so it is encoded. A receiver that
    // lists PCM with six channels gets the decoded sound, and nothing is encoded.
    @Test fun surroundIsEncodedOnlyWhereTheOutputDoesNotTakeItDecoded() {
        val both = AudioPassthrough.candidates
        assertEquals(true, Found(soundbar = true, carrier = false, formats = both).encodeSurround)
        assertEquals(false, Found(soundbar = true, carrier = true, formats = both, pcmSurround = true).encodeSurround)
        assertEquals("no way for Dolby Digital: nothing to encode for", false,
            Found(soundbar = true, carrier = true, formats = both.filter { it.mpv == "dts" }).encodeSurround)
        assertEquals(false, Found(soundbar = false, carrier = false, formats = emptyList()).encodeSurround)

        assertEquals(true, AudioPassthrough.pcmSurround(setOf(pcm, ac3), setOf(2, 6, 8)))
        assertEquals("PCM, two channels", false, AudioPassthrough.pcmSurround(setOf(pcm, ac3), setOf(2)))
        assertEquals("six channels of something, PCM not listed", false, AudioPassthrough.pcmSurround(setOf(ac3, dts), setOf(1, 2, 6)))
        assertEquals("nothing listed", false, AudioPassthrough.pcmSurround(emptySet(), emptySet()))
    }

    @Test fun theSettingSaysWhatAutoComesTo() {
        val both = AudioPassthrough.candidates
        assertEquals("Auto (no soundbar found)", AudioPassthrough.autoLabel(Found(soundbar = false, carrier = false, formats = emptyList())))
        assertEquals("Auto (not possible on this device)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = false, formats = emptyList())))
        assertEquals("Auto (nothing the soundbar takes)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = emptyList())))
        assertEquals("Auto (Dolby Digital, DTS; other surround as Dolby Digital)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = both)))
        assertEquals("Auto (Dolby Digital, DTS)", AudioPassthrough.autoLabel(Found(soundbar = true, carrier = true, formats = both, pcmSurround = true)))
    }
}
