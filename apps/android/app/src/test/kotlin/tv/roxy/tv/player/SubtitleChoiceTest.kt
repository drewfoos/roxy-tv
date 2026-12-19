package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which subtitle track the policy turns on (MpvTracks.chooseSubtitle). Kodi ranks by
 * language first and falls back only to a track of undetermined language, never another
 * language ("Fix comparison of subs with unknown language", 2025); a track for the hard of
 * hearing ranks after a plain one of the same language unless asked for. The web's
 * pickSubtitle follows the same rules.
 */
class SubtitleChoiceTest {
    private fun sub(id: Int, lang: String, codec: String = "subrip", title: String = "", default: Boolean = false, forced: Boolean = false, hi: Boolean = false) =
        MpvPlayer.Track(id, "sub", lang, title, codec, default, forced, hi)
    private val eng = listOf("eng", "en")

    private fun choose(subs: List<MpvPlayer.Track>, audio: String = "jpn", mode: String = "full") =
        MpvTracks.chooseSubtitle(subs, mode, eng, audio, anime = true)?.id

    // Vinland Saga S02E02 (MULTi): French styled tracks inside, an English file beside it
    // that is added once the file is open. Until then (or if it cannot be added) nothing in
    // another language is shown.
    @Test fun noTrackInTheViewersLanguageMeansNoSubtitlesNotAnotherLanguage() {
        val vinland = listOf(sub(3, "fra", "ass", "Français", default = true), sub(4, "fre", "ass", "Forcés", forced = true))
        assertNull(choose(vinland))
        assertNull("in any language", choose(listOf(sub(1, "spa"), sub(2, "fre"))))
    }

    @Test fun anUntaggedTrackIsTheOnlyFallback() {
        assertEquals(2, choose(listOf(sub(1, "fre", "ass", default = true), sub(2, ""))))
        assertEquals(2, choose(listOf(sub(1, "fre"), sub(2, "und"))))
    }

    @Test fun theViewersLanguageWinsOverAStyledTrackInAnother() {
        // The English file beside it, once added, is chosen over the styled French one.
        assertEquals(19, choose(listOf(sub(3, "fra", "ass", default = true), sub(4, "fre", "ass", forced = true), sub(19, "eng"))))
    }

    @Test fun aPlainTrackBeatsOneForTheHardOfHearingInEitherOrder() {
        assertEquals(2, choose(listOf(sub(1, "eng", hi = true), sub(2, "eng"))))
        assertEquals(1, choose(listOf(sub(1, "eng"), sub(2, "eng", hi = true))))
        // Said by the title only (an .srt from a provider, a rip's track name).
        assertEquals(2, choose(listOf(sub(1, "eng", title = "English SDH"), sub(2, "eng", title = "English"))))
        assertEquals(2, choose(listOf(sub(1, "eng", "ass", title = "CC"), sub(2, "eng"))))
    }

    // The web's order (pickSubtitle): dialogue, then styled, then a title naming the full
    // dialogue. The app put the title before the format; the two chose apart.
    @Test fun aStyledTrackComesBeforeAPlainOneNamedAsTheFullDialogue() {
        assertEquals(2, choose(listOf(sub(1, "eng", title = "Full Dialogue"), sub(2, "eng", "ass"))))
        assertEquals(1, choose(listOf(sub(1, "eng", "ass", title = "Full"), sub(2, "eng", "ass", title = "Signs & Songs"), sub(3, "eng", "ass"))))
    }

    @Test fun aTrackForTheHardOfHearingIsStillChosenWhenItIsTheOnlyOne() {
        assertEquals(1, choose(listOf(sub(1, "eng", hi = true), sub(2, "fre"))))
    }

    // Unchanged: over a dub in the viewer's language only a forced (or, for anime, signs)
    // track shows, and an untagged one only where nothing has the language.
    @Test fun overAudioInTheViewersLanguageOnlyAForcedTrack() {
        val subs = listOf(sub(1, "eng", "ass", "Dialogue"), sub(2, "eng", "ass", "Signs & Songs", forced = true), sub(3, "fre", forced = true))
        assertEquals(2, MpvTracks.chooseSubtitle(subs, "foreign", eng, "eng", anime = false)?.id)
        assertNull(MpvTracks.chooseSubtitle(listOf(sub(3, "fre", forced = true)), "foreign", eng, "eng", anime = false))
    }
}
