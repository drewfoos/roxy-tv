package tv.roxy.tv.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * The pieces of the player's visualisers, after Namida's (namida-visualizers.md §4; rebuilt
 * from its numbers): what each draws and where, as pure numbers in dp, so a test reads them.
 * The screen draws them (ui/phone/music/Visualisers.kt).
 */
object VisualiserParts {
    // ---- bars (inside the panel, standing on its foot)

    /** How many bars: every band and the point half way between two. */
    const val BARS = SoundBands.COUNT * 2 - 1

    /** Bar [i]'s left edge and width across [width]: the gaps at both ends as wide as those between, a bar 0.68 of its slot. */
    fun bar(i: Int, width: Float): Pair<Float, Float> {
        val slot = width / (BARS + 0.32f)
        val gap = 0.32f * slot
        return gap + i * slot to 0.68f * slot
    }

    /** A bar's height: 3 dp, and the band it reads up to 22% of [boxHeight] more. */
    fun barHeight(level: Float, boxHeight: Float, presence: Float): Float = 3f + level * 0.22f * boxHeight * presence

    // ---- mirrored bars (around the seek line's own bars)

    /** How far a seek bar of [covered] dp each way (half its height) reaches with the music: up to 22 dp more each way. */
    fun mirroredReach(covered: Float, level: Float, presence: Float): Float = max(0f, covered) + level * 22f * presence

    // ---- waves (inside the panel)

    /** A wave's layer: its height at rest, how tight its ripple (per dp), how fast it runs (per second), how strong, and whether it reads the bands highest first. */
    class Wave(val rest: Float, val ripple: Float, val pace: Float, val alpha: Float, val reversed: Boolean)

    val WAVES = listOf(
        Wave(0.30f, 0.0085f, 0.55f, 0.12f, reversed = false),
        Wave(0.20f, 0.0120f, -0.80f, 0.15f, reversed = true),
        Wave(0.10f, 0.0170f, 1.10f, 0.19f, reversed = false),
    )

    /** How far apart the points of a wave are, in dp. */
    const val WAVE_STEP = 14f

    /** A wave's height at [x] of [width] (a part of its greatest, 17% of the panel), at [seconds], reading the bands by [levelAt]. */
    fun waveHeight(w: Wave, x: Float, width: Float, seconds: Float, levelAt: (Float) -> Float): Float {
        val p = (x / width).coerceIn(0f, 1f)
        val level = levelAt(if (w.reversed) 1f - p else p)
        return w.rest + level * (0.45f + 0.55f * (0.5f + 0.5f * sin(x * w.ripple + seconds * w.pace)))
    }

    // ---- edge lights (around the player)

    /** How bright each edge is: the lows at the foot (with the beat), the mids at the sides, the highs at the top. */
    class Edges(val foot: Float, val sides: Float, val top: Float)

    fun edges(v: Visualiser, opacity: Float): Edges {
        val strength = 0.5f * opacity * v.presence
        return Edges(
            foot = min(1f, (v.averageOf(0, 5) * 0.75f + v.beat * 0.25f) * strength),
            sides = min(1f, v.averageOf(5, 11) * strength),
            top = min(1f, v.averageOf(11, 16) * 1.3f * strength),
        )
    }

    // ---- glow (behind the cover)

    /** How much the glow behind the cover grows (1 at rest) and how strong it is, by the level and the beat. */
    fun glowScale(v: Visualiser): Float = 1f + 0.04f * v.level + 0.06f * v.beat
    fun glowAlpha(v: Visualiser, opacity: Float): Float = min(1f, 0.22f + 0.25f * v.level + 0.30f * v.beat) * opacity * v.presence

    // ---- outline (round the cover)

    /** A bar of the outline: where it stands on the cover's edge, which way out it points, and which part of the bands it reads (0: lowest). */
    class Spoke(val x: Float, val y: Float, val nx: Float, val ny: Float, val reads: Float)

