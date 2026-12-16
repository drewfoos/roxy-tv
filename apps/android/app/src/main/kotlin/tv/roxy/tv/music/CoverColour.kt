package tv.roxy.tv.music

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The colour of a cover, as the music's side takes it for its look: one colour, from the
 * picture of what plays (or of the album, the artist, the playlist a page is about), that
 * every surface of the side is then tinted with.
 *
 * The rule is the one read in a player whose look the side follows (its source, not its
 * pictures): the fullest colours of the picture are mixed, each counted once, and the mix
 * is brought to one lightness, so that a pale cover and a dark one both give a mid-dark,
 * saturated tone that light words can be read on. A mix that is nearly black or nearly
 * white has no hue worth keeping and is left as it is.
 *
 * Colours here are plain numbers (0xAARRGGBB), so the rule can be tried without a phone.
 */
object CoverColour {
    /** How many of the picture's fullest colours are mixed. */
    const val MIXED = 10

    /** The lightness (of hue, saturation, lightness) a cover's colour is brought to. */
    const val LIGHTNESS = 0.40f

    /** The lightness the app's own colour is brought to while no cover gives one. */
    const val RESTING_LIGHTNESS = 0.64f

    /**
     * The mix of a picture's fullest colours: its pixels are sorted into a coarse grid of
     * colours (16 steps a channel), the [MIXED] fullest cells give their mean colour each,
     * and those are averaged, each counted once (so one large flat background does not
     * drown the rest). Null for a picture with nothing to see (no pixel that is not clear).
     */
    fun mix(pixels: IntArray): Int? {
        val count = IntArray(4096)
        val red = LongArray(4096)
        val green = LongArray(4096)
        val blue = LongArray(4096)
        for (p in pixels) {
            if ((p ushr 24) < 128) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val cell = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            count[cell]++
            red[cell] += r.toLong()
            green[cell] += g.toLong()
            blue[cell] += b.toLong()
        }
        val fullest = count.indices.filter { count[it] > 0 }.sortedWith(compareByDescending<Int> { count[it] }.thenBy { it }).take(MIXED)
        if (fullest.isEmpty()) return null
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (cell in fullest) {
            r += red[cell].toDouble() / count[cell]
            g += green[cell].toDouble() / count[cell]
            b += blue[cell].toDouble() / count[cell]
        }
        val n = fullest.size
        return rgb((r / n).roundToInt(), (g / n).roundToInt(), (b / n).roundToInt())
    }

    /**
     * The lightest patch of a picture ([pixels], [side] by [side]) within [rows] and
     * [columns] (in patches of [patch] by [patch] pixels): the mean colour of each patch, and
     * of those the one lightest to the eye. A picture blurred as the player's background is
     * is about as light as its lightest patch of that size (a patch of a 32-pixel picture is
     * about the blur's width on a phone), so the words over it are shaded by this.
     */
    fun lightest(pixels: IntArray, side: Int, rows: IntRange, columns: IntRange, patch: Int = 2): Int {
        var best = 0xFF000000.toInt()
        var bestLight = -1f
        for (row in rows) for (col in columns) {
            var r = 0
            var g = 0
            var b = 0
            var n = 0
            for (y in row * patch until minOf((row + 1) * patch, side)) for (x in col * patch until minOf((col + 1) * patch, side)) {
                val p = pixels[y * side + x]
                r += (p shr 16) and 0xFF
                g += (p shr 8) and 0xFF
                b += p and 0xFF
                n++
            }
            if (n == 0) continue
            val mean = rgb(r / n, g / n, b / n)
            val light = luminance(mean)
            if (light > bestLight) {
                bestLight = light
                best = mean
            }
        }
        return best
    }

