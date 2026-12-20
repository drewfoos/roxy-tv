package tv.roxy.tv.ui.phone.music

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tv.roxy.tv.music.SoundBands
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.music.Visualiser
import tv.roxy.tv.music.VisualiserParts

/** The main styles (one at a time) and the extras (any of them), with their names, in the order the player's menu lists them. */
val VISUALISER_MAINS = listOf("none" to "None", "bars" to "Bars", "mirrored" to "Mirrored bars", "waves" to "Waves", "outline" to "Outline")
val VISUALISER_EXTRAS = listOf("edges" to "Edge lights", "glow" to "Glow", "rings" to "Beat rings", "burst" to "Reactive particles", "particles" to "Particles")

/** The choice that colours the visualisers with the cover's own colours rather than the song's one. */
const val COVER_COLOURS = "cover-colours"

/**
 * The visualisers chosen (Prefs.musicVisualisers) as the player reads them: at most one
 * main style, any of the extras, and whether they take the cover's colours.
 */
class VisualiserChoice(val on: Set<String> = emptySet(), /** The drawings' own, stepped by hand (no sound there). */ val running: VisualiserState? = null) {
    val main: String get() = VISUALISER_MAINS.firstOrNull { it.first != "none" && it.first in on }?.first ?: "none"
    fun has(name: String): Boolean = name in on
    val coverColours: Boolean get() = COVER_COLOURS in on

    /** Whether anything at all is to be drawn. */
    val any: Boolean get() = main != "none" || VISUALISER_EXTRAS.any { it.first in on }

    /** Whether what is drawn moves by the bands (the rest move by the level and the beat alone). */
    val needsBands: Boolean get() = main != "none" || has("edges")

    /** How the menu sums it up: the main style's name and how many extras besides. */
    val summary: String
        get() {
            val extras = VISUALISER_EXTRAS.count { it.first in on }
            val main = VISUALISER_MAINS.first { it.first == this.main }.second
            return when {
                !any -> "Off"
                this.main == "none" -> if (extras == 1) VISUALISER_EXTRAS.first { it.first in on }.second else "$extras extras"
                extras == 0 -> main
                else -> "$main + $extras"
            }
        }

    /** With [main] as the main style (the one there was goes). */
    fun withMain(main: String): VisualiserChoice = VisualiserChoice(on.filterNot { name -> VISUALISER_MAINS.any { it.first == name } }.toSet() + (if (main == "none") emptySet() else setOf(main)))

    /** With [name] turned the other way. */
    fun toggled(name: String): VisualiserChoice = VisualiserChoice(if (name in on) on - name else on + name)
}

/** The visualisers the open player shows (the drawings and pages that do not set it show none). */
val LocalVisualiser = compositionLocalOf { VisualiserChoice() }

/**
 * A running visualiser: the driver (Visualiser) and the rings, sparks and motes it sets off,
 * stepped every frame while the music plays and until it has sunk away after it stops.
 * [frame] moves on each step: what draws reads it and is drawn again.
 */
class VisualiserState {
    val v = Visualiser()
    val rings = VisualiserParts.Rings()
    val sparks = VisualiserParts.Sparks()
    val motes = VisualiserParts.Motes()
    var frame by mutableLongStateOf(0L)
    var seconds = 0f
    private var seenBeats = -1

    /** The cover's size (dp, half each way) for the sparks, and the background's (dp) for the motes: set by what draws them. */
    var coverHalf: Pair<Float, Float>? = null
    var wallSize: Pair<Float, Float>? = null
    var colourCount = 1

    /** Whether anything is still moving: the driver's presence, a ring or a spark alive. */
    val moving: Boolean get() = v.shown || rings.rings.any { it.age < VisualiserParts.LIFE } || sparks.sparks.any { it.alive }

    /** One step of [dt] seconds. */
    fun step(dt: Float, playing: Boolean, loudness: Float, bands: FloatArray?, motesOn: Boolean) {
        v.step(dt, playing, loudness, bands)
        // A beat sets off a ring and a burst (not the count found at the first look).
        if (seenBeats >= 0 && v.beats != seenBeats) {
            rings.beat(v.lastBeat)
            coverHalf?.let { (w, h) -> sparks.beat(v.lastBeat, w, h, colourCount) }
        }
        seenBeats = v.beats
        rings.step(dt)
        sparks.step(dt)
        if (motesOn) wallSize?.let { (w, h) -> motes.step(dt, w, h, v.level) }
        seconds += dt
        frame++
    }
}

