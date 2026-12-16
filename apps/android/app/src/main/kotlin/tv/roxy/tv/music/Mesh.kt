package tv.roxy.tv.music

import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.sin

/**
 * A mesh gradient (Namida's player background "mesh gradient", namida-effects.md, rebuilt):
 * four soft colours of the song's cover, each pulled to a point that drifts slowly, mixed
 * over a grid of triangles by how near each point is. Pure numbers: the screen draws what
 * this works out (ui/phone/music/Backdrop.kt).
 */
object Mesh {
    /** A point's home (0-1 of the screen), how far it sways each way, how fast, from where. */
    class Point(val x: Float, val y: Float, val swayX: Float, val swayY: Float, val paceX: Float, val paceY: Float, val phase: Float)

    /** The four points: a loop of each takes about a minute. */
    val POINTS = listOf(
        Point(0.22f, 0.20f, 0.26f, 0.18f, 0.11f, 0.08f, 0.0f),
        Point(0.78f, 0.30f, 0.22f, 0.24f, 0.07f, 0.12f, 1.7f),
        Point(0.30f, 0.78f, 0.24f, 0.20f, 0.09f, 0.06f, 3.1f),
        Point(0.76f, 0.74f, 0.20f, 0.26f, 0.12f, 0.09f, 4.6f),
    )

    /** How many columns the mesh's grid has (its rows follow the screen's shape, 8 to 28). */
    const val COLUMNS = 12

    private const val SOFTNESS = 0.05f
    private const val WARP = 0.05f

    /**
     * Four colours of one: the cover's hue turned by 0, +14, -14 and +26 degrees and its
     * lightness by 0, +0.07, -0.06 and -0.02, its saturation held to 0.22-0.55 and lightness
     * to 0.35-0.68 (soft, never black or white); the second to the fourth mixed 45% with
     * the cover's own [vivid] colours (CoverColour.vivid) where it has them, so a cover of
     * several colours drifts in several.
     */
    fun palette(seed: Int, vivid: List<Int> = emptyList()): IntArray {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(seed, hsl)
        val saturation = hsl[1].coerceIn(0.22f, 0.55f)
        val turns = floatArrayOf(0f, 14f, -14f, 26f)
        val lights = floatArrayOf(0f, 0.07f, -0.06f, -0.02f)
        return IntArray(4) { i ->
            val hue = ((hsl[0] + turns[i]) % 360f + 360f) % 360f
            val turned = ColorUtils.HSLToColor(floatArrayOf(hue, saturation, (hsl[2] + lights[i]).coerceIn(0.35f, 0.68f)))
            // The second to the fourth take 45% of the cover's own vivid colours, where it has them, kept as light as the others.
            val own = if (i > 0) vivid.getOrNull(i - 1) else null
            if (own == null) turned else ColorUtils.blendARGB(turned, own, 0.45f).let { mixed ->
                val m = FloatArray(3).also { ColorUtils.colorToHSL(mixed, it) }
                m[2] = m[2].coerceIn(0.35f, 0.68f)
                ColorUtils.HSLToColor(m)
            }
        }
    }

    /** How many rows a grid of [columns] has for a box of this shape: square cells, held to 2/3 to 7/3 of the columns. */
    fun rowsFor(width: Float, height: Float, columns: Int = COLUMNS): Int = (columns * height / width).toInt().coerceIn(columns * 2 / 3, columns * 7 / 3)

    /** The grid's corners (x, y pairs), row by row, and the triangles that join them. */
    fun grid(width: Float, height: Float, columns: Int = COLUMNS): Pair<FloatArray, ShortArray> {
        val rows = rowsFor(width, height, columns)
        val verts = FloatArray((columns + 1) * (rows + 1) * 2)
        for (row in 0..rows) for (col in 0..columns) {
            val at = (row * (columns + 1) + col) * 2
            verts[at] = width * col / columns
            verts[at + 1] = height * row / rows
        }
        val indices = ShortArray(columns * rows * 6)
        var at = 0
        for (row in 0 until rows) for (col in 0 until columns) {
            val v = row * (columns + 1) + col
            val below = v + columns + 1
            indices[at++] = v.toShort(); indices[at++] = (v + 1).toShort(); indices[at++] = below.toShort()
            indices[at++] = (v + 1).toShort(); indices[at++] = (below + 1).toShort(); indices[at++] = below.toShort()
        }
        return verts to indices
    }

    /**
     * The colour of every corner of the grid at [seconds]: each point where its sway has
     * taken it, and a corner's colour the points' colours weighed by 1 / (distance² + 0.05)²,
     * the grid warped a little by slow waves so its lines never show.
     */
    fun colours(width: Float, height: Float, seconds: Float, palette: IntArray, out: IntArray) {
        val rows = rowsFor(width, height)
        val aspect = width / height
        val (px, py) = pointsAt(seconds, aspect)
        for (row in 0..rows) {
            val v = row.toFloat() / rows
            for (col in 0..COLUMNS) {
                val u = col.toFloat() / COLUMNS
                val x = (u + WARP * sin(v * 4f + seconds * 0.09f)) * aspect
                val y = v + WARP * sin(u * 3.4f - seconds * 0.07f)
                var weights = 0f
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in POINTS.indices) {
                    val dx = x - px[i]
                    val dy = y - py[i]
                    val w = weight(dx * dx + dy * dy)
                    val c = palette[i % palette.size]
                    weights += w
                    r += ((c shr 16) and 0xFF) * w
                    g += ((c shr 8) and 0xFF) * w
                    b += (c and 0xFF) * w
                }
                out[row * (COLUMNS + 1) + col] = (0xFF shl 24) or ((r / weights).toInt() shl 16) or ((g / weights).toInt() shl 8) or (b / weights).toInt()
            }
        }
    }

    /** How much a point counts at a corner [distance2] (squared) from it: 1 / (d² + 0.05)², so near a point its own colour, and soft between them. */
    fun weight(distance2: Float): Float {
        val inverse = 1f / (distance2 + SOFTNESS)
        return inverse * inverse
    }

    /** Where the points are at [seconds]: x (in heights, so a distance is the same either way) and y (0-1 of the height). */
    fun pointsAt(seconds: Float, aspect: Float): Pair<FloatArray, FloatArray> {
        val px = FloatArray(POINTS.size)
        val py = FloatArray(POINTS.size)
        for ((i, p) in POINTS.withIndex()) {
            px[i] = (p.x + p.swayX * sin(seconds * p.paceX + p.phase)) * aspect
            py[i] = p.y + p.swayY * cos(seconds * p.paceY + p.phase * 1.3f)
        }
        return px to py
    }

    /**
     * The breathing of a picture with the music: 1.04 at rest, up to 1.12 on a loud hit
     * (Namida's player background pulse).
     */
    fun swell(level: Float): Float = 1.04f + level.coerceIn(0f, 1f) * 0.08f

    /**
     * A level that follows the sound: quick to rise (a hit shows at once), slow to fall (so
     * the picture breathes and does not shake). [dtMs]: the time since the last step.
     */
    fun follow(shown: Float, heard: Float, dtMs: Float): Float {
        val tau = if (heard > shown) 60f else 260f
        val k = 1f - kotlin.math.exp(-dtMs / tau)
        val next = shown + (heard - shown) * k
        // Near enough is there: a level creeping on by ever smaller steps would redraw for nothing.
        return if (kotlin.math.abs(heard - next) < 0.001f) heard else next
    }
}