    /**
     * The outline's bars round a cover [w] by [h] dp centred on (0, 0) with corners of
     * [radius]: one every 9 dp along its right half (from the foot's middle round to the
     * top's middle) and the same mirrored on the left; the lows at the foot's middle, the
     * highs at the top's.
     */
    fun spokes(w: Float, h: Float, radius: Float): List<Spoke> {
        val r = min(radius, min(w, h) / 2f)
        val halfFlatW = w / 2f - r
        val flatH = h - 2f * r
        val arc = (PI / 2 * r).toFloat()
        val right = ArrayList<Triple<Float, Float, Pair<Float, Float>>>()
        // The foot, from the middle out.
        val foot = floor(halfFlatW / SPOKE_GAP).toInt()
        for (i in 0 until foot) right += Triple((i + 0.5f) * halfFlatW / foot, h / 2f, 0f to 1f)
        // The lower right corner.
        val corner = floor(arc / SPOKE_GAP).toInt() + 2
        for (i in 0 until corner) {
            val a = (PI / 2 * (i + 0.5f) / corner).toFloat()
            right += Triple(halfFlatW + r * sin(a), h / 2f - r + r * cos(a), sin(a) to cos(a))
        }
        // The right side, from the foot up.
        val side = floor(flatH / SPOKE_GAP).toInt()
        for (i in 0 until side) right += Triple(w / 2f, h / 2f - r - (i + 0.5f) * flatH / side, 1f to 0f)
        // The upper right corner.
        for (i in 0 until corner) {
            val a = (PI / 2 * (i + 0.5f) / corner).toFloat()
            right += Triple(halfFlatW + r * cos(a), -h / 2f + r - r * sin(a), cos(a) to -sin(a))
        }
        // The top, back to the middle.
        for (i in 0 until foot) right += Triple(halfFlatW - (i + 0.5f) * halfFlatW / foot, -h / 2f, 0f to -1f)
        val n = right.size
        return right.flatMapIndexed { i, (x, y, normal) ->
            val reads = (i + 0.5f) / n
            listOf(Spoke(x, y, normal.first, normal.second, reads), Spoke(-x, y, -normal.first, normal.second, reads))
        }
    }

    /** How far apart the outline's bars are, in dp, and where they start (out from the cover). */
    const val SPOKE_GAP = 9f
    const val SPOKE_OUT = 7f

    /** An outline bar's length: 2 dp, and the band it reads up to 7.5% of the box's width more. */
    fun spokeLength(level: Float, boxWidth: Float, presence: Float): Float = 2f + level * 0.075f * boxWidth * presence

    // ---- beat rings (round the cover)

    /** A ring that rose with a beat: how old it is and how strong that beat was. */
    class Ring(var age: Float = LIFE, var strength: Float = 0f)

    const val RINGS = 6
    const val LIFE = 0.9f

    /** The rings: a new one at each beat (the oldest made over), each living 0.9 s. */
    class Rings {
        val rings = List(RINGS) { Ring() }
        private var next = 0

        fun beat(strength: Float) {
            rings[next].age = 0f
            rings[next].strength = strength
            next = (next + 1) % RINGS
        }

        fun step(dt: Float) {
            val d = dt.coerceIn(0f, Visualiser.MOST_STEP)
            for (r in rings) if (r.age < LIFE) r.age = min(LIFE, r.age + d)
        }
    }

    /** How far out a ring has grown (eased out to 14% of the box's width), how thick it is, and how strong (the beat's strength, fading). */
    fun ringGrowth(r: Ring, boxWidth: Float): Float = (1f - (1f - r.age / LIFE).pow(2)) * 0.14f * boxWidth
    fun ringStroke(r: Ring): Float = 2.6f * (0.4f + 0.6f * (1f - r.age / LIFE))
    fun ringAlpha(r: Ring, opacity: Float, presence: Float): Float =
        if (r.age >= LIFE) 0f else (1f - r.age / LIFE).pow(2) * (0.5f + 0.5f * r.strength) * 0.6f * opacity * presence

    // ---- reactive particles (thrown from the cover at each beat)

    class Spark {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var age = 0f
        var life = 0f
        var size = 0f
        var colour = 0
        val alive: Boolean get() = age < life
    }

    const val SPARKS = 96
    const val SPARKS_A_BEAT = 12

    /** 96 sparks reused in turn; 12 thrown out from the cover's edge at each beat, slowing as they go. */
    class Sparks(private val random: Random = Random.Default) {
        val sparks = List(SPARKS) { Spark() }
        private var next = 0