/**
 * The visualiser for the open player, or null when none is chosen or the phone's
 * animations are off. It listens to the sound path (SoundLevel; its bands only when a
 * visualiser that needs them is chosen) only while it is there.
 */
@Composable
fun rememberVisualiser(choice: VisualiserChoice, playing: Boolean): VisualiserState? {
    choice.running?.let { return it }
    val still = rememberAnimationsOff()
    if (!choice.any || still) return null
    val state = remember { VisualiserState() }
    val bands = choice.needsBands
    DisposableEffect(bands) {
        val level = SoundLevel.watch()
        val split = if (bands) SoundLevel.watchBands() else ({})
        onDispose {
            level()
            split()
        }
    }
    val playingNow by rememberUpdatedState(playing)
    val motes by rememberUpdatedState(choice.has("particles"))
    LaunchedWhileStarted(state) {
        val heard = FloatArray(SoundBands.COUNT)
        var last = 0L
        while (true) {
            // Stopped and sunk away: look again in a tenth of a second, asking for no frame meanwhile.
            if (!playingNow && !state.moving) {
                delay(100)
                last = 0L
                continue
            }
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else (now - last) / 1_000_000_000f
                last = now
                state.step(dt, playingNow, SoundLevel.now(), if (SoundLevel.bandsNow(heard)) heard else null, motes)
            }
        }
    }
    return state
}

/** The visualisers' colours: the cover's own when chosen and known (VisualiserParts.coverColours), else the song's one colour. */
@Composable
fun visualiserColours(choice: VisualiserChoice, look: MusicLook, art: String?): List<Color> {
    val vivid = if (choice.coverColours) art?.let { CoverLights.of(it) }?.vivid.orEmpty() else emptyList()
    val own = VisualiserParts.coverColours(vivid).map { Color(it) }
    return own.ifEmpty { listOf(look.accent) }
}

// ---- the player's whole background: particles

@Composable
fun VisualiserWallpaper(state: VisualiserState, colours: List<Color>) {
    Canvas(modifier = Modifier.fillMaxSize().testTag("visualiser-particles")) {
        state.frame
        state.wallSize = size.width / density to size.height / density
        val v = state.v
        val swell = VisualiserParts.motesSwell(v.level)
        withTransform({ scale(swell, swell, center) }) {
            for (m in state.motes.motes) {
                val a = m.alpha * m.shown * v.presence
                if (a <= 0.003f) continue
                val r = m.size / 2f * density
                val c = Offset(m.x * density, m.y * density)
                drawCircle(Brush.radialGradient(0f to colours[0], 0.92f to colours[0], 1f to colours[0].copy(alpha = 0f), center = c, radius = r), radius = r, center = c, alpha = a.coerceIn(0f, 1f))
            }
        }
    }
}

// ---- inside the panel: bars, waves

/** The panel's main style ([main]: "bars" or "waves"), drawn on the panel's foot. */
@Composable
fun VisualiserPanel(state: VisualiserState, main: String, colours: List<Color>) {
    if (main != "bars" && main != "waves") return
    Canvas(modifier = Modifier.fillMaxSize().testTag("visualiser-$main")) {
        state.frame
        val v = state.v
        if (v.presence <= 0f) return@Canvas
        if (main == "bars") drawBars(v, colours) else drawWaves(v, state.seconds, colours)
    }
}

private fun DrawScope.drawBars(v: Visualiser, colours: List<Color>) {
    val wDp = size.width / density
    val hDp = size.height / density
    val most = 0.22f * hDp
    val opacity = VisualiserParts.OPACITY * v.presence
    val brush = if (colours.size > 1) {
        Brush.horizontalGradient(colours.map { it.copy(alpha = 0.35f * opacity) })
    } else {
        Brush.verticalGradient(0f to colours[0].copy(alpha = 0.08f * opacity), 1f to colours[0].copy(alpha = 0.45f * opacity), startY = size.height - most * density, endY = size.height)
    }
    for (i in 0 until VisualiserParts.BARS) {
        val (left, wide) = VisualiserParts.bar(i, wDp)
        val tall = VisualiserParts.barHeight(v.levelAt(i / (VisualiserParts.BARS - 1f)), hDp, v.presence)
        // Standing on the foot: the lower cap below the edge, so only the top is round.
        drawRoundRect(brush, topLeft = Offset(left * density, (hDp - tall) * density), size = Size(wide * density, (tall + wide / 2f) * density), cornerRadius = CornerRadius(wide / 2f * density))
    }
}

