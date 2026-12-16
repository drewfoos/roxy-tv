package tv.roxy.tv.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** How a theme's particles move (namida-themes.md §2). */
enum class Motion { FALL, RISE, DRIFT, WANDER, TWINKLE, HANG, STRING, BURST, ORBIT }

/**
 * The shapes a theme draws (namida-themes.md §3), each in a cell of [w] by [h] pixels;
 * [tinted] ones are white and take the particle's colour, the others carry their own;
 * [topAnchored] ones hang from their top (the lanterns); [frames] is how many drawings
 * there are of it (the bat flaps).
 */
enum class Sprite(val w: Int, val h: Int, val tinted: Boolean = true, val topAnchored: Boolean = false, val frames: Int = 1) {
    DOT(64, 64), GLOW(64, 64), FLAKE(64, 64), SPARKLE(64, 64), LEAF(64, 64), BULB(64, 64), PETAL(64, 64), STREAK(64, 64), BUBBLE(64, 64),
    BAT(128, 128, frames = 2), GHOST(128, 128), PUMPKIN(128, 128, tinted = false), CRESCENT(128, 128, tinted = false), SKULL(128, 128),
    SNOWMAN(128, 128, tinted = false), JELLYFISH(128, 128), FISH_RIGHT(128, 64), FISH_LEFT(128, 64),
    LANTERN(128, 256, tinted = false, topAnchored = true), FANOUS(128, 256, tinted = false, topAnchored = true),
}

/** Where an emitter's particles live: fractions of the screen across and down. For orbit, its middle and width; for hang, the span of string lengths. */
data class Region(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    companion object {
        val ALL = Region()
    }
}

/**
 * A group of particles of one kind (namida-themes.md §1): how they move, what they look
 * like, how many, their sizes (dp, drawn height), speeds (dp/s of the field's own time),
 * alphas, rates (Hz), and the options; [colours] (0xRRGGBB) empty = the app's colour (or
 * shades of it, [shades]); [audio] how much the music pushes them.
 */
data class Emitter(
    val motion: Motion,
    val sprites: List<Sprite>,
    val count: Int,
    val size: ClosedFloatingPointRange<Float>,
    val speed: ClosedFloatingPointRange<Float> = 0f..0f,
    val alpha: ClosedFloatingPointRange<Float>,
    val rate: ClosedFloatingPointRange<Float> = 0.1f..0.1f,
    val sway: Float = 0f,
    val spin: Float = 0f,
    val pulse: Float = 0f,
    val wind: Float = 0f,
    val slope: Float = 0f,
    val pause: Float = 0f,
    val colours: List<Int> = emptyList(),
    val shades: Float = 0f,
    val audio: Float = 0f,
    val burstSize: Int = 1,
    val region: Region = Region.ALL,
    val flapping: Boolean = false,
    val facing: Boolean = false,
    val aligned: Boolean = false,
    val flicker: Boolean = false,
    val relocate: Boolean = false,
)

/** One particle as drawn: its middle (or top, for a sprite hung from its top) in dp, height in dp, turn, alpha, colour (null: its own), shape and frame. */
class Drawn(val x: Float, val y: Float, val size: Float, val angle: Float, val alpha: Float, val colour: Int?, val sprite: Sprite, val frame: Int)

/** A line drawn under the particles (a lantern's string, the garland's wire): from (x1, y1) to (x2, y2) in dp. */
class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/**
 * A theme's particles moving (namida-themes.md §2, rebuilt from its numbers): seeded once,
 * stepped every frame at [PACE] of real time, read out as what to draw. Positions are kept
 * as fractions of the screen, so a change of size keeps them in place. Pure numbers.
 */
class Field(val emitters: List<Emitter>, private val random: Random = Random.Default) {
    /** Field time, seconds. */
    var time = 0f
        private set

    private var w = 400f
    private var h = 800f
    private val groups = emitters.map { Group(it) }