        /** A beat of [strength]: 12 sparks from the edge of a cover [halfW] by [halfH] (from its middle) outward. */
        fun beat(strength: Float, halfW: Float, halfH: Float, colours: Int) {
            repeat(SPARKS_A_BEAT) {
                val s = sparks[next]
                next = (next + 1) % SPARKS
                val a = random.nextFloat() * 2f * PI.toFloat()
                val (dx, dy) = cos(a) to sin(a)
                // Where a ray from the middle that way leaves the cover's box.
                val t = min(if (abs(dx) > 1e-6f) halfW / abs(dx) else Float.MAX_VALUE, if (abs(dy) > 1e-6f) halfH / abs(dy) else Float.MAX_VALUE)
                s.x = dx * t
                s.y = dy * t
                val speed = (40f + random.nextFloat() * 90f) * (0.6f + 0.4f * strength)
                s.vx = dx * speed
                s.vy = dy * speed
                s.age = 0f
                s.life = 0.8f + random.nextFloat() * 0.7f
                s.size = 4f + random.nextFloat() * 4f
                s.colour = if (colours <= 1) 0 else random.nextInt(colours)
            }
        }

        fun step(dt: Float) {
            val d = dt.coerceIn(0f, Visualiser.MOST_STEP)
            val drag = exp(-1.4f * d)
            for (s in sparks) {
                if (!s.alive) continue
                s.x += s.vx * d
                s.y += s.vy * d
                s.vx *= drag
                s.vy *= drag
                s.age += d
            }
        }
    }

    /** A spark as drawn: smaller and fainter as it ages. */
    fun sparkSize(s: Spark): Float = s.size * (0.5f + 0.5f * (1f - s.age / s.life))
    fun sparkAlpha(s: Spark, opacity: Float, presence: Float): Float =
        if (!s.alive) 0f else (1f - s.age / s.life).coerceAtLeast(0f).pow(1.5f) * 0.7f * opacity * presence

    // ---- particles (the player's whole background)

    class Mote(var x: Float, var y: Float, var dx: Float, var dy: Float, val depth: Float, val base: Float, val alpha: Float, val size: Float, var shown: Float)

    const val MOTES = 50

    /**
     * 50 soft dots that each fly straight, rushing when the music is loud ([level]: up to
     * 160 dp/s more, the deeper ones more); one that leaves the box comes back somewhere
     * inside, fading in over 4 s.
     */
    class Motes(private val random: Random = Random.Default) {
        val motes = ArrayList<Mote>()
        private var w = 0f
        private var h = 0f

        fun step(dt: Float, width: Float, height: Float, level: Float) {
            if (width != w || height != h || motes.isEmpty()) {
                w = width
                h = height
                motes.clear()
                repeat(MOTES) { motes += make(fadeIn = false) }
            }
            val d = dt.coerceIn(0f, Visualiser.MOST_STEP)
            for ((i, m) in motes.withIndex()) {
                val speed = m.base + level * (1f + m.depth) * 160f
                m.x += m.dx * speed * d
                m.y += m.dy * speed * d
                m.shown = min(1f, m.shown + 0.25f * d)
                if (m.x < -m.size || m.x > w + m.size || m.y < -m.size || m.y > h + m.size) motes[i] = make(fadeIn = true)
            }
        }

        private fun make(fadeIn: Boolean): Mote {
            val depth = random.nextFloat()
            val pick = depth * 0.7f + random.nextFloat() * 0.3f
            val a = random.nextFloat() * 2f * PI.toFloat()
            return Mote(random.nextFloat() * w, random.nextFloat() * h, cos(a), sin(a), depth, pick * 60f, pick * 0.22f, 4f + depth * 4f, if (fadeIn) 0f else 1f)
        }
    }

    /** How much the cloud of particles breathes out on loud parts (scaled about the middle). */
    fun motesSwell(level: Float): Float = 1f + level * 0.08f

    // ---- colours

    /**
     * Up to four of the cover's own colours for the visualisers (when the listener asks for
     * them): its vivid colours, saturation at least 0.6 and lightness held to 0.5-0.75.
     */
    fun coverColours(vivid: List<Int>): List<Int> = vivid.take(4).map { c ->
        val (h, s, l) = CoverColour.hsl(c)
        CoverColour.fromHsl(h, max(s, 0.6f), l.coerceIn(0.5f, 0.75f))
    }

    /** What every visualiser in the player is held to (the reference's: a third, the particles whole). */
    const val OPACITY = 0.30f
}
