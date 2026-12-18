package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.music.LEVEL_NORMAL
import tv.roxy.tv.ui.components.fitsBeside
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * A row of the music's sheet: its name is never cut for the word beside it; when the two
 * do not fit side by side, the word goes under the name. The volume levelling's "Quiet"
 * was drawn as "…" beside "Songs as loud as each other, a little quieter" (Drew
 * 2026-12-18: "starts with a period?"): the word was measured first and left the name
 * nothing. Real text layout, so that what is cut is what Android cuts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetRowTest {
    @get:Rule val compose = createComposeRule()

    private val sheet = SheetHost()

    /** The sheet asks [ask]; drawn at the first call (a test sets its content once), asked again after. */
    private fun show(ask: SheetAsk) {
        val first = sheet.ask == null
        sheet.show(ask)
        if (first) compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        compose.waitForIdle()
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val node = compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.first()
    }

    private fun box(text: String) = compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Not cut: its last line ends in no "…" (a line's overflow flag is no guide: a one-line text narrower than its room is laid out at the room's width). */
    private fun whole(text: String): Boolean = layoutOf(text).let { r -> !r.isLineEllipsized(r.lineCount - 1) }

    @Test fun levellingsChoicesAreNamedWhole() {
        show(levellingChoices(LEVEL_NORMAL) {})
        for ((_, name, what) in LEVELLINGS) {
            assertEquals("$name is drawn whole", true, whole(name))
            assertEquals("and what it does", true, whole(what))
        }
        for ((_, name, what) in LEVELLINGS) beside(name, what)
    }

    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun onANarrowPhoneToo() {
        show(levellingChoices(LEVEL_NORMAL) {})
        for ((_, name, what) in LEVELLINGS) {
            assertEquals("$name on a narrow phone", true, whole(name) && whole(what))
            beside(name, what)
        }
        show(SheetAsk("Theme", null, listOf(SheetEntry("Theme over everything", detail = "By the calendar: Christmas") {})))
        assertEquals("a theme's row", true, whole("Theme over everything") && whole("By the calendar: Christmas"))
    }

    /** [word] stands beside [name], on one line of its own (Drew: "there shouldn't be overflow make it shorter"). */
    private fun beside(name: String, word: String) {
        val n = box(name)
        val w = box(word)
        assertTrue("$word on the line of $name", w.top < n.bottom && w.bottom > n.top && w.left > n.right)
        assertEquals("$word in one line", 1, layoutOf(word).lineCount)
    }

    @Test fun aWordTooLongToStandBesideItsNameGoesUnderIt() {
        show(SheetAsk("Theme", null, listOf(SheetEntry("Theme over everything", detail = "By the calendar: Christmas and the days around it") {})))
        assertTrue(box("By the calendar: Christmas and the days around it").top >= box("Theme over everything").bottom)
        assertEquals(true, whole("Theme over everything"))
    }

    @Test fun aShortWordStaysBesideItsName() {
        show(SheetAsk("Add to playlist", null, listOf(SheetEntry("Late drives", detail = "12 songs") {})))
        val name = box("Late drives")
        val word = box("12 songs")
        assertTrue("on the same line", word.top < name.bottom && word.bottom > name.top)
        assertTrue("at the row's end", word.left > name.right)
    }

    @Test fun aNameLongerThanTheRowIsTheOneCut() {
        val long = "A playlist with a name far too long for any phone to show in one row"
        show(SheetAsk("Add to playlist", null, listOf(SheetEntry(long, detail = "12 songs") {})))
        assertEquals("the count is whole", true, whole("12 songs"))
        assertFalse("the name is cut", whole(long))
    }

    @Test fun theRule() {
        assertTrue(fitsBeside(300, 12, 100, 188))
        assertFalse(fitsBeside(300, 12, 100, 189))
        assertTrue("a name with no word", fitsBeside(300, 0, 300, 0))
    }
}