    private inner class Group(val e: Emitter) {
        val n = e.count
        val x = FloatArray(n)
        val y = FloatArray(n)
        val depth = FloatArray(n)
        val size = FloatArray(n)
        val speed = FloatArray(n)
        val alpha = FloatArray(n)
        val rate = FloatArray(n)
        val phase = FloatArray(n)
        val spin = FloatArray(n)
        val angle = FloatArray(n)
        val colour = IntArray(n)
        val sprite = IntArray(n)
        val heading = FloatArray(n)
        val dx = FloatArray(n)
        val dy = FloatArray(n)
        val shown = FloatArray(n)
        val cycle = IntArray(n)
        val offset = FloatArray(n)
        val reach = FloatArray(n)
        val radius = FloatArray(n)
        val arm = FloatArray(n)
        val length = FloatArray(n)

        // Shells of a burst: when each went off, for how long, where, in which colour, and when the next goes.
        val shells = max(1, n / max(1, e.burstSize))
        val shellStart = FloatArray(shells) { -100f }
        val shellLength = FloatArray(shells) { 1f }
        val shellX = FloatArray(shells)
        val shellY = FloatArray(shells)
        val shellColour = IntArray(shells)
        val shellNext = FloatArray(shells)

        init {
            val shift = random.nextFloat()
            for (i in 0 until n) seed(i, shift)
            for (s in 0 until shells) shellNext[s] = random.nextFloat() * e.pause
        }

        fun pick(range: ClosedFloatingPointRange<Float>, f: Float) = range.start + f * (range.endInclusive - range.start)

        fun seed(i: Int, shift: Float) {
            val r = e.region
            depth[i] = random.nextFloat()
            val d2 = depth[i] * 0.7f + random.nextFloat() * 0.3f
            size[i] = pick(e.size, depth[i])
            speed[i] = pick(e.speed, d2)
            alpha[i] = pick(e.alpha, d2)
            rate[i] = pick(e.rate, random.nextFloat())
            phase[i] = random.nextFloat() * 2f * PI.toFloat()
            spin[i] = if (e.spin > 0f) (random.nextFloat() * 2f - 1f) * e.spin else 0f
            angle[i] = if (e.spin > 0f) random.nextFloat() * 2f * PI.toFloat() else 0f
            colour[i] = random.nextInt(256)
            sprite[i] = if (e.flapping) 0 else random.nextInt(e.sprites.size)
            x[i] = r.left + random.nextFloat() * (r.right - r.left)
            y[i] = r.top + random.nextFloat() * (r.bottom - r.top)
            offset[i] = random.nextFloat()
            when (e.motion) {
                Motion.DRIFT -> {
                    heading[i] = if (random.nextBoolean()) 1f else -1f
                    if (e.facing) sprite[i] = if (heading[i] > 0f) 0 else 1
                    if (e.aligned) angle[i] = atan2(-heading[i], e.slope)
                    if (e.pause > 0f) sendBack(i, first = true)
                }
                Motion.WANDER -> {
                    val a = random.nextFloat() * 2f * PI.toFloat()
                    dx[i] = cos(a)
                    dy[i] = sin(a)
                    shown[i] = random.nextFloat()
                }
                Motion.FALL, Motion.RISE -> if (e.aligned && e.motion == Motion.FALL) angle[i] = atan2(-e.wind, speed[i])
                Motion.HANG -> {
                    val slot = (r.right - r.left) / n
                    x[i] = r.left + (i + 0.5f) * slot + (random.nextFloat() - 0.5f) * 0.5f * slot
                    length[i] = r.top + frac(i * 0.618034f + shift) * (r.bottom - r.top)
                    sprite[i] = i % e.sprites.size
                }
                Motion.STRING -> x[i] = (i + 0.5f) / n
                Motion.BURST -> {
                    val within = i % e.burstSize
                    val a = (within + random.nextFloat()) / e.burstSize * 2f * PI.toFloat()
                    dx[i] = cos(a)
                    dy[i] = sin(a)
                    reach[i] = 0.5f + 0.5f * sqrt(random.nextFloat())
                }
                Motion.ORBIT -> {
                    arm[i] = (i % 2).toFloat()
                    val along = 0.06f + 0.94f * random.nextFloat().pow(0.8f)
                    radius[i] = max(0f, along + tri(0.16f))
                    angle[i] = arm[i] * PI.toFloat() + along * 5.2f + tri(0.3f)
                }
                Motion.TWINKLE -> cycle[i] = cycleOf(i)
            }
        }

        fun tri(width: Float) = (random.nextFloat() + random.nextFloat() - 1f) * width

        fun cycleOf(i: Int): Int = floor(rate[i] * time + phase[i] / (2f * PI.toFloat())).toInt()

        /** A drifter sent back off screen on its start side, a random wait out, at a random height in its region. */
        fun sendBack(i: Int, first: Boolean = false) {
            val r = e.region
            val wait = random.nextFloat() * e.pause * speed[i] / w
            x[i] = if (heading[i] > 0f) -0.1f - wait else 1.1f + wait
            y[i] = r.top + random.nextFloat() * (r.bottom - r.top)
            if (first && e.pause <= 0f) x[i] = r.left + random.nextFloat() * (r.right - r.left)
        }

        fun step(dt: Float, level: Float, beat: Float) {
            val push = 1f + e.audio * level
            for (i in 0 until n) when (e.motion) {
                Motion.FALL, Motion.RISE -> {
                    val down = if (e.motion == Motion.FALL) 1f else -1f
                    y[i] += down * speed[i] * push * dt / h
                    val swing = 2f * PI.toFloat() * rate[i]
                    x[i] += (cos(swing * time + phase[i]) * e.sway * swing * dt + e.wind * push * dt) / w
                    val margin = size[i] / h
                    if (down > 0f && y[i] > 1f + margin) {
                        y[i] = -margin
                        x[i] = e.region.left + random.nextFloat() * (e.region.right - e.region.left)
                    } else if (down < 0f && y[i] < -margin) {
                        y[i] = 1f + margin
                        x[i] = e.region.left + random.nextFloat() * (e.region.right - e.region.left)
                    }
                    if (x[i] > 1f + size[i] / w) x[i] -= 1f + 2f * size[i] / w
                    if (!(e.aligned && e.motion == Motion.FALL)) angle[i] += spin[i] * push * dt
                }
                Motion.DRIFT -> {
                    val across = speed[i] * push * dt
                    x[i] += heading[i] * across / w
                    y[i] += e.slope * across / h
                    if ((heading[i] > 0f && x[i] > 1.1f) || (heading[i] < 0f && x[i] < -0.1f) || y[i] > 1.1f) sendBack(i)
                }
                Motion.WANDER -> {
                    val v = speed[i] + level * e.audio * (1f + depth[i]) * 160f
                    x[i] += dx[i] * v * dt / w
                    y[i] += dy[i] * v * dt / h
                    shown[i] = min(1f, shown[i] + 0.25f * dt)
                    if (x[i] < 0f || x[i] > 1f || y[i] < 0f || y[i] > 1f) {
                        val r = e.region
                        x[i] = r.left + random.nextFloat() * (r.right - r.left)
                        y[i] = r.top + random.nextFloat() * (r.bottom - r.top)
                        val a = random.nextFloat() * 2f * PI.toFloat()
                        dx[i] = cos(a)
                        dy[i] = sin(a)
                        shown[i] = 0f
                    }
                }
                Motion.TWINKLE -> if (e.relocate) {
                    val c = cycleOf(i)
                    if (c != cycle[i]) {
                        cycle[i] = c
                        val r = e.region
                        x[i] = r.left + random.nextFloat() * (r.right - r.left)
                        y[i] = r.top + random.nextFloat() * (r.bottom - r.top)
                    }
                }
                else -> Unit
            }
            if (e.motion == Motion.BURST) for (s in 0 until shells) {
                val ended = time > shellStart[s] + shellLength[s]
                if (ended && e.audio > 0f && beat > 0.55f && shellNext[s] > time + 0.25f) shellNext[s] = time + random.nextFloat() * 0.25f
                if (ended && time >= shellNext[s]) {
                    shellStart[s] = time
                    shellLength[s] = 1.3f + random.nextFloat() * 0.7f
                    val r = e.region
                    shellX[s] = r.left + random.nextFloat() * (r.right - r.left)
                    shellY[s] = r.top + random.nextFloat() * (r.bottom - r.top)
                    shellColour[s] = random.nextInt(256)
                    shellNext[s] = shellStart[s] + shellLength[s] + e.pause * (0.5f + random.nextFloat() * 0.5f)
                }
            }
        }

        fun draw(out: MutableList<Drawn>, level: Float, beat: Float, tint: (Int) -> Int?) {
            val two = 2f * PI.toFloat()
            for (i in 0 until n) {
                var px = x[i] * w
                var py = y[i] * h
                var s = size[i]
                var a = alpha[i]
                var turn = angle[i]
                var frame = 0
                var c = tint(colour[i])
                var spr = e.sprites[sprite[i].coerceIn(0, e.sprites.size - 1)]
                when (e.motion) {
                    Motion.FALL, Motion.RISE -> if (e.pulse > 0f) s *= 1f + e.pulse * sin(two * 3f * rate[i] * time + phase[i])
                    Motion.DRIFT -> {
                        val bob = sin(two * 0.25f * time + phase[i])
                        py += e.sway * bob
                        if (e.flapping) frame = floor(frac(time * rate[i] * (1f + e.audio * level) + offset[i]) * spr.frames).toInt()
                        if (!e.aligned) turn = 0.12f * heading[i] * bob
                    }
                    Motion.WANDER -> {
                        a *= shown[i]
                        if (e.flicker) a *= 0.3f + 0.7f * (0.5f + 0.5f * sin(two * rate[i] * time + phase[i]))
                    }
                    Motion.TWINKLE -> {
                        val fade = 0.5f - 0.5f * cos(two * rate[i] * time + phase[i])
                        a *= if (e.relocate) fade else 0.35f + 0.65f * fade
                        a = min(1f, a * (1f + e.audio * beat))
                        s *= 1f + 0.25f * e.audio * beat
                        if (speed[i] > 0f) {
                            px += e.sway * sin(two * 0.12f * time + phase[i])
                            val through = frac(rate[i] * time + phase[i] / two)
                            py -= speed[i] * (through - 0.5f) / rate[i]
                        }
                    }
                    Motion.HANG -> {
                        val swing = sin(two * rate[i] * time + phase[i]) * e.sway * (1f + e.audio * level)
                        val long = length[i] * h
                        px = x[i] * w - sin(swing) * long
                        py = cos(swing) * long
                        turn = swing
                    }
                    Motion.STRING -> {
                        px = x[i] * w
                        py = wireAt(px) + 0.3f * s
                        val bright = max(e.audio * beat, 0.5f + 0.5f * sin(two * rate[i] * time + phase[i]))
                        a = e.alpha.start + bright * (e.alpha.endInclusive - e.alpha.start)
                    }
                    Motion.BURST -> {
                        val shell = i / e.burstSize
                        if (shell >= shells) continue
                        val since = time - shellStart[shell]
                        val p = since / shellLength[shell]
                        if (p < 0f || p > 1f) continue
                        val rem = 1f - p
                        val far = speed[i] * reach[i] * (1f - rem * rem * rem)
                        px = shellX[shell] * w + dx[i] * far
                        py = shellY[shell] * h + dy[i] * far + 38f * since * since
                        a *= sqrt(rem) * (0.75f + 0.25f * sin(22f * time + phase[i]))
                        s *= 0.6f + 0.4f * rem
                        c = tint(shellColour[shell])
                    }
                    Motion.ORBIT -> {
                        val turned = angle[i] + two * rate[i] * time
                        val r = e.region
                        val far = radius[i] * (r.right - r.left) * 0.5f * min(w, h) * (1f + e.audio * level * 0.08f)
                        val fx = cos(turned) * far
                        val fy = sin(turned) * far * 0.42f
                        px = (r.left + r.right) / 2f * w + fx * 0.9004f + fy * 0.4350f
                        py = (r.top + r.bottom) / 2f * h - fx * 0.4350f + fy * 0.9004f
                        turn = 0f
                        if (e.flicker) a *= 0.4f + 0.6f * (0.5f + 0.5f * sin(two * 0.3f * time + phase[i]))
                    }
                }
                if (a <= 0.003f) continue
                out += Drawn(px, py, s, turn, a.coerceIn(0f, 1f), if (spr.tinted) c else null, spr, frame)
            }
        }

        fun lines(out: MutableList<Line>) {
            if (e.motion == Motion.HANG) {
                val two = 2f * PI.toFloat()
                for (i in 0 until n) {
                    val swing = sin(two * rate[i] * time + phase[i]) * e.sway
                    val long = length[i] * h
                    out += Line(x[i] * w, 0f, x[i] * w - sin(swing) * long, cos(swing) * long)
                }
            }
        }
    }

