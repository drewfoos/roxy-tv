package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Kodi audit K5 (audio 6): a passthrough the sound output refused at its open was decoded
 * by mpv for the rest of the file (stereo on the soundbar) while the app believed it went
 * untouched; mpv tries again only when its output is reloaded. Kodi retries such an open
 * once. One reload a file, then decoded for that file, nothing remembered.
 */
class OutputCheckTest {
    @Test fun aRefusalReloadsTheOutputOnceThenTheFileIsDecoded() {
        val c = OutputCheck()
        assertEquals("the stream is open", OutputCheck.Act.Nothing, c.look(SoundWay.Untouched, "spdif-ac3"))
        assertEquals("refused: opened again", OutputCheck.Act.Reload, c.look(SoundWay.Untouched, "floatp"))
        assertEquals("refused again: decoded for this file", OutputCheck.Act.Decode, c.look(SoundWay.Untouched, "floatp"))
        assertEquals("and then nothing more for it", OutputCheck.Act.Nothing, c.look(SoundWay.Untouched, "floatp"))
    }

    @Test fun aReloadThatWorksLeavesTheFileAsItIs() {
        val c = OutputCheck()
        assertEquals(OutputCheck.Act.Reload, c.look(SoundWay.AsDolbyDigital, "s16"))
        assertEquals(OutputCheck.Act.Nothing, c.look(SoundWay.AsDolbyDigital, "spdif-ac3"))
    }

    @Test fun eachFileHasItsOwnReload() {
        val c = OutputCheck()
        c.look(SoundWay.Untouched, "floatp")
        c.newFile()
        assertEquals(OutputCheck.Act.Reload, c.look(SoundWay.Core, "floatp"))
    }

    @Test fun decodedSoundIsLeftAlone() {
        assertEquals(OutputCheck.Act.Nothing, OutputCheck().look(SoundWay.Decoded, "floatp"))
    }

    // Nothing open yet is looked at again, a few times; so is a paused player, which may not
    // have opened the output for a track chosen while it was paused: a refusal is not judged
    // then (judged twice, it would decode a file the soundbar takes).
    @Test fun nothingOpenOrPausedIsLookedAtAgainNotJudged() {
        val c = OutputCheck()
        assertEquals(OutputCheck.Act.Later, c.look(SoundWay.Untouched, ""))
        assertEquals(OutputCheck.Act.Later, c.look(SoundWay.Untouched, null))
        assertEquals(OutputCheck.Act.Later, c.look(SoundWay.Untouched, "floatp", paused = true))
        assertEquals(OutputCheck.Act.Later, c.look(SoundWay.Untouched, "floatp", paused = true))
        assertEquals("a match while paused is a match", OutputCheck.Act.Nothing, c.look(SoundWay.Untouched, "spdif-ac3", paused = true))
        assertEquals("still its one reload", OutputCheck.Act.Reload, c.look(SoundWay.Untouched, "floatp"))
        repeat(10) { c.look(SoundWay.Untouched, null) }
        assertEquals("a few times only", OutputCheck.Act.Nothing, c.look(SoundWay.Untouched, null))
    }
}
