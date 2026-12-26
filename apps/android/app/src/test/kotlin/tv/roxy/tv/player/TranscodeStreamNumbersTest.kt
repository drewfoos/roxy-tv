package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.roxy.tv.api.MediaStream
import tv.roxy.tv.api.subtitleInfos

/**
 * Saved track numbers are the file's ffmpeg stream numbers. A server transcode maps the
 * video, then the audio, subtitles and attachments (v:0, a, s, t), so its own numbers
 * match the file's only for a file already in that order: a file with its subtitles before
 * its audio (index 1 = subtitle, 2 = audio) comes out as 1 = audio, 2 = subtitle, and a
 * saved "stream 2" would name the other track. The tracks keep their order within their
 * kind, so which is which is known by its place (see [ConversionTracks]).
 */
class TranscodeStreamNumbersTest {
    private val streams = listOf(
        MediaStream(index = 0, type = "video", codec = "h264"),
        MediaStream(index = 1, type = "subtitle", codec = "subrip"),
        MediaStream(index = 2, type = "audio", codec = "ac3"),
        MediaStream(index = 3, type = "subtitle", codec = "dvb_teletext"), // the server can keep it in no transcode
        MediaStream(index = 4, type = "audio", codec = "aac"),
        MediaStream(index = 5, type = "subtitle", codec = "subrip"),
        MediaStream(index = 1000, type = "subtitle", codec = "subrip", isExternal = true),
    )
    private fun of(container: String) = ConversionTracks.of(streams, subtitleInfos(streams), container)

    @Test fun aTrackOfATranscodeIsKnownByItsPlace() {
        val t = of("mpegts")
        assertEquals("the second sound", 4, t.numberOf("audio", 2))
        assertEquals(2, t.idOf("audio", 4))
        assertEquals("the one after the track left out moved up", 5, t.numberOf("sub", 2))
        assertEquals(2, t.idOf("sub", 5))
        assertNull("left out", t.idOf("sub", 3))
        assertNull("a file beside the video is not in the stream", t.idOf("sub", 1000))
        assertNull("nor is a track added to it the file's", t.numberOf("sub", 3))
        assertNull("none", t.numberOf("sub", 0))
        assertEquals("a Matroska file's are all kept", 3, of("matroska,webm").idOf("sub", 5))
    }

    // The language put on a track (sniffed by the server) goes by the same places.
    @Test fun aSavedTrackIsTheSavedOneInATranscodeToo() {
        assertEquals(SubtitleStart.Saved(4), subtitleStart(sessionPick = false, savedOff = false, savedIndex = 4))
        assertEquals(SubtitleStart.Off, subtitleStart(sessionPick = false, savedOff = true, savedIndex = null))
    }

    @Test fun theFilesNumbersAreReported() {
        assertEquals(1 to 2, reportedStreams(audioStream = 1, subOn = true, subStream = 2, subOffChosen = false))
        assertEquals(1 to -1, reportedStreams(audioStream = 1, subOn = false, subStream = null, subOffChosen = true))
        assertEquals("the policy chose none: the saved one is left alone", 1 to null,
            reportedStreams(audioStream = 1, subOn = false, subStream = null, subOffChosen = false))
        assertEquals("while another stream opens: none, but subtitles turned off are still saved as off", null to -1,
            reportedStreams(audioStream = null, subOn = false, subStream = null, subOffChosen = true))
        assertEquals(null to null, reportedStreams(audioStream = null, subOn = true, subStream = null, subOffChosen = false))
    }
}