private fun DrawScope.drawWaves(v: Visualiser, seconds: Float, colours: List<Color>) {
    val wDp = size.width / density
    val most = 0.17f * size.height
    for ((k, w) in VisualiserParts.WAVES.withIndex()) {
        val path = Path()
        path.moveTo(0f, size.height)
        var x = 0f
        var px = 0f
        var py = size.height
        var first = true
        while (x <= wDp + VisualiserParts.WAVE_STEP) {
            val y = size.height - VisualiserParts.waveHeight(w, x, wDp, seconds, v::levelAt) * most * v.presence
            val sx = x * density
            if (first) {
                path.lineTo(sx, y)
                first = false
            } else {
                // Smoothed: a curve to the point half way, with the last point as its pull.
                path.quadraticTo(px, py, (px + sx) / 2f, (py + y) / 2f)
            }
            px = sx
            py = y
            x += VisualiserParts.WAVE_STEP
        }
        path.lineTo(px, py)
        path.lineTo(px, size.height)
        path.close()
        drawPath(path, colours[k % colours.size].copy(alpha = (w.alpha * VisualiserParts.OPACITY * v.presence).coerceIn(0f, 1f)))
    }
}

// ---- around the seek line: mirrored bars

/** The seek line's bars made to reach out with the music (WaveSeek draws it behind each of its own). */
class MirroredBars(private val state: VisualiserState, private val colours: List<Color>) {
    /** Read where it is drawn: the line is drawn again at each step. */
    fun frame(): Long = state.frame

    /** How far bar [i] of [n] reaches each way (dp) when its own covers [covered] dp each way. */
    fun reach(i: Int, n: Int, covered: Float): Float = VisualiserParts.mirroredReach(covered, state.v.levelAt(if (n > 1) i / (n - 1f) else 0f), state.v.presence)

    /** Bar [i] of [n]'s colour: across the colours, lows to highs. */
    fun colour(i: Int, n: Int): Color {
        val c = if (colours.size == 1) colours[0] else colours[((i.toFloat() / maxOf(1, n - 1)) * (colours.size - 1)).toInt().coerceIn(0, colours.size - 1)]
        return c.copy(alpha = (0.35f * VisualiserParts.OPACITY * state.v.presence).coerceIn(0f, 1f))
    }
}

// ---- round the whole player: edge lights

@Composable
fun VisualiserEdges(state: VisualiserState, colours: List<Color>) {
    Canvas(modifier = Modifier.fillMaxSize().testTag("visualiser-edges")) {
        state.frame
        val v = state.v
        if (v.presence <= 0f) return@Canvas
        val e = VisualiserParts.edges(v, VisualiserParts.OPACITY)
        val deep = 0.14f * size.minDimension
        fun band(c: Color, a: Float) = listOf(0f to c.copy(alpha = a), 0.4f to c.copy(alpha = 0.28f * a), 1f to c.copy(alpha = 0f))
        val foot = colours[0]
        val top = colours[1 % colours.size]
        val sides = colours[2 % colours.size]
        drawRect(Brush.verticalGradient(*band(foot, e.foot).toTypedArray(), startY = size.height, endY = size.height - deep), topLeft = Offset(0f, size.height - deep), size = Size(size.width, deep))
        drawRect(Brush.verticalGradient(*band(top, e.top).toTypedArray(), startY = 0f, endY = deep), size = Size(size.width, deep))
        drawRect(Brush.horizontalGradient(*band(sides, e.sides).toTypedArray(), startX = 0f, endX = deep), size = Size(deep, size.height))
        drawRect(Brush.horizontalGradient(*band(sides, e.sides).toTypedArray(), startX = size.width, endX = size.width - deep), topLeft = Offset(size.width - deep, 0f), size = Size(deep, size.height))
    }
}

// ---- round the cover: glow, outline, beat rings, reactive particles

/**
 * What is drawn round the cover, behind it: [cover] is the cover's box in this layer's own
 * place (px), [radius] its corners (px).
 */
