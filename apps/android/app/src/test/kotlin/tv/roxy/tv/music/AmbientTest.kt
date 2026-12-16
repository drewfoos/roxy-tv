package tv.roxy.tv.music

import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs

/** The player's stage lights and rising discs in numbers (Ambient.kt). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AmbientTest {
    private val w = 412f
    private val h = 915f
    private val palette = intArrayOf(0xFFB04060.toInt(), 0xFF6040C0.toInt(), 0xFF40A0C0.toInt(), 0xFFC0A040.toInt())
    private fun light(c: Int) = CoverColour.luminance(c)

    @Test fun theGroundIsADarkToneOfTheColour() {
        val hsl = FloatArray(3).also { ColorUtils.colorToHSL(Ambient.ground(0xFFFF2020.toInt()), it) }
        assertEquals(0.07f, hsl[2], 0.01f)
        assertTrue("its colour held down: ${hsl[1]}", hsl[1] <= 0.46f)
        assertEquals(0f, abs(hsl[0] - 0f).coerceAtMost(abs(hsl[0] - 360f)), 2f)
        val shifted = FloatArray(3).also { ColorUtils.colorToHSL(Ambient.ground(0xFFFF2020.toInt(), shift = 0.05f), it) }
        assertEquals(0.12f, shifted[2], 0.01f)
    }

    @Test fun aGlowFadesByItsSteps() {
        assertEquals(1f, Ambient.glowAt(0f), 0f)
        assertEquals(0.72f, Ambient.glowAt(0.22f), 0.0001f)
        assertEquals("straight between two steps", (0.72f + 0.36f) / 2, Ambient.glowAt(0.35f), 0.0001f)
        assertEquals(0.12f, Ambient.glowAt(0.74f), 0.0001f)
        assertEquals(0f, Ambient.glowAt(1f), 0f)
        assertEquals("nothing past its rim", 0f, Ambient.glowAt(1.7f), 0f)
    }

    @Test fun aBeamIsBrightestAtItsMiddleAndNothingPastIt() {
        val up = Ambient.Beam(200f, 900f, angle = 0f, radius = 500f, across = 0.3f, alpha = 0.5f, colour = palette[0])
        // Its middle is 0.9 of the radius up from where it hangs.
        assertEquals(0.5f, Ambient.beamAt(up, 200f, 450f), 0.001f)
        assertEquals("narrow across", 0f, Ambient.beamAt(up, 200f + 0.3f * 500f + 1f, 450f), 0f)
        assertTrue("long along", Ambient.beamAt(up, 200f, 450f - 400f) > 0f)
        assertEquals("nothing below where it hangs, far down", 0f, Ambient.beamAt(up, 200f, 900f + 200f), 0f)
        // Turned half round, it hangs down.
        val down = Ambient.Beam(200f, 0f, angle = PI.toFloat(), radius = 500f, across = 0.3f, alpha = 1f, colour = palette[0])
        assertEquals(1f, Ambient.beamAt(down, 200f, 450f), 0.001f)
        // Turned an eighth clockwise, it leans up and to the right: its middle there, and nothing where a turn the other way would put it.
        val slant = Ambient.Beam(0f, 900f, angle = (PI / 4).toFloat(), radius = 500f, across = 0.3f, alpha = 1f, colour = palette[0])
        val reach = 0.9f * 500f
        assertEquals(1f, Ambient.beamAt(slant, reach * kotlin.math.sin(PI / 4).toFloat(), 900f - reach * kotlin.math.cos(PI / 4).toFloat()), 0.001f)
        assertEquals(0f, Ambient.beamAt(slant, -reach * kotlin.math.sin(PI / 4).toFloat(), 900f - reach * kotlin.math.cos(PI / 4).toFloat()), 0f)
        // Turned a quarter clockwise, it points right.
        val right = Ambient.Beam(0f, 400f, angle = (PI / 2).toFloat(), radius = 500f, across = 0.3f, alpha = 1f, colour = palette[0])
        assertEquals(1f, Ambient.beamAt(right, 450f, 400f), 0.001f)
    }

    @Test fun theSpotlightsSweepAndTheSwingingBeamsComeToRest() {
        for (t in listOf(0f, 7f, 33f, 120f)) {
            val beams = Ambient.beams(w, h, t, age = 100f, glow = 0f, palette = palette)
            assertEquals(6, beams.size)
            for ((i, b) in beams.take(3).withIndex()) {
                assertEquals("spotlight $i hangs below the foot", h * 1.04f, b.y, 0.01f)
                assertTrue("spotlight $i points up, 0.45 each way at most: ${b.angle}", abs(b.angle) <= 0.4501f)
            }
            assertTrue("the fourth hangs from the top, pointing down", abs(beams[3].angle - PI.toFloat()) <= 0.4501f && beams[3].y < 0f)
            for ((i, b) in beams.drop(4).withIndex()) {
                val rest = Ambient.SWINGS[i].rest
                assertTrue("swinging beam $i at rest, swaying a little: ${b.angle} vs $rest", abs(b.angle - rest) <= 0.0601f)
            }
            for (b in beams.take(4)) assertTrue("a spotlight lit 0.42 and 0.12 either way: ${b.alpha}", b.alpha in 0.2999f..0.5401f)
            for (b in beams.drop(4)) assertTrue("a swinging beam 0.85 of that: ${b.alpha}", b.alpha in 0.2549f..0.4591f)
        }
        val opening = Ambient.beams(w, h, 0f, age = 0f, glow = 0f, palette = palette)
        assertEquals("the first swings in from where it starts", Ambient.SWINGS[0].from + 0.06f * kotlin.math.sin(Ambient.SWINGS[0].phase), opening[4].angle, 0.001f)
        val half = Ambient.beams(w, h, 0f, age = 1.1f, glow = 0f, palette = palette)
        assertTrue("half way in time it is mostly there (eased out)", abs(half[4].angle - Ambient.SWINGS[0].rest) < abs(Ambient.SWINGS[0].from - Ambient.SWINGS[0].rest) * 0.1f)
    }

    @Test fun theMusicMakesTheLightsGlow() {
        val quiet = Ambient.beams(w, h, 5f, 100f, glow = 0f, palette = palette)
        val loud = Ambient.beams(w, h, 5f, 100f, glow = 1f, palette = palette)
        for (i in quiet.indices) {
            assertTrue("brighter", loud[i].alpha > quiet[i].alpha)
            assertTrue("and wider", loud[i].across > quiet[i].across)
        }
        val discsQuiet = Ambient.discs(w, h, 30f, 0f, palette)
        val discsLoud = Ambient.discs(w, h, 30f, 1f, palette)
        assertTrue(discsQuiet.indices.all { discsLoud[it].alpha >= discsQuiet[it].alpha })
    }

    @Test fun theDiscsRiseAndFadeInFromTheFieldsFoot() {
        val before = Ambient.discs(w, h, 10f, 0f, palette)
        val after = Ambient.discs(w, h, 12f, 0f, palette)
        for (i in before.indices) {
            // (One that has just left the top starts again at the foot.)
            if (after[i].y <= before[i].y + 1f) assertTrue("disc $i rises", after[i].y < before[i].y)
            assertTrue("never below the field", after[i].y <= h * Ambient.FIELD + 0.01f)
        }
        val nearest = Ambient.DOTS.indexOfFirst { it.depth == Ambient.DOTS.maxOf { d -> d.depth } }
        val farthest = Ambient.DOTS.indexOfFirst { it.depth == Ambient.DOTS.minOf { d -> d.depth } }
        assertTrue("the near ones are larger", before[nearest].radius > before[farthest].radius)
        // A disc just come in at the field's foot is not seen yet.
        val start = Ambient.discs(w, h, 0f, 0f, palette)
        for ((i, d) in start.withIndex()) {
            val entered = ((h * Ambient.FIELD - d.y) / (h * Ambient.FIELD * Ambient.FADE_IN)).coerceIn(0f, 1f)
            assertTrue("disc $i: no brighter than it has come in", d.alpha <= entered + 0.0001f)
        }
    }

    @Test fun lightAddsToTheGroundAndNeverPassesWhite() {
        val m = Ambient.moment(Ambient.LIGHTS, w, h, 3f, 100f, 1f, palette)
        val ground = Ambient.ground(palette[0])
        // Far outside every beam, the ground.
        val far = Ambient.Moment(Ambient.LIGHTS, w, h, emptyList(), emptyList(), ground, ground)
        assertEquals(ground, Ambient.colourAt(far, 100f, 100f))
        for (x in listOf(0f, 100f, 206f, 300f, 412f)) for (y in listOf(0f, 200f, 457f, 700f, 915f)) {
            val c = Ambient.colourAt(m, x, y)
            assertTrue("never darker than the ground at ($x, $y)", light(c) >= light(ground) - 0.001f)
        }
        // Light is screened over what is there: a grey light at its middle on a grey ground is half way from the ground to white, not added on.
        val grey = 0xFF808080.toInt()
        val screened = Ambient.Moment(Ambient.LIGHTS, w, h, listOf(Ambient.Beam(200f, 900f, 0f, 500f, 0.3f, 1f, grey)), emptyList(), grey, grey)
        assertEquals(0xFFC0C0C0.toInt(), Ambient.colourAt(screened, 200f, 450f))
        // Many strong lights in one place: white at most.
        val white = Ambient.Moment(Ambient.LIGHTS, w, h, List(8) { Ambient.Beam(200f, 900f, 0f, 500f, 0.3f, 1f, 0xFFFFFFFF.toInt()) }, emptyList(), ground, ground)
        assertEquals(0xFFFFFFFF.toInt(), Ambient.colourAt(white, 200f, 450f))
        // The discs' ground runs from one tone at the top to another at the foot.
        val bokeh = Ambient.moment(Ambient.BOKEH, w, h, 0f, 0f, 0f, palette)
        assertEquals(Ambient.ground(palette[0]), bokeh.top)
        assertEquals(Ambient.ground(palette[1], shift = 0.05f), bokeh.foot)
    }

    @Test fun theLightestFoundIsAsLightAsAnythingDrawnThere() {
        for ((kind, columns) in listOf(Ambient.LIGHTS to 16, Ambient.BOKEH to 28)) {
            val (verts, indices) = Mesh.grid(w, h, columns)
            val out = IntArray(verts.size / 2)
            val random = java.util.Random(7)
            repeat(60) {
                val t = random.nextFloat() * 300f
                val m = Ambient.moment(kind, w, h, t, t, 1f, palette)
                Ambient.colours(m, verts, out)
                for ((from, to) in listOf(0f to 0.14f, 0.6f to 1f)) {
                    val most = Ambient.lightestIn(m, columns, from, to)
                    // What is drawn at a point is its triangle's corners' colours, mixed by where it lies between them.
                    repeat(200) {
                        val x = random.nextFloat() * w
                        val y = h * (from + random.nextFloat() * (to - from))
                        val c = drawnAt(x, y, verts, indices, out)
                        for (shift in listOf(16, 8, 0)) assertTrue("$kind at $t s, ($x, $y)", ((c shr shift) and 0xFF) <= ((most shr shift) and 0xFF))
                    }
                }
            }
        }
    }

    /** The colour drawVertices gives the point ([x], [y]): the triangle it lies in, its corners' colours mixed by the point's weights. */
    private fun drawnAt(x: Float, y: Float, verts: FloatArray, indices: ShortArray, colours: IntArray): Int {
        for (t in indices.indices step 3) {
            val (a, b, c) = Triple(indices[t].toInt(), indices[t + 1].toInt(), indices[t + 2].toInt())
            val (ax, ay, bx, by, cx, cy) = listOf(verts[a * 2], verts[a * 2 + 1], verts[b * 2], verts[b * 2 + 1], verts[c * 2], verts[c * 2 + 1])
            val d = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
            val wa = ((by - cy) * (x - cx) + (cx - bx) * (y - cy)) / d
            val wb = ((cy - ay) * (x - cx) + (ax - cx) * (y - cy)) / d
            val wc = 1f - wa - wb
            if (wa >= -1e-4f && wb >= -1e-4f && wc >= -1e-4f) {
                fun ch(shift: Int) = (((colours[a] shr shift) and 0xFF) * wa + ((colours[b] shr shift) and 0xFF) * wb + ((colours[c] shr shift) and 0xFF) * wc).toInt().coerceIn(0, 255)
                return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        error("($x, $y) lies in no triangle")
    }

    private operator fun <T> List<T>.component6(): T = this[5]

    @Test fun aGridIsColouredAtItsCorners() {
        val (verts, _) = Mesh.grid(w, h, 16)
        val out = IntArray(verts.size / 2)
        val m = Ambient.moment(Ambient.LIGHTS, w, h, 4f, 100f, 0.5f, palette)
        Ambient.colours(m, verts, out)
        for (i in out.indices step 37) assertEquals(Ambient.colourAt(m, verts[i * 2], verts[i * 2 + 1]), out[i])
    }
}
