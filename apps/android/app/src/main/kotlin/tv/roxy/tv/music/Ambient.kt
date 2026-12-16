package tv.roxy.tv.music

import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The player's two other moving backgrounds, after Namida's (namida-effects.md;
 * effects.ambient.dart, rebuilt from its numbers): "Lights", stage spotlights in the
 * cover's colours, and "Bokeh", soft discs of them rising. Pure numbers: the colour of any
 * point at any moment ([colourAt]); the screen draws them over a grid of triangles
 * (Backdrop.kt), and the words' shading is found from the same numbers at the same corners
 * ([lightestIn]), so what is drawn and what the words are shaded for cannot part.
 *
 * Sizes are in the box's own units ([w] by [h]); [seconds] runs while the player is open,
 * [age] is how long it has been open (the swinging beams swing in), [glow] is the music's
 * level (0-1), [palette] the mesh's four colours (Mesh.palette).
 */
object Ambient {
    const val LIGHTS = "lights"
    const val BOKEH = "bokeh"

    /** The dark ground a scene lies on: the colour's hue, its saturation at most 0.45, lightness 0.07 (and [shift] more). */
    fun ground(colour: Int, shift: Float = 0f): Int {
        val hsl = FloatArray(3).also { ColorUtils.colorToHSL(colour, it) }
        return ColorUtils.HSLToColor(floatArrayOf(hsl[0], min(hsl[1], 0.45f), 0.07f + shift))
    }

    // ---- lights

    /** A spotlight: hung from the foot (or the top) at [pivot] across, sweeping 0.45 rad each way at [pace], breathing at [breath]. */
    class Spot(val pivot: Float, val top: Boolean, val pace: Float, val breath: Float, val phase: Float)

    /** A beam hung from the top that swings in when the player opens, from [from] to [rest] (radians; π is straight down), over 2.2 s. */
    class Swing(val pivot: Float, val from: Float, val rest: Float, val pace: Float, val breath: Float, val phase: Float)

    val SPOTS = listOf(
        Spot(0.15f, top = false, pace = 0.21f, breath = 0.16f, phase = 0.0f),
        Spot(0.50f, top = false, pace = 0.25f, breath = 0.12f, phase = 2.1f),
        Spot(0.85f, top = false, pace = 0.29f, breath = 0.18f, phase = 4.0f),
        Spot(0.50f, top = true, pace = 0.34f, breath = 0.13f, phase = 5.3f),
    )
    val SWINGS = listOf(
        Swing(0.20f, from = 2.53f, rest = 3.09f, pace = 0.09f, breath = 0.14f, phase = 1.1f),
        Swing(0.30f, from = 1.05f, rest = 2.81f, pace = 0.11f, breath = 0.17f, phase = 3.2f),
    )

    /** How long a swinging beam takes to come to rest after the player opens. */
    const val SWING_SECONDS = 2.2f

    /**
     * A light seen from the stage: a soft glow (a circle of [radius] squeezed across to
     * [across] of it, its middle 0.9 of the radius out from the pivot) hung from ([x], [y]),
     * turned by [angle] (0 points up, π down; clockwise), lit to [alpha], in [colour].
     */
    class Beam(val x: Float, val y: Float, val angle: Float, val radius: Float, val across: Float, val alpha: Float, val colour: Int) {
        internal val cos = cos(angle)
        internal val sin = sin(angle)
    }

    fun beams(w: Float, h: Float, seconds: Float, age: Float, glow: Float, palette: IntArray): List<Beam> {
        val swell = 1f + 0.06f * glow
        val lift = 0.2f * glow
        val out = ArrayList<Beam>(SPOTS.size + SWINGS.size)
        for ((i, s) in SPOTS.withIndex()) {
            val alpha = (0.42f + 0.12f * sin(seconds * s.breath + s.phase) + lift).coerceIn(0f, 1f)
            val angle = (if (s.top) PI.toFloat() else 0f) + 0.45f * sin(seconds * s.pace + s.phase)
            out += Beam(w * s.pivot, if (s.top) -h * 0.04f else h * 1.04f, angle, h * 0.6f, 0.3f * swell, alpha, palette[i % palette.size])
        }
        for ((i, s) in SWINGS.withIndex()) {
            val progress = (max(0f, age - i * 0.04f) / SWING_SECONDS).coerceAtMost(1f)
            val left = (1f - progress).let { it * it * it * it }
            val alpha = ((0.42f + 0.12f * sin(seconds * s.breath + s.phase) + lift) * 0.85f).coerceIn(0f, 1f)
            val angle = s.rest + (s.from - s.rest) * left + 0.06f * sin(seconds * s.pace + s.phase)
            out += Beam(w * s.pivot, -h * 0.04f, angle, max(w, h) * 0.7f, 0.35f * swell, alpha, palette[(i + 1) % palette.size])
        }
        return out
    }

