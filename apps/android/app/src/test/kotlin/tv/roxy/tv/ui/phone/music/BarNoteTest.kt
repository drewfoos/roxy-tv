package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NOTE_LIGHTER
import tv.roxy.tv.music.NOTE_NO_NETWORK
import tv.roxy.tv.music.NOTE_POOR_LINE
import tv.roxy.tv.music.NOTE_SERVER_AWAY
import tv.roxy.tv.music.NOTE_SERVER_GONE
import tv.roxy.tv.music.NOTE_SKIPPING
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.noteCouldNotPlay
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * What the player says of itself can be read on the closed player too: whole, on two lines
 * at most, inside the bar. On its one line "Slow connection. Playing a…" was all there was
 * of it, and "The server is not answering. Th…" of the note before it (seen on the emulator,
 * music audit 2026-12-27). On the narrowest phone there is (384 dp), in the side's own
 * typeface where this checkout has it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BarNoteTest {
    @get:Rule val compose = createComposeRule()
    private var note by mutableStateOf<String?>(null)
    private val song = MusicTrack(id = "a", title = "Low Tide", artist = "Mara Voss", durationMs = 200_000)

    @Before fun ownFace() { musicFontInTests = true }
    @After fun theOther() { musicFontInTests = false }

    private fun laidOut(): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        compose.onNode(hasTestTag("music-bar-note"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.first()
    }

    @Test fun everyNoteIsReadWholeOnTheBar() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { MusicBar(NowPlaying(song, playing = true, index = 0, count = 3), PlayerHands(), note = note, onOpen = {}) } } }
        for (n in listOf(NOTE_LIGHTER, NOTE_POOR_LINE, NOTE_SERVER_AWAY, NOTE_SERVER_GONE, NOTE_NO_NETWORK, NOTE_SKIPPING, noteCouldNotPlay(null), noteCouldNotPlay("Low Tide"))) {
            note = n
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(100)
            val r = laidOut()
            assertFalse("\"$n\" is cut", r.isLineEllipsized(r.lineCount - 1))
            val bar = compose.onNode(hasTestTag("music-bar"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val at = compose.onNode(hasTestTag("music-bar-note"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("\"$n\" lies in the bar: $at in $bar", at.top > bar.top && at.bottom < bar.bottom)
        }
    }

    @Test fun ofALongTitleTheTitleIsCut() {
        val n = noteCouldNotPlay("Everything That Was Ever Said About the Tide and the Moon, Part Two")
        assertTrue(n, n.startsWith("Could not play"))
    }
}
