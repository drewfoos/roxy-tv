package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * The music side's colours are all made from one colour, which will be the cover of what
 * plays: whatever that colour is, the page stays dark and what is written on it readable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicLookTest {
    /** Covers of every kind: full colours, pale and dark ones, and those with no colour at all. */
    private val seeds = mapOf(
        "Roxy's blue" to RoxyColors.accent,
        "red" to Color(0xFFFF0000), "yellow" to Color(0xFFFFFF00), "green" to Color(0xFF00FF00), "cyan" to Color(0xFF00FFFF), "blue" to Color(0xFF0000FF), "magenta" to Color(0xFFFF00FF),
        "white" to Color.White, "black" to Color.Black, "grey" to Color(0xFF808080),
        "a dark brown" to Color(0xFF3A2416), "a pale pink" to Color(0xFFF6D5DE), "a deep navy" to Color(0xFF060B2A),
    )

    /** How far apart two colours are for the eye (WCAG): 4.5 is what small text needs. */
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun thePageAndItsCardsAreDarkWhateverTheCover() {
        for ((name, seed) in seeds) {
            val look = MusicLook(seed)
            assertTrue("$name: the page is nearly black (${look.page.luminance()})", look.page.luminance() < 0.02f)
            assertTrue("$name: a card is dark (${look.card.luminance()})", look.card.luminance() < 0.05f)
            assertTrue("$name: so is what is chosen (${look.pill.luminance()})", look.pill.luminance() < 0.12f)
            val steps = listOf(look.page, look.card, look.cardHigh, look.pill).map { it.luminance() }
            assertEquals("$name: each surface is lighter than the one it lies on", steps.sorted(), steps)
            assertTrue("$name: and can be told from it", steps.zipWithNext().all { (under, over) -> over - under > 0.003f })
        }
    }

    @Test fun wordsAreReadableOnEverySurfaceWhateverTheCover() {
        for ((name, seed) in seeds) {
            val look = MusicLook(seed)
            for ((what, surface) in listOf("the page" to look.page, "a card" to look.card, "a raised card" to look.cardHigh)) {
                assertTrue("$name: a title on $what (${contrast(look.text, surface)})", contrast(look.text, surface) >= 7f)
                assertTrue("$name: a second line on $what (${contrast(look.soft, surface)})", contrast(look.soft, surface) >= 4.5f)
                assertTrue("$name: what stands out on $what (${contrast(look.accent, surface)})", contrast(look.accent, surface) >= 4.5f)
            }
            // A drawing needs less than small words do: 3.
            assertTrue("$name: the current tab's icon on its pill (${contrast(look.accent, look.pill)})", contrast(look.accent, look.pill) >= 3f)
            assertTrue("$name: its name on the bar", contrast(look.text, look.card) >= 7f)
            assertTrue("$name: a word on a filled button (${contrast(look.onAccent, look.accent)})", contrast(look.onAccent, look.accent) >= 4.5f)
        }
    }

    @Test fun theColourIsTheCoversAndACoverWithNoneGivesGreys() {
        fun hue(c: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(c.toArgb(), it) }
        val red = MusicLook(Color(0xFFFF0000))
        val blue = MusicLook(Color(0xFF0000FF))
        assertEquals("a red cover's cards are red", 0f, hue(red.card)[0], 2f)
        assertEquals("a blue cover's are blue", 240f, hue(blue.card)[0], 2f)
        assertTrue("and they differ", red.card != blue.card && red.accent != blue.accent)
        for (seed in listOf(Color.White, Color.Black, Color(0xFF808080))) {
            val look = MusicLook(seed)
            for (c in listOf(look.page, look.card, look.cardHigh, look.pill, look.accent, look.soft)) assertEquals("no colour to take", 0f, hue(c)[1], 0.001f)
        }
    }

    @Test fun whileNothingPlaysTheLookIsRoxysBlue() {
        assertEquals(MusicLook(RoxyColors.accent), MusicLook.Resting)
        assertEquals("the same colour is the same look", MusicLook(Color(0xFF123456)), MusicLook(Color(0xFF123456)))
    }
}