    /** How strongly [b] lights the point ([px], [py]): its glow's alpha there (0 outside it), times its own. */
    fun beamAt(b: Beam, px: Float, py: Float): Float {
        val dx = px - b.x
        val dy = py - b.y
        val lx = (dx * b.cos + dy * b.sin) / b.across
        val ly = -dx * b.sin + dy * b.cos + 0.9f * b.radius
        return glowAt(sqrt(lx * lx + ly * ly) / b.radius) * b.alpha
    }

    /** A glow's alpha at [d] of its radius from its middle: 1, 0.72, 0.36, 0.12, 0 at 0, 0.22, 0.48, 0.74, 1, straight between. */
    fun glowAt(d: Float): Float = stepped(d, GLOW_AT, GLOW_ALPHA)

    private val GLOW_AT = floatArrayOf(0f, 0.22f, 0.48f, 0.74f, 1f)
    private val GLOW_ALPHA = floatArrayOf(1f, 0.72f, 0.36f, 0.12f, 0f)

    // ---- bokeh

    /** A disc: where it starts ([x], [y] of the field), how near ([depth]: nearer is larger and fainter), how fast it rises, sways and twinkles. */
    class Dot(val x: Float, val y: Float, val depth: Float, val rise: Float, val sway: Float, val swayPace: Float, val twinkle: Float, val phase: Float)

    val DOTS = listOf(
        Dot(0.14f, 0.10f, 0.85f, 0.0060f, 0.030f, 0.11f, 0.21f, 0.0f),
        Dot(0.82f, 0.22f, 0.30f, 0.0110f, 0.020f, 0.16f, 0.33f, 1.3f),
        Dot(0.46f, 0.35f, 0.60f, 0.0080f, 0.040f, 0.09f, 0.26f, 2.6f),
        Dot(0.26f, 0.52f, 0.15f, 0.0130f, 0.025f, 0.19f, 0.38f, 3.4f),
        Dot(0.70f, 0.60f, 0.95f, 0.0050f, 0.035f, 0.08f, 0.18f, 4.2f),
        Dot(0.90f, 0.74f, 0.45f, 0.0090f, 0.020f, 0.14f, 0.29f, 5.0f),
        Dot(0.08f, 0.84f, 0.55f, 0.0085f, 0.030f, 0.12f, 0.24f, 5.9f),
        Dot(0.56f, 0.92f, 0.25f, 0.0120f, 0.025f, 0.17f, 0.35f, 0.7f),
        Dot(0.36f, 0.04f, 0.70f, 0.0070f, 0.040f, 0.10f, 0.22f, 2.0f),
    )

    /** The part of the height the discs rise through (from its foot to the top), and the part of that they fade in over. */
    const val FIELD = 0.7f
    const val FADE_IN = 0.3f

    /** A disc as it is now: its middle, its radius, its alpha, its colour, and where its bright middle ends ([edge] of the radius). */
    class Disc(val x: Float, val y: Float, val radius: Float, val alpha: Float, val colour: Int, val edge: Float)

    fun discs(w: Float, h: Float, seconds: Float, glow: Float, palette: IntArray): List<Disc> {
        val field = h * FIELD
        val fadeIn = field * FADE_IN
        val paced = seconds * 0.5f
        return DOTS.mapIndexed { i, d ->
            val radius = min(w, h) * (0.08f + 0.16f * d.depth)
            val risen = ((d.y + paced * d.rise) % 1f + 1f) % 1f
            val y = field - risen * (field + radius)
            val x = w * (d.x + d.sway * sin(paced * d.swayPace + d.phase))
            val twinkle = 0.7f + 0.3f * sin(paced * d.twinkle + d.phase)
            val near = 0.75f + (0.5f - 0.75f) * d.depth
            val entered = ((field - y) / fadeIn).coerceIn(0f, 1f)
            Disc(x, y, radius, ((near * twinkle + 0.2f * glow) * entered).coerceIn(0f, 1f), palette[i % palette.size], 0.3f - 0.15f * d.depth)
        }
    }

