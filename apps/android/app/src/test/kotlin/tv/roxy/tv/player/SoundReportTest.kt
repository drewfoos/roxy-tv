package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** The sound lines of the stats overlay: what a viewer reads out instead of a log taken with adb. */
class SoundReportTest {
    private fun lines(way: String = "ac3, 6 channels: untouched", output: String = "HDMI ARC \"Bar\": takes Dolby Digital, DTS as raw frames; PCM surround: no (it lists no PCM channels)",
                      failed: List<String> = emptyList(), ao: String? = "audiotrack", format: String? = "spdif-ac3", rate: Int? = 48000, channels: String? = "stereo",
                      filters: String = "", sync: Double? = 0.012, events: List<String> = emptyList()) =
        SoundReport.lines(way, output, failed, ao, format, rate, channels, filters, sync, events)

    @Test fun aTrackSentUntouched() {
        assertEquals(listOf(
            "sound: ac3, 6 channels: untouched",
            "output: HDMI ARC \"Bar\": takes Dolby Digital, DTS as raw frames; PCM surround: no (it lists no PCM channels)",
            "opened: audiotrack, Dolby Digital frames, untouched by this device at 48 kHz  sound ahead of picture by +12 ms",
        ), lines())
    }

    @Test fun surroundThatIsEncoded() {
        val l = lines(way = "eac3, 6 channels: decoded, then encoded to Dolby Digital", filters = "lavcac3enc=tospdif=yes:bitrate=640:minch=3", sync = -0.004)
        assertEquals("opened: audiotrack, Dolby Digital frames, untouched by this device at 48 kHz  filters: lavcac3enc (encodes to Dolby Digital)  sound ahead of picture by -4 ms", l[2])
    }

    @Test fun decodedSound() {
        assertEquals("audiotrack, PCM float 5.1 at 48 kHz", SoundReport.opened("audiotrack", "float", 48000, "5.1"))
        assertEquals("audiotrack, PCM s16 stereo at 44.1 kHz", SoundReport.opened("audiotrack", "s16", 44100, "stereo"))
        assertEquals("audiotrack, DTS frames, untouched by this device at 48 kHz", SoundReport.opened("audiotrack", "spdif-dts", 48000, "stereo"))
        assertEquals("before the sound output is open", "nothing yet", SoundReport.opened(null, null, null, null))
    }

    // What failed on this output is said, with the way to try it again: the app decodes it
    // without a word otherwise.
    @Test fun whatFailedIsSaid() {
        val l = lines(failed = listOf("ac3"))
        assertEquals("failed on this output, decoded here since: ac3 (Settings, Soundbar Passthrough: pick an option to try again)", l[2])
        assertEquals(4, l.size)
    }

    @Test fun theLastThingsThatHappenedAreListed() {
        val events = (1..8).map { "07:0$it:00 event $it" }
        val l = lines(events = events)
        assertEquals("the newest ${SoundReport.EVENTS}", events.takeLast(SoundReport.EVENTS).map { "  $it" }, l.drop(3))
    }

    @Test fun anOutputThatWasNotLookedAtSaysSo() {
        assertEquals("output: not looked at", lines(output = "")[1])
        assertEquals("no figure for sound against picture before there is one", "opened: nothing yet", lines(ao = null, format = null, sync = null)[2])
    }
}
