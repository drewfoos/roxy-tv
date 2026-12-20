package tv.roxy.tv.player

import dev.jdtech.mpv.MPVLib.MpvFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What mpv last said is what is read, without asking it (Kodi audit 2026-12-19: the main
 * thread asked mpv sixteen things every half second and waited for each).
 */
class MpvMirrorTest {
    private val mirror = MpvMirror(mapOf(
        "time-pos" to MpvFormat.MPV_FORMAT_DOUBLE, "mute" to MpvFormat.MPV_FORMAT_FLAG, "cache-speed" to MpvFormat.MPV_FORMAT_INT64,
        "video-format" to MpvFormat.MPV_FORMAT_STRING, MpvMirror.TRACKS to MpvFormat.MPV_FORMAT_STRING,
    ))

    /** mpv's list of a file's tracks, with audio track [audio] and subtitle track [sub] playing. */
    private fun tracks(audio: Int = 2, sub: Int = 2): String {
        fun sel(on: Boolean) = if (on) """"selected":true,"main-selection":0""" else """"selected":false"""
        return """[
            {"id":1,"type":"video","codec":"hevc","selected":true,"main-selection":0,"ff-index":0,"external":false},
            {"id":1,"type":"audio","lang":"jpn","codec":"dts","codec-profile":"DTS-HD MA","demux-channel-count":6,"demux-samplerate":48000,${sel(audio == 1)},"ff-index":1},
            {"id":2,"type":"audio","lang":"eng","title":"English 5.1","codec":"eac3","demux-channel-count":6,${sel(audio == 2)},"ff-index":2,"default":true},
            {"id":1,"type":"sub","lang":"eng","title":"Signs","codec":"ass","forced":true,${sel(sub == 1)},"ff-index":3},
            {"id":2,"type":"sub","lang":"eng","title":"Dialogue","codec":"ass",${sel(sub == 2)},"ff-index":4},
            {"id":3,"type":"sub","lang":"fre","codec":"subrip","external":true,"selected":true,"main-selection":1}
        ]"""
    }
    private val list = tracks()

    @Test fun whatMpvSaidIsWhatIsRead() {
        assertNull("nothing said yet", mirror.double("time-pos"))
        mirror.said("time-pos", 12.5)
        mirror.said("cache-speed", 900_000L)
        mirror.said("video-format", "hevc")
        assertEquals(12.5, mirror.double("time-pos")!!, 0.0)
        assertEquals(900_000L, mirror.long("cache-speed"))
        assertEquals("hevc", mirror.string("video-format"))
        mirror.said("time-pos", null)
        assertNull("mpv has none now (no file)", mirror.double("time-pos"))
    }

    @Test fun whatWasAskedIsReadUntilMpvHasIt() {
        mirror.said("mute", false)
        mirror.asked("mute", true)
        assertEquals("a mute pressed shows at once", true, mirror.bool("mute"))
        // A report from before the set arrives late: what was asked still stands.
        mirror.said("mute", false)
        assertEquals(true, mirror.bool("mute"))
        mirror.answered("mute", true)
        assertEquals(true, mirror.bool("mute"))
        mirror.said("mute", false) // and mpv's own word afterwards is the truth again
        assertEquals(false, mirror.bool("mute"))
    }

    @Test fun aNewerAskingIsNotAnsweredByAnOlderOne() {
        mirror.asked("mute", true)
        mirror.asked("mute", false)
        mirror.answered("mute", true)
        assertEquals("the second press is what is read", false, mirror.bool("mute"))
    }

    @Test fun aNameThatIsNotObservedAnswersNothing() = assertNull(mirror.string("stream-pos"))

    @Test fun theTrackListIsReadByItsParts() {
        mirror.said(MpvMirror.TRACKS, list)
        assertEquals(6L, mirror.long("track-list/count"))
        assertEquals("audio", mirror.string("track-list/2/type"))
        assertEquals("English 5.1", mirror.string("track-list/2/title"))
        assertEquals(true, mirror.bool("track-list/2/default"))
        assertEquals(true, mirror.bool("track-list/5/external"))
        assertNull("a part a track does not have", mirror.string("track-list/0/lang"))
        assertNull("no such track", mirror.string("track-list/9/type"))
    }

    @Test fun theTrackThatPlaysIsTheOneMpvMarks() {
        mirror.said(MpvMirror.TRACKS, list)
        assertEquals(2L, mirror.long("current-tracks/audio/id"))
        assertEquals("eac3", mirror.string("current-tracks/audio/codec"))
        assertEquals(6.0, mirror.double("current-tracks/audio/demux-channel-count")!!, 0.0)
        assertEquals(2L, mirror.long("current-tracks/audio/ff-index"))
        assertEquals("the main subtitle, not the second one shown with it", 2L, mirror.long("current-tracks/sub/id"))
        assertEquals(1L, mirror.long("current-tracks/video/id"))
    }

    @Test fun aTrackAskedForPlaysFromTheAskingOn() {
        mirror.said(MpvMirror.TRACKS, list)
        val asking = mirror.askedTrack("audio", 1)
        assertEquals(1L, mirror.long("current-tracks/audio/id"))
        assertEquals("what the sound's way is chosen from", "dts", mirror.string("current-tracks/audio/codec"))
        assertEquals("DTS-HD MA", mirror.string("current-tracks/audio/codec-profile"))
        // mpv's list from before it was told changes nothing.
        mirror.said(MpvMirror.TRACKS, list)
        assertEquals(1L, mirror.long("current-tracks/audio/id"))
        // Told: its list is the truth from here on.
        mirror.trackAnswered("audio", asking, tracks(audio = 1))
        assertEquals(1L, mirror.long("current-tracks/audio/id"))
        mirror.said(MpvMirror.TRACKS, tracks(audio = 2))
        assertEquals("and a change mpv makes by itself is seen", 2L, mirror.long("current-tracks/audio/id"))
    }

    @Test fun subtitlesAskedOffAreOff() {
        mirror.said(MpvMirror.TRACKS, list)
        val asking = mirror.askedTrack("sub", 0)
        assertNull(mirror.long("current-tracks/sub/id"))
        mirror.trackAnswered("sub", asking, null)
        assertEquals("not answered with a list: mpv's last word stands again", 2L, mirror.long("current-tracks/sub/id"))
    }

    @Test fun anOlderAskingDoesNotEndANewerOne() {
        mirror.said(MpvMirror.TRACKS, list)
        val first = mirror.askedTrack("sub", 1)
        mirror.askedTrack("sub", 0)
        mirror.trackAnswered("sub", first, list)
        assertNull("the second choice (off) is what plays to the app", mirror.long("current-tracks/sub/id"))
    }

    @Test fun aListThatCannotBeReadIsNoTracks() {
        mirror.said(MpvMirror.TRACKS, list)
        mirror.said(MpvMirror.TRACKS, "not a list")
        assertEquals(0L, mirror.long("track-list/count"))
    }
}
