package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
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
 * music audit 2026-12-27). On every width a phone has and with large text, in the
 * side's own typeface where this checkout has it: 384 dp was taken for the narrowest there
 * is, and on the 360 of most phones "Slow connection. Sound quality…" was cut again. (Without
 * that typeface these widths pass more easily: a run that is to tell needs the file.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h832dp-xxhdpi") // (wider than any width tried below: a box is never wider than its window)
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
        var width by mutableStateOf(384)
        var text by mutableStateOf(1f)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val screen = android.content.res.Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalConfiguration provides screen, LocalDensity provides Density(LocalDensity.current.density, text)) {
                Box(Modifier.width(width.dp)) { PhoneTheme { MusicColors { MusicBar(NowPlaying(song, playing = true, index = 0, count = 3), PlayerHands(), note = note, onOpen = {}) } } }
            }
        }
        for (t in listOf(1f, 1.15f, 1.3f)) for (w in listOf(320, 344, 360, 384, 411, 448)) {
            width = w; text = t
            for (n in listOf(NOTE_LIGHTER, NOTE_POOR_LINE, NOTE_SERVER_AWAY, NOTE_SERVER_GONE, NOTE_NO_NETWORK, NOTE_SKIPPING, noteCouldNotPlay(null), noteCouldNotPlay("Low Tide"))) {
                note = n
                Snapshot.sendApplyNotifications()
                compose.mainClock.advanceTimeBy(100)
                val r = laidOut()
                val where = "\"$n\" at $w dp, text $t"
                assertFalse("$where is cut", r.isLineEllipsized(r.lineCount - 1))
                assertFalse("$where is higher than its place", r.didOverflowHeight)
                val bar = compose.onNode(hasTestTag("music-bar"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val at = compose.onNode(hasTestTag("music-bar-note"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertTrue("$where lies in the bar: $at in $bar", at.top > bar.top && at.bottom < bar.bottom)
            }
        }
    }

    @Test fun whatGivesItsPlaceToTheNote() {
        assertEquals("as it always was", BarRoom(previous = true, title = true), barRoom(384, 1f, saying = true))
        assertEquals("the button goes while it is said", BarRoom(previous = false, title = true), barRoom(360, 1f, saying = true))
        assertEquals("and is there again", BarRoom(previous = true, title = true), barRoom(360, 1f, saying = false))
        assertEquals("the title too", BarRoom(previous = false, title = false), barRoom(360, 1.3f, saying = true))
        assertEquals("the cover stays as long as it can", listOf(true, true, false), listOf(344 to 1.3f, 320 to 1.15f, 320 to 1.3f).map { (w, t) -> barRoom(w, t, saying = true).cover })
        assertEquals("and is there again", true, barRoom(320, 1.3f, saying = false).cover)
        assertEquals("a title is read before a button is there", BarRoom(previous = false, title = true), barRoom(320, 1f, saying = false))
    }

    @Test fun ofALongTitleTheTitleIsCut() {
        val n = noteCouldNotPlay("Everything That Was Ever Said About the Tide and the Moon, Part Two")
        assertTrue(n, n.startsWith("Could not play"))
    }
}