    /** The garland's wire at [x] dp: a row of downward arcs, 12 dp from the top, sagging 26 dp, one about every 190 dp. */
    fun wireAt(x: Float): Float {
        val swags = max(1f, round(w / 190f))
        return 12f + sin(frac(x / w * swags) * PI.toFloat()) * 26f
    }

    /** Whether a garland's wire is to be drawn. */
    val hasWire: Boolean get() = emitters.any { it.motion == Motion.STRING }

    /** One step of [realDt] seconds of real time (held to 0.05 s, then slowed to PACE), on a screen [width] by [height] dp, the music at [level] with [beat]. */
    fun step(realDt: Float, width: Float, height: Float, level: Float, beat: Float) {
        if (width > 0f && height > 0f) {
            w = width
            h = height
        }
        val dt = realDt.coerceIn(0f, 0.05f) * PACE
        time += dt
        for (g in groups) g.step(dt, level, beat)
    }

    /** What to draw now, back to front (the first emitter furthest back); [tint] colours a particle of an emitter by its colour number (0-255), or null for its own. */
    fun drawn(level: Float, beat: Float, tint: (Emitter, Int) -> Int?): List<Drawn> {
        val out = ArrayList<Drawn>()
        for (g in groups) g.draw(out, level, beat) { tint(g.e, it) }
        return out
    }

    /** The strings the lanterns hang from. */
    fun lines(): List<Line> = ArrayList<Line>().also { out -> groups.forEach { it.lines(out) } }

    companion object {
        /** Themes run at 0.4 of real time (every number of a preset is in field time). */
        const val PACE = 0.4f

        fun frac(v: Float): Float = v - floor(v)

        /**
         * A particle's colour from its emitter: one of the emitter's own (by [index] mod
         * count), or, with none, the app's colour [tint] made lighter or darker by
         * (index / 127.5 - 1) x shades, or the app's colour itself.
         */
        fun colourOf(e: Emitter, index: Int, tint: Int): Int = when {
            e.colours.isNotEmpty() -> 0xFF000000.toInt() or e.colours[index % e.colours.size]
            e.shades != 0f -> {
                val shift = (index / 127.5f - 1f) * e.shades
                if (shift >= 0f) CoverColour.blend(0xFFFFFFFF.toInt(), shift, tint) else CoverColour.blend(0xFF000000.toInt(), -shift, tint)
            }
            else -> tint
        }

        internal fun absf(v: Float) = abs(v)
    }
}