@Composable
fun VisualiserArtwork(state: VisualiserState, choice: VisualiserChoice, cover: Rect?, radius: Float, colours: List<Color>) {
    val halo = remember { haloPicture() }
    val tint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    Canvas(modifier = Modifier.fillMaxSize().testTag("visualiser-artwork")) {
        state.frame
        val box = cover ?: return@Canvas
        state.coverHalf = box.width / 2f / density to box.height / 2f / density
        state.colourCount = colours.size
        val v = state.v
        val opacity = VisualiserParts.OPACITY
        if (choice.has("glow") && v.presence > 0f) {
            val s = VisualiserParts.glowScale(v)
            val core = Rect(box.center.x - box.width * s / 2, box.center.y - box.height * s / 2, box.center.x + box.width * s / 2, box.center.y + box.height * s / 2)
            val spreadX = core.width * HALO_SPREAD
            val spreadY = core.height * HALO_SPREAD
            tint.colorFilter = android.graphics.PorterDuffColorFilter(colours[0].toArgb(), android.graphics.PorterDuff.Mode.SRC_IN)
            tint.alpha = (VisualiserParts.glowAlpha(v, opacity) * 255).toInt().coerceIn(0, 255)
            drawIntoCanvas {
                it.nativeCanvas.drawBitmap(halo, null, android.graphics.RectF(core.left - spreadX, core.top - spreadY, core.right + spreadX, core.bottom + spreadY), tint)
            }
        }
        if (choice.main == "outline" && v.presence > 0f) {
            val wDp = size.width / density
            val alpha = (0.5f * opacity * v.presence).coerceIn(0f, 1f)
            val brush = if (colours.size > 1) Brush.sweepGradient((colours + colours[0]).map { it.copy(alpha = alpha) }, center = box.center) else null
            for (spoke in VisualiserParts.spokes(box.width / density, box.height / density, radius / density)) {
                val start = Offset(box.center.x + (spoke.x + spoke.nx * VisualiserParts.SPOKE_OUT) * density, box.center.y + (spoke.y + spoke.ny * VisualiserParts.SPOKE_OUT) * density)
                val long = VisualiserParts.spokeLength(v.levelAt(spoke.reads), wDp, v.presence) * density
                val end = Offset(start.x + spoke.nx * long, start.y + spoke.ny * long)
                if (brush != null) drawLine(brush, start, end, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                else drawLine(colours[0].copy(alpha = alpha), start, end, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        if (choice.has("rings")) {
            val wDp = size.width / density
            for ((slot, r) in state.rings.rings.withIndex()) {
                val a = VisualiserParts.ringAlpha(r, opacity, maxOf(v.presence, 0.001f))
                if (a <= 0f) continue
                val grow = VisualiserParts.ringGrowth(r, wDp) * density
                drawRoundRect(
                    colours[slot % colours.size].copy(alpha = a.coerceIn(0f, 1f)),
                    topLeft = Offset(box.left - grow, box.top - grow), size = Size(box.width + 2 * grow, box.height + 2 * grow),
                    cornerRadius = CornerRadius(radius + grow), style = Stroke(VisualiserParts.ringStroke(r) * density),
                )
            }
        }
        if (choice.has("burst")) {
            for (s in state.sparks.sparks) {
                val a = VisualiserParts.sparkAlpha(s, opacity, maxOf(v.presence, 0.001f))
                if (a <= 0f) continue
                val c = colours[s.colour % colours.size]
                val r = VisualiserParts.sparkSize(s) / 2f * density
                val at = Offset(box.center.x + s.x * density, box.center.y + s.y * density)
                drawCircle(Brush.radialGradient(0f to c, 0.4f to c.copy(alpha = 0.4f), 1f to c.copy(alpha = 0f), center = at, radius = r), radius = r, center = at, alpha = a.coerceIn(0f, 1f))
            }
        }
    }
}

/** How far the glow spreads past the cover each way, as a part of the cover's size (the halo's blur past its square: 72 of 112). */
private const val HALO_SPREAD = 72f / 112f

/** The glow's picture, made once: a white rounded square, blurred far, on a square of 256 (its middle 112 is the cover). */
private fun haloPicture(): android.graphics.Bitmap {
    val bitmap = android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(android.graphics.RectF(72f, 72f, 184f, 184f), 18f, 18f, paint)
    return bitmap
}