    /**
     * A picture's own vivid colours, the most of it first: its pixels sorted into the coarse
     * grid of [mix], the cells' mean colours that are colours (saturation 0.3 or more,
     * neither nearly black nor nearly white), each at least 30 degrees of hue from those
     * taken before it; at most [most]. What the player's moving mesh is mixed with.
     */
    fun vivid(pixels: IntArray, most: Int = 3): List<Int> {
        val count = IntArray(4096)
        val red = LongArray(4096)
        val green = LongArray(4096)
        val blue = LongArray(4096)
        for (p in pixels) {
            if ((p ushr 24) < 128) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val cell = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            count[cell]++
            red[cell] += r.toLong()
            green[cell] += g.toLong()
            blue[cell] += b.toLong()
        }
        val taken = ArrayList<Int>()
        val hues = ArrayList<Float>()
        for (cell in count.indices.filter { count[it] > 0 }.sortedWith(compareByDescending<Int> { count[it] }.thenBy { it })) {
            val mean = rgb((red[cell] / count[cell]).toInt(), (green[cell] / count[cell]).toInt(), (blue[cell] / count[cell]).toInt())
            val (h, sat, l) = hsl(mean)
            if (sat < 0.3f || l < 0.2f || l > 0.8f) continue
            if (hues.any { val d = abs(it - h) % 360f; minOf(d, 360f - d) < 30f }) continue
            taken += mean
            hues += h
            if (taken.size == most) break
        }
        return taken
    }

    /** How light a colour is to the eye, 0 (black) to 1 (white). */
    fun luminance(colour: Int): Float {
        fun linear(c: Int): Double = (c / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return (0.2126 * linear((colour shr 16) and 0xFF) + 0.7152 * linear((colour shr 8) and 0xFF) + 0.0722 * linear(colour and 0xFF)).toFloat()
    }

    /**
     * [colour] at the lightness [to], its hue and saturation kept. A colour that is nearly
     * black or nearly white is left as it is: there is no hue in it to keep.
     */
    fun settled(colour: Int, to: Float = LIGHTNESS): Int {
        val light = luminance(colour)
        if (light <= 0.1f || light >= 0.9f) return colour or (0xFF shl 24)
        val (h, s, _) = hsl(colour)
        return fromHsl(h, s, to)
    }

    /** The most light (to the eye) a colour may have for white words to be read on it. */
    const val WORDS_LUMINANCE = 0.14f

    /**
     * [colour] as something to write on in white: at the lightness [LIGHTNESS], or lower
     * for the hues that are still too bright there (yellow, green, cyan), its hue and
     * saturation kept. Unlike [settled] it takes a near-black and a near-white cover too
     * (they give a grey): a filled button has to be seen whatever the cover.
     */
    fun forWords(colour: Int): Int {
        val (h, s, _) = hsl(colour)
        var l = LIGHTNESS
        while (l > 0.10f && luminance(fromHsl(h, s, l)) > WORDS_LUMINANCE) l -= 0.01f
        return fromHsl(h, s, l)
    }

    /** Hue (0..360), saturation and lightness (0..1) of a colour. */
    fun hsl(colour: Int): Triple<Float, Float, Float> {
        val r = ((colour shr 16) and 0xFF) / 255f
        val g = ((colour shr 8) and 0xFF) / 255f
        val b = (colour and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2
        val d = max - min
        if (d == 0f) return Triple(0f, 0f, l)
        val s = d / (1 - abs(2 * l - 1))
        val h = when (max) {
            r -> ((g - b) / d).mod(6f)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        } * 60
        return Triple(h, s.coerceIn(0f, 1f), l)
    }

    fun fromHsl(h: Float, s: Float, l: Float): Int {
        val c = (1 - abs(2 * l - 1)) * s
        val x = c * (1 - abs((h / 60).mod(2f) - 1))
        val m = l - c / 2
        val (r, g, b) = when ((h / 60).toInt().mod(6)) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return rgb(((r + m) * 255).roundToInt(), ((g + m) * 255).roundToInt(), ((b + m) * 255).roundToInt())
    }

    /** [over] with [colour] painted on it at [alpha] (0..1): what a see-through layer of the colour looks like on it. */
    fun blend(colour: Int, alpha: Float, over: Int): Int {
        fun mixed(shift: Int): Int = (((colour shr shift) and 0xFF) * alpha + ((over shr shift) and 0xFF) * (1 - alpha)).roundToInt()
        return rgb(mixed(16), mixed(8), mixed(0))
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
