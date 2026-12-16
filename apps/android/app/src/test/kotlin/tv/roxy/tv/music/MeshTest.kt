package tv.roxy.tv.music

import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/** The player's moving background in numbers (Mesh.kt). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeshTest {
    private fun hsl(c: Int) = FloatArray(3).also { ColorUtils.colorToHSL(c, it) }
    private fun hueApart(a: Float, b: Float) = ((a - b) % 360f + 540f) % 360f - 180f

    @Test fun thePaletteIsFourSoftTurnsOfTheCover() {
        val seed = 0xFF9A4A32.toInt()
        val palette = Mesh.palette(seed)
        assertEquals(4, palette.size)
        val from = hsl(seed)
        listOf(0f, 14f, -14f, 26f).forEachIndexed { i, turn -> assertEquals("colour $i", turn, hueApart(hsl(palette[i])[0], from[0]), 1.5f) }
        assertTrue("its colours differ", palette.toSet().size == 4)
        for (c in palette) {
            val (_, s, l) = hsl(c).toList()
            assertTrue("saturation $s", s in 0.21f..0.56f)
            assertTrue("lightness $l", l in 0.34f..0.69f)
        }
    }

    @Test fun aCoverOfSeveralColoursDriftsInSeveral() {
        val seed = 0xFF6A3AC8.toInt()
        val pink = 0xFFE020A0.toInt()
        val cyan = 0xFF20C0E0.toInt()
        val plain = Mesh.palette(seed)
        val mixed = Mesh.palette(seed, listOf(pink, cyan))
        assertEquals("the first is the cover's colour itself", plain[0], mixed[0])
        assertEquals("the fourth has nothing to mix with", plain[3], mixed[3])
        assertTrue("the second leans to the pink", hueApart(hsl(mixed[1])[0], hsl(pink)[0]).let { abs(it) } < abs(hueApart(hsl(plain[1])[0], hsl(pink)[0])))
        assertTrue("the third to the cyan", abs(hueApart(hsl(mixed[2])[0], hsl(cyan)[0])) < abs(hueApart(hsl(plain[2])[0], hsl(cyan)[0])))
        for (c in mixed) assertTrue("still soft: ${hsl(c)[2]}", hsl(c)[2] in 0.34f..0.69f)
        assertTrue("a white cover's own colours do not make it white", Mesh.palette(seed, listOf(0xFFFFFFFF.toInt(), 0xFFFFFFF0.toInt(), 0xFFF0FFFF.toInt())).all { hsl(it)[2] <= 0.69f })
    }

    @Test fun aBlackOrAWhiteCoverStillGivesColoursToMove() {
        for (seed in listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())) {
            for (c in Mesh.palette(seed)) {
                val l = hsl(c)[2]
                assertTrue("never black or white: $l", l in 0.34f..0.69f)
            }
        }
        // A grey cover still gives a little colour; a vivid one is softened.
        for (c in Mesh.palette(0xFF808080.toInt())) assertTrue("grey: ${hsl(c)[1]}", hsl(c)[1] > 0.2f)
        for (c in Mesh.palette(0xFFFF0000.toInt())) assertTrue("pure red: ${hsl(c)[1]}", hsl(c)[1] < 0.57f)
    }

    @Test fun aPointCountsByTheFourthPowerOfHowNearItIs() {
        assertEquals(400f, Mesh.weight(0f), 0.01f)
        assertEquals("1 / (1 + 0.05)²", 1f / (1.05f * 1.05f), Mesh.weight(1f), 0.0001f)
        assertEquals("so a point on a corner counts 441 times one a screen away", 441f, Mesh.weight(0f) / Mesh.weight(1f), 0.5f)
    }

    @Test fun theGridFollowsTheScreensShape() {
        assertEquals("a phone held upright", 26, Mesh.rowsFor(412f, 915f))
        assertEquals("square", 12, Mesh.rowsFor(500f, 500f))
        assertEquals("never fewer than 8", 8, Mesh.rowsFor(915f, 412f))
        assertEquals("never more than 28", 28, Mesh.rowsFor(100f, 2000f))
        val (verts, indices) = Mesh.grid(412f, 915f)
        val corners = (Mesh.COLUMNS + 1) * 27
        assertEquals(corners * 2, verts.size)
        assertEquals("two triangles a cell", Mesh.COLUMNS * 26 * 6, indices.size)
        assertTrue("every triangle joins corners that are there", indices.all { it in 0 until corners })
        // Each triangle is half of one cell: its corners one column and one row apart.
        for (t in indices.indices step 3) {
            val xs = (0..2).map { verts[indices[t + it] * 2] }
            val ys = (0..2).map { verts[indices[t + it] * 2 + 1] }
            assertEquals("triangle ${t / 3} across", 412f / Mesh.COLUMNS, xs.max() - xs.min(), 0.01f)
            assertEquals("triangle ${t / 3} down", 915f / 26, ys.max() - ys.min(), 0.01f)
        }
        assertEquals("the last corner is the screen's", 412f, verts[verts.size - 2], 0.01f)
        assertEquals(915f, verts[verts.size - 1], 0.01f)
    }

    @Test fun oneColourEverywhereIsThatColour() {
        val (verts, _) = Mesh.grid(412f, 915f)
        val out = IntArray(verts.size / 2)
        val c = 0xFF336699.toInt()
        Mesh.colours(412f, 915f, 17f, intArrayOf(c, c, c, c), out)
        for (o in out) for (shift in listOf(16, 8, 0)) assertTrue(abs(((o shr shift) and 0xFF) - ((c shr shift) and 0xFF)) <= 1)
    }

    @Test fun aCornerNearAPointWearsItsColour() {
        val w = 412f
        val h = 915f
        val palette = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFF00.toInt())
        val (verts, _) = Mesh.grid(w, h)
        val out = IntArray(verts.size / 2)
        for (seconds in listOf(0f, 23f, 41f)) {
            Mesh.colours(w, h, seconds, palette, out)
            val (px, py) = Mesh.pointsAt(seconds, w / h)
            for (i in palette.indices) {
                val nearest = out.indices.minBy { k -> val dx = verts[k * 2] / h - px[i]; val dy = verts[k * 2 + 1] / h - py[i]; dx * dx + dy * dy }
                val mine = (palette[i] and 0xFFFFFF)
                val got = out[nearest] and 0xFFFFFF
                // The point's own colour is the larger part of the corner nearest it.
                val share = listOf(16, 8, 0).filter { ((mine shr it) and 0xFF) == 0xFF }.minOf { (got shr it) and 0xFF }
                assertTrue("point $i at $seconds s: ${"%06x".format(got)}", share > 128)
            }
        }
    }

    @Test fun theColoursDrift() {
        val palette = Mesh.palette(0xFF2F6FB0.toInt())
        val (verts, _) = Mesh.grid(412f, 915f)
        val a = IntArray(verts.size / 2).also { Mesh.colours(412f, 915f, 0f, palette, it) }
        val b = IntArray(verts.size / 2).also { Mesh.colours(412f, 915f, 5f, palette, it) }
        val again = IntArray(verts.size / 2).also { Mesh.colours(412f, 915f, 0f, palette, it) }
        assertTrue("five seconds on, the picture is another", !a.contentEquals(b))
        assertTrue("the same moment is the same picture", a.contentEquals(again))
        assertNotEquals("it is not one colour", 1, a.toSet().size)
    }

    @Test fun thePointsDriftSlowly() {
        val aspect = 412f / 915f
        fun apart(a: Float, b: Float): Float {
            val (ax, ay) = Mesh.pointsAt(a, aspect)
            val (bx, by) = Mesh.pointsAt(b, aspect)
            return ax.indices.maxOf { kotlin.math.hypot(ax[it] - bx[it], ay[it] - by[it]) }
        }
        assertTrue("a second moves a point a little: ${apart(0f, 1f)}", apart(0f, 1f) < 0.05f)
        assertTrue("twenty seconds, far: ${apart(0f, 20f)}", apart(0f, 20f) > 0.15f)
    }

    @Test fun aPictureBreathesALittleWithTheMusic() {
        assertEquals(1.04f, Mesh.swell(0f), 0.0001f)
        assertEquals(1.12f, Mesh.swell(1f), 0.0001f)
        assertEquals("never past its most", 1.12f, Mesh.swell(3f), 0.0001f)
        assertEquals("never under its rest", 1.04f, Mesh.swell(-1f), 0.0001f)
    }

    @Test fun theLevelShownRisesQuicklyAndFallsSlowly() {
        val up = Mesh.follow(0f, 1f, 60f)
        val down = 1f - Mesh.follow(1f, 0f, 60f)
        assertTrue("a hit shows at once: $up", up > 0.6f)
        assertTrue("and goes slowly: $down", down < 0.25f)
        assertEquals("no time, no change", 0.3f, Mesh.follow(0.3f, 0.9f, 0f), 0f)
        var shown = 0f
        repeat(200) { shown = Mesh.follow(shown, 0.5f, 16f) }
        assertEquals("it comes to the level and stays there, exactly", 0.5f, shown, 0f)
        assertEquals("near enough is there: no creeping on for ever", 0f, Mesh.follow(0.0009f, 0f, 16f), 0f)
        assertTrue("never past what is heard", Mesh.follow(0.2f, 0.4f, 10_000f) <= 0.4f)
    }
}
