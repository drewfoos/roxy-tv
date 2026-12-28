package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Back goes up one level at a time. The Back key (onKeyDown) and the system's back callback
 * (Android 16 sends no key) both act on this one answer.
 */
class BackStepTest {
    @Test fun aListGoesBackToSettings() {
        for (s in listOf(Sheet.Subtitles, Sheet.Audio, Sheet.Quality, Sheet.Speed)) {
            assertEquals(s.name, BackStep.SheetUp, backStep(s, controlsVisible = true))
            // A sheet counts even if the controls behind it have gone.
            assertEquals(s.name, BackStep.SheetUp, backStep(s, controlsVisible = false))
        }
    }

    // The timing lists open from the Audio and Subtitles lists: Back goes up to those.
    @Test fun aTimingListGoesBackToItsOwnList() {
        assertEquals(BackStep.SheetUp, backStep(Sheet.AudioSync, controlsVisible = true))
        assertEquals(Sheet.Audio, sheetAbove(Sheet.AudioSync))
        assertEquals(Sheet.Subtitles, sheetAbove(Sheet.SubtitleSync))
        for (s in listOf(Sheet.Subtitles, Sheet.Audio, Sheet.Quality, Sheet.Speed)) assertEquals(Sheet.Settings, sheetAbove(s))
    }

    @Test fun settingsCloses() {
        assertEquals(BackStep.CloseSheet, backStep(Sheet.Settings, controlsVisible = true))
        assertEquals(BackStep.CloseSheet, backStep(Sheet.Settings, controlsVisible = false))
    }

    @Test fun theControlsGoAwayBeforeThePlayerIsLeft() {
        assertEquals(BackStep.HideControls, backStep(Sheet.None, controlsVisible = true))
    }

    // "No, thanks" to the next episode's card or to Skip closed the video.
    @Test fun theCardAndSkipGoAwayBeforeThePlayerIsLeft() {
        assertEquals(BackStep.PutCardAway, backStep(Sheet.None, controlsVisible = false, cardUp = true))
        assertEquals(BackStep.PutSkipAway, backStep(Sheet.None, controlsVisible = false, skipUp = true))
        // With the controls up Skip is one of them: they go first, and Skip with the next Back.
        assertEquals(BackStep.HideControls, backStep(Sheet.None, controlsVisible = true, skipUp = true))
        // A list lies over the card, and a scrub over both: each is left by itself.
        assertEquals(BackStep.SheetUp, backStep(Sheet.Audio, controlsVisible = false, cardUp = true))
        assertEquals(BackStep.CancelScrub, backStep(Sheet.None, controlsVisible = true, scrubbing = true, skipUp = true))
        // Over a video that was refused neither is drawn: nothing to put away.
        assertEquals(BackStep.Leave, backStep(Sheet.None, controlsVisible = false, refused = true, cardUp = true))
    }

    @Test fun withNothingOpenBackLeavesThePlayer() {
        // The callback is disabled in this state, so the system's own Back runs.
        assertEquals(BackStep.Leave, backStep(Sheet.None, controlsVisible = false))
    }
}
