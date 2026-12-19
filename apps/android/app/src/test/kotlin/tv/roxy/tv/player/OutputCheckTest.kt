package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    // Kodi #31292 (its report's item 4): after a refusal mpv opens no output at all until its
    // audio chain is made again, so "nothing open" was waited on (Later, 8 times) while a
    // file held its first picture (6-9 s, until the passthrough watch) or a film ran on in
    // silence. An ao-reload does nothing then; an exact seek in place opens the decoded output.
    @Test fun aRefusalWithNothingOpenWhilePlayingIsNotWaitedOn() {
        val c = OutputCheck()
        c.refusedSeen()
        assertEquals("refused, nothing open, playing: opened again by a seek", OutputCheck.Act.Kick, c.look(SoundWay.Untouched, null))
        assertEquals("the decoded output it opened: the one retry of the stream", OutputCheck.Act.Reload, c.look(SoundWay.Untouched, "floatp"))
        c.refusedSeen()
        assertEquals("refused again with nothing open: decoded at once (no second seek)", OutputCheck.Act.Decode, c.look(SoundWay.Untouched, null))
        assertEquals(OutputCheck.Act.Nothing, c.look(SoundWay.Untouched, null))

        val d = OutputCheck()
        assertEquals("nothing open and nothing refused: not open yet, as before", OutputCheck.Act.Later, d.look(SoundWay.Untouched, null))
        d.refusedSeen()
        assertEquals("refused while paused: not judged", OutputCheck.Act.Later, d.look(SoundWay.Untouched, null, paused = true))
        assertEquals("and judged once it plays", OutputCheck.Act.Kick, d.look(SoundWay.Untouched, null))
        assertEquals("the stream taken after all", OutputCheck.Act.Nothing, d.look(SoundWay.Untouched, "spdif-ac3"))

        val e = OutputCheck()
        e.refusedSeen()
        assertEquals("a refusal the reload already had: decoded", OutputCheck.Act.Reload, e.look(SoundWay.AsDolbyDigital, "s16"))
        e.refusedSeen()
        assertEquals(OutputCheck.Act.Decode, e.look(SoundWay.AsDolbyDigital, ""))
    }

    // mpv's start waits for that sound for good ("seeking" stays true): that wait is the
    // refusal's, not one to sit out.
    @Test fun aStartHeldByARefusalIsKnownForOne() {
        val c = OutputCheck()
        assertFalse("nothing refused", c.heldByRefusal(null))
        c.refusedSeen()
        assertTrue(c.heldByRefusal(null))
        assertTrue(c.heldByRefusal(""))
        assertFalse("an output is open", c.heldByRefusal("floatp"))
        c.newFile()
        assertFalse("another file", c.heldByRefusal(null))
        c.refusedSeen()
        assertEquals(OutputCheck.Act.Kick, c.look(SoundWay.Core, null))
        assertFalse("kicked: no longer held by it", c.heldByRefusal(null))
    }
}
