package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The colour a cover gives the music's side (music/CoverColour.kt): which of a picture's
 * colours are mixed, and how the mix is made fit to write on.
 */
class CoverColourTest {
    private fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)
    private fun pixels(vararg runs: Pair<Int, Int>): IntArray = runs.flatMap { (colour, n) -> List(n) { colour or (0xFF shl 24) } }.toIntArray()

    @Test fun thePicturesFullestColoursAreMixedEachCountedOnce() {
        assertEquals("one colour is itself", "#204080", hex(CoverColour.mix(pixels(0x204080 to 50))!!))
        // A large flat background does not drown the rest: two colours, however unequal, meet in the middle.
        assertEquals("#808080", hex(CoverColour.mix(pixels(0x000000 to 900, 0xFFFFFF to 100))!!))
        // Pixels that are nearly the same are one colour: their mean, counted once.
        assertEquals("#800808", hex(CoverColour.mix(pixels(0xF00000 to 10, 0xFE0000 to 10, 0x081010 to 20))!!))
    }

    @Test fun onlyTheTenFullestColoursCountAndAClearPictureHasNone() {
        // Ten greys with many pixels each, and twenty reds with one each: the reds are not among the ten.
        val greys = (0 until 10).map { (it * 0x10 * 0x010101) to 100 }
        val reds = (1..15).map { ((it * 0x10) shl 16) or 0x0F to 1 }
        val mix = CoverColour.mix(pixels(*(greys + reds).toTypedArray()))!!
        assertEquals("the mean of the ten greys", "#484848", hex(mix))
        assertNull(CoverColour.mix(IntArray(0)))
        assertNull("pixels that are clear are not there", CoverColour.mix(intArrayOf(0x00FF0000, 0x10FF0000)))
    }

    @Test fun theMixIsBroughtToOneLightnessWithItsHueKept() {
        val pale = CoverColour.settled(0xFF9FC4E8.toInt())
        val dark = CoverColour.settled(0xFF3A78B8.toInt())
        assertEquals(0.40f, CoverColour.hsl(pale).third, 0.01f)
        assertEquals(0.40f, CoverColour.hsl(dark).third, 0.01f)
        assertEquals("the hue is the cover's", CoverColour.hsl(0xFF9FC4E8.toInt()).first, CoverColour.hsl(pale).first, 1.5f)
        assertEquals(CoverColour.hsl(0xFF3A78B8.toInt()).second, CoverColour.hsl(dark).second, 0.02f)
        // A colour that was read from the source's own worked example: a blue at lightness 0.4.
        assertEquals("#335599", hex(CoverColour.fromHsl(220f, 0.5f, 0.40f)))
        assertEquals(0.64f, CoverColour.hsl(CoverColour.settled(0xFF2D7FD3.toInt(), CoverColour.RESTING_LIGHTNESS)).third, 0.01f)
    }

    @Test fun aMixThatIsNearlyBlackOrWhiteIsLeftAsItIs() {
        assertEquals("#0A0C0E", hex(CoverColour.settled(0xFF0A0C0E.toInt())))
        assertEquals("#FAFAF5", hex(CoverColour.settled(0xFFFAFAF5.toInt())))
        // The player's own default (a dark brown) is under the line, and stays.
        assertTrue(CoverColour.luminance(0xFF43362B.toInt()) <= 0.1f)
        assertEquals("#43362B", hex(CoverColour.settled(0xFF43362B.toInt(), CoverColour.RESTING_LIGHTNESS)))
        assertEquals(1f, CoverColour.luminance(0xFFFFFFFF.toInt()), 0.001f)
        assertEquals(0f, CoverColour.luminance(0xFF000000.toInt()), 0.001f)
    }

    @Test fun aColourToWriteOnIsNeverTooBrightForWhiteWords() {
        fun contrastWithWhite(c: Int) = 1.05f / (CoverColour.luminance(c) + 0.05f)
        for (cover in listOf(0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFF3A2416, 0xFFF6D5DE, 0xFF3EA6FF).map { it.toInt() }) {
            val fill = CoverColour.forWords(cover)
            assertTrue(hex(cover) + " gives " + hex(fill) + ": white words on it", contrastWithWhite(fill) >= 5.5f)
            assertTrue(CoverColour.hsl(fill).third <= 0.401f)
        }
        // A hue that is dark enough at the usual lightness is at the usual lightness; a bright one is lower.
        assertEquals(0.40f, CoverColour.hsl(CoverColour.forWords(0xFF0000FF.toInt())).third, 0.01f)
        assertTrue(CoverColour.hsl(CoverColour.forWords(0xFFFFFF00.toInt())).third < 0.30f)
        assertEquals("the hue is kept", 60f, CoverColour.hsl(CoverColour.forWords(0xFFFFFF00.toInt())).first, 1.5f)
        assertEquals("a cover with no colour gives a grey", 0f, CoverColour.hsl(CoverColour.forWords(0xFFFFFFFF.toInt())).second, 0.001f)
    }

    @Test fun aLayerOfAColourOverAnotherIsTheirBlend() {
        // The figures of the source's worked example: a card is 11.2% of the colour over a dark grey, a row 14.4%.
        assertEquals("#252930", hex(CoverColour.blend(0xFF335599.toInt(), 0.112f, 0xFF232323.toInt())))
        assertEquals("#252A34", hex(CoverColour.blend(0xFF335599.toInt(), 0.144f, 0xFF232323.toInt())))
        assertEquals("#272524", hex(CoverColour.blend(0xFF43362B.toInt(), 0.112f, 0xFF232323.toInt())))
        assertEquals("#232323", hex(CoverColour.blend(0xFF335599.toInt(), 0f, 0xFF232323.toInt())))
        assertEquals("#335599", hex(CoverColour.blend(0xFF335599.toInt(), 1f, 0xFF232323.toInt())))
    }

    // ---- what the player's background reads of a cover

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test fun theLightestPatchIsTheLightestWithinWhereItLooks() {
        val px = IntArray(64) { black }
        for (y in 2..3) for (x in 4..5) px[y * 8 + x] = white
        assertEquals("the white patch (row 1, column 2)", white, CoverColour.lightest(px, 8, 0 until 4, 0 until 4))
        assertEquals("not looked for below it", black, CoverColour.lightest(px, 8, 2 until 4, 0 until 4))
        assertEquals("nor to its left", black, CoverColour.lightest(px, 8, 0 until 4, 0 until 2))
        // A patch is its pixels' mean: one white pixel of four is a dark grey.
        val one = IntArray(64) { black }.also { it[0] = white }
        assertEquals(0xFF3F3F3F.toInt(), CoverColour.lightest(one, 8, 0 until 1, 0 until 1))
    }

    @Test fun aCoversOwnVividColoursAreTakenMostFirstApartInHue() {
        val red = 0xFFE02020.toInt()
        val nearRed = 0xFFE04020.toInt()
        val blue = 0xFF2040E0.toInt()
        val grey = 0xFF808080.toInt()
        val px = IntArray(100) { i -> when { i < 50 -> red; i < 60 -> nearRed; i < 85 -> blue; else -> grey } }
        val vivid = CoverColour.vivid(px)
        assertEquals("red, then blue: the near red is too near, the grey no colour", listOf(red, blue), vivid)
        assertTrue("a picture of greys has none", CoverColour.vivid(IntArray(16) { if (it % 2 == 0) grey else white }).isEmpty())
        assertTrue("nor one nearly black", CoverColour.vivid(IntArray(16) { 0xFF200000.toInt() }).isEmpty())
        val many = IntArray(120) { i -> listOf(0xFFE02020, 0xFF20E020, 0xFF2020E0, 0xFFE0E020, 0xFFE020E0)[i / 24].toInt() }
        assertEquals("three at most", 3, CoverColour.vivid(many).size)
    }
}