    /** How strongly [d] colours the point ([px], [py]): 1 to 0.8 across its bright middle, 0.35 half way out from there, 0 at its rim; times its own alpha. */
    fun discAt(d: Disc, px: Float, py: Float): Float {
        val dx = px - d.x
        val dy = py - d.y
        val r = sqrt(dx * dx + dy * dy) / d.radius
        if (r >= 1f) return 0f
        return stepped(r, floatArrayOf(0f, d.edge, (d.edge + 1f) / 2f, 1f), floatArrayOf(1f, 0.8f, 0.35f, 0f)) * d.alpha
    }

    // ---- both

    /** A moment of a scene: what lies where, made once a frame and read at every corner of the grid. */
    class Moment(val kind: String, val w: Float, val h: Float, val beams: List<Beam>, val discs: List<Disc>, val top: Int, val foot: Int)

    fun moment(kind: String, w: Float, h: Float, seconds: Float, age: Float, glow: Float, palette: IntArray): Moment =
        if (kind == LIGHTS) {
            val ground = ground(palette[0])
            Moment(kind, w, h, beams(w, h, seconds, age, glow, palette), emptyList(), ground, ground)
        } else {
            Moment(kind, w, h, emptyList(), discs(w, h, seconds, glow, palette), ground(palette[0]), ground(palette[1 % palette.size], shift = 0.05f))
        }

    /**
     * The colour of the point ([px], [py]) at [m]: the ground (the bokeh's runs from one
     * tone at the top to another at the foot), and over it every light screened (as light
     * adds to light: it never darkens, and never passes white).
     */
    fun colourAt(m: Moment, px: Float, py: Float): Int {
        val t = (py / m.h).coerceIn(0f, 1f)
        var r = mix((m.top shr 16) and 0xFF, (m.foot shr 16) and 0xFF, t)
        var g = mix((m.top shr 8) and 0xFF, (m.foot shr 8) and 0xFF, t)
        var b = mix(m.top and 0xFF, m.foot and 0xFF, t)
        fun screen(colour: Int, a: Float) {
            if (a <= 0f) return
            r += ((colour shr 16) and 0xFF) / 255f * a * (1f - r)
            g += ((colour shr 8) and 0xFF) / 255f * a * (1f - g)
            b += (colour and 0xFF) / 255f * a * (1f - b)
        }
        for (beam in m.beams) screen(beam.colour, beamAt(beam, px, py))
        for (disc in m.discs) screen(disc.colour, discAt(disc, px, py))
        return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    /** Every corner of a grid ([verts]: x, y pairs) at [m], into [out]. */
    fun colours(m: Moment, verts: FloatArray, out: IntArray) {
        for (i in out.indices) out[i] = colourAt(m, verts[i * 2], verts[i * 2 + 1])
    }

    /**
     * The lightest the moment [m] shows from [from] to [to] of the height, as drawn over a
     * grid of [columns] (Mesh.grid): the most of each channel over the grid's corners there
     * and a row beyond each side. A triangle's colour runs between its corners', so nothing
     * drawn there is lighter. What the words there are shaded for (with [m] at the loudest,
     * so the music never outruns it).
     */
    fun lightestIn(m: Moment, columns: Int, from: Float, to: Float): Int {
        val rows = Mesh.rowsFor(m.w, m.h, columns)
        val first = ((from * rows).toInt() - 1).coerceAtLeast(0)
        val last = (kotlin.math.ceil(to * rows).toInt() + 1).coerceAtMost(rows)
        var r = 0
        var g = 0
        var b = 0
        for (row in first..last) for (col in 0..columns) {
            val c = colourAt(m, m.w * col / columns, m.h * row / rows)
            r = max(r, (c shr 16) and 0xFF)
            g = max(g, (c shr 8) and 0xFF)
            b = max(b, c and 0xFF)
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun stepped(d: Float, at: FloatArray, values: FloatArray): Float {
        if (d <= at[0]) return values[0]
        for (i in 1 until at.size) {
            if (d <= at[i]) {
                val span = at[i] - at[i - 1]
                val f = if (span <= 0f) 1f else (d - at[i - 1]) / span
                return values[i - 1] + (values[i] - values[i - 1]) * f
            }
        }
        return values.last()
    }

    private fun mix(a: Int, b: Int, t: Float): Float = (a + (b - a) * t) / 255f
    private fun channel(v: Float): Int = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
}
