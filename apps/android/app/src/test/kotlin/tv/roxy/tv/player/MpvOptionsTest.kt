package tv.roxy.tv.player

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Options the player is made with that need a real libmpv to take effect, so they are
 * checked in the source (as NoBuiltinScriptsTest does): each set before `mpv.init()`.
 */
class MpvOptionsTest {
    private val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()

    private fun setBeforeInit(option: String) {
        val at = src.indexOf(option)
        assertTrue("$option is set", at >= 0)
        assertTrue("$option is set before mpv.init()", at < src.indexOf("mpv.init()"))
    }

    // Kodi plays ordered-chapter files linearly, by the file's clock; so do the server, the
    // web and every conversion (the linked opening and ending files are never served). mpv's
    // default built a timeline of the file's own parts, opening the stream a second time
    // to look for the others: about 100 ms more a start at 100 ms round trip.
    @Test fun aFileIsPlayedByItsOwnClockNotAnOrderedChapterTimeline() = setBeforeInit("opt(\"ordered-chapters\", \"no\")")

    // With no track in the viewer's language mpv's own choice at the open was any track
    // flagged default, in any language: Vinland Saga S02E02 opened on its French track until
    // the English file beside it was added (Kodi: only an untagged track is a fallback).
    @Test fun mpvItselfOpensNoSubtitleOfAnotherLanguage() = setBeforeInit("opt(\"subs-fallback\", \"no\")")
}
