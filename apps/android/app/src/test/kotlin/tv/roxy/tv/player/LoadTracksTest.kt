package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MediaStream

/**
 * The tracks a file is opened on when nothing was chosen for it: the language policy's,
 * worked out from the server's list before the load. Found on the TV (2026-12-19): left to
 * after the load, the policy's switch sent mpv back ~11 s for the new track, and a resumed
 * episode (My Dress-Up Darling S01E02 at 5:22) decoded and dropped that video before its
 * picture: 1.0-1.7 s to the picture, then 4.0-4.8 s once the server let mpv read the
 * file's index at the first seek, which the switch landed in.
 */
class LoadTracksTest {
    private val alang = listOf("eng", "en", "jpn", "ja")
    private val slang = listOf("eng", "en")

    private fun params(subMode: String = "full", anime: Boolean = true, forceSid: Int = 0) = PlayerSession.Params(
        url = "http://server/v1/stream/s", title = "", subtitleLine = "", itemId = "i", sourceId = "s", startSeconds = 322, local = false,
        hwdec = "mediacodec", vo = "gpu", subMode = subMode, forceSid = forceSid, audioLangs = alang, subLangs = slang, anime = anime, showStats = false,
    )

    // My Dress-Up Darling S01E02 as the server lists it (and a Bazarr file beside it).
    private val dressUp = listOf(
        MediaStream(index = 0, type = "video", codec = "hevc"),
        MediaStream(index = 1, type = "audio", codec = "aac", language = "eng", title = "NDK@FUNI", isDefault = true),
        MediaStream(index = 2, type = "audio", codec = "eac3", language = "jpn", title = "AMZN"),
        MediaStream(index = 3, type = "subtitle", codec = "ass", language = "eng", title = "Signs & Songs@EMBER", isDefault = true),
        MediaStream(index = 4, type = "subtitle", codec = "ass", language = "eng", title = "Dialogue@GJM"),
        MediaStream(index = 1000, type = "subtitle", codec = "subrip", language = "eng", title = "", isExternal = true),
    )

    private fun tracks(streams: List<MediaStream>, p: PlayerSession.Params = params(), start: SubtitleStart = SubtitleStart.Policy,
                       plan: SidecarPlan = SidecarPlan.Policy, savedAudio: Int? = null) =
        loadTracks(start, plan, streams, subPick = null, savedAudioIndex = savedAudio, audioPick = null, params = p)

    @Test fun withNothingChosenTheFileOpensOnThePolicysTrack() {
        val t = tracks(dressUp)
        assertEquals("the dialogue, as the policy chose it after the load on the TV", 2, t.sid)
        assertTrue(t.byPolicy)
    }

    @Test fun theSameChoiceTheFilesOwnListGives() {
        // mpv's own list of that file after the load (as the TV's log printed it), and its audio.
        val mpvList = listOf(
            MpvPlayer.Track(1, "audio", "en", "NDK@FUNI", "aac", isDefault = true, isForced = false),
            MpvPlayer.Track(2, "audio", "ja", "AMZN", "eac3", isDefault = false, isForced = false),
            MpvPlayer.Track(1, "sub", "en", "Signs & Songs@EMBER", "ass", isDefault = true, isForced = false),
            MpvPlayer.Track(2, "sub", "en", "Dialogue@GJM", "ass", isDefault = false, isForced = false),
        )
        for (mode in listOf("full", "smart", "foreign", "none")) for (anime in listOf(true, false)) {
            val after = MpvTracks.chooseSubtitle(mpvList, mode, slang, "en", anime)?.id ?: 0
            assertEquals("$mode anime=$anime", after, policySidBeforeLoad(dressUp, null, mode, slang, alang, anime))
        }
    }

    @Test fun theAudioItOpensOnDecides() {
        // A dub: smart mode shows the signs for English audio, the dialogue for Japanese.
        assertEquals(1, tracks(dressUp, params(subMode = "smart")).sid)
        assertEquals("the saved Japanese track", 2, tracks(dressUp, params(subMode = "smart"), savedAudio = 2).sid)
        val japaneseFirst = dressUp.map { if (it.type == "audio") it.copy(isDefault = it.language == "jpn") else it }
        assertEquals("mpv opens on the first alang match, default or not", 1, tracks(japaneseFirst, params(subMode = "smart")).sid)
    }

    @Test fun anUntaggedAudioTrackIsKnownByItsTitle() {
        val untagged = dressUp.map { if (it.index == 1) it.copy(language = null, title = "English 2.0") else if (it.index == 2) it.copy(language = null, title = "Japanese") else it }
        // Neither tag matches alang: mpv opens the default (English by its title).
        assertEquals(1, tracks(untagged, params(subMode = "smart")).sid)
    }

    @Test fun offIsAChoiceToo() {
        val t = tracks(dressUp, params(subMode = "none"))
        assertEquals(0, t.sid)
        assertTrue(t.byPolicy)
    }

    @Test fun aChoiceMadeBeforeIsNotThePolicys() {
        val saved = tracks(dressUp, start = SubtitleStart.Saved(3), plan = SidecarPlan.Leave)
        assertEquals(1, saved.sid)
        assertFalse(saved.byPolicy)
        val off = tracks(dressUp, start = SubtitleStart.Off, plan = SidecarPlan.Leave)
        assertEquals(0, off.sid)
        assertFalse(off.byPolicy)
    }

    @Test fun anAddedFileToShowOpensOnNone() {
        val t = tracks(dressUp, plan = SidecarPlan.Select(1000))
        assertEquals(0, t.sid)
        assertFalse(t.byPolicy)
    }

    @Test fun theOverrideAndAFileWithoutSubtitlesAreLeftToMpv() {
        assertNull(tracks(dressUp, params(forceSid = 2)).sid)
        val none = tracks(dressUp.filter { it.type != "subtitle" }, plan = SidecarPlan.Leave)
        assertNull(none.sid)
        assertFalse(none.byPolicy)
    }

    @Test fun aSniffedLanguageCountsAsMpvWillBeToldIt() {
        // A track tagged Japanese whose text the server found English (Bazarr-less fansubs).
        val mislabelled = listOf(
            MediaStream(index = 1, type = "audio", language = "jpn", isDefault = true),
            MediaStream(index = 2, type = "subtitle", codec = "ass", language = "jpn", detectedLanguage = "eng", title = "Full"),
        )
        assertEquals(1, tracks(mislabelled, plan = SidecarPlan.Leave).sid)
    }

    @Test fun mpvsAudioChoice() {
        assertEquals("alang's order beats the default flag", 1, MpvTracks.audioMpvOpens(listOf("jpn" to true, "eng" to false), alang))
        assertEquals("then the default flag", 1, MpvTracks.audioMpvOpens(listOf("fre" to false, "ger" to true), alang))
        assertEquals("then the file's order", 0, MpvTracks.audioMpvOpens(listOf("fre" to false, "ger" to false), alang))
        assertEquals("two-letter and three-letter tags are one language", 1, MpvTracks.audioMpvOpens(listOf("ja" to true, "en" to false), alang))
        assertNull(MpvTracks.audioMpvOpens(emptyList(), alang))
    }
}
