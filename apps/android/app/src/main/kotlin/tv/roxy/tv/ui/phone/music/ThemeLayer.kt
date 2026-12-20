package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import tv.roxy.tv.music.CoverColour
import tv.roxy.tv.music.Field
import tv.roxy.tv.music.Sprite
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.music.Themes
import tv.roxy.tv.music.Visualiser
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.sin

/**
 * The themes chosen (Prefs: behind the music's pages, and over the whole app), and the
 * moment the calendar is read for. [covered]: the pages are under something that hides
 * them (the open player, a video): the theme behind them is not drawn there.
 */
class ThemeChoice(val behind: String = Themes.NONE, val over: String = Themes.NONE, val now: LocalDateTime = LocalDateTime.now(), val covered: Boolean = false) {
    val behindShown: String get() = Themes.shown(behind, now)
    val overShown: String get() = Themes.shown(over, now)
}

val LocalTheme = compositionLocalOf { ThemeChoice() }

/**
 * The fields of the themes on screen, one a theme and layer, shared by every page that shows
 * it (a page opened shows the particles where they were, as the reference does), stepped
 * once a frame whoever asks; and the music's pulse they move with.
 */
class ThemeFields {
    private val fields = HashMap<Pair<String, Boolean>, Field>()
    private val steppedAt = HashMap<Field, Long>()
    val pulse = Visualiser()
    private var pulseAt = 0L

    fun of(theme: String, over: Boolean): Field? {
        val preset = Themes.preset(theme, over) ?: return null
        return fields.getOrPut(theme to over) { Field(preset.emitters) }
    }

    /** Steps [field] to the frame at [nanos] unless that frame was stepped already. */
    fun step(field: Field, nanos: Long, w: Float, h: Float, playing: Boolean) {
        val last = steppedAt[field]
        steppedAt[field] = nanos
        if (pulseAt != nanos) {
            val dt = if (pulseAt == 0L) 0.016f else (nanos - pulseAt) / 1_000_000_000f
            pulseAt = nanos
            pulse.step(dt, playing, SoundLevel.now(), null)
        }
        if (last == nanos) return
        val dt = if (last == null) 0.016f else (nanos - last) / 1_000_000_000f
        field.step(dt, w, h, pulse.level, pulse.beat)
        steps++
    }

    /** How many times a field was stepped (what a test counts). */
    internal var steps = 0
        private set
}

val LocalThemeFields = staticCompositionLocalOf { ThemeFields() }

/** Whether the music plays, for the themes' pulse. */
val LocalMusicPlaying = compositionLocalOf { false }

/**
 * A theme's field drawn: behind a music page ([over] false, half strong) or over the whole
 * app (a third). Stepped and drawn at most [THEME_FRAME_MS] apart (30 times a second; it was
 * every frame of the screen's, 52 a second here, whether anything played or not). Nothing
 * moves with the phone's animations off or Battery Saver on (the field stands still).
 */
@Composable
fun ThemeLayer(theme: String, over: Boolean, modifier: Modifier = Modifier) {
    val fields = LocalThemeFields.current
    val field = remember(theme, over) { fields.of(theme, over) } ?: return
    val preset = remember(theme, over) { Themes.preset(theme, over) } ?: return
    val look = LocalMusicLook.current
    val still = rememberAnimationsOff()
    val playing = LocalMusicPlaying.current
    val opacity = if (over) Themes.OVER_OPACITY else Themes.BEHIND_OPACITY
    // The app's colour for a particle with none of its own: the look's, made 45% lighter (the reference's, on a dark page).
    val tint = remember(look.fill) { CoverColour.blend(0xFFFFFFFF.toInt(), 0.45f, look.fill.toArgb()) }
    val heard = preset.emitters.any { it.audio > 0f }
    if (heard && !still) {
        DisposableEffect(Unit) {
            val stop = SoundLevel.watch()
            onDispose { stop() }
        }
    }
    var frame by remember { mutableLongStateOf(0L) }
    var box by remember { mutableStateOf(0f to 0f) }
    if (!still) {
        LaunchedEffect(field) {
            var last = 0L
            while (true) {
                var stepped = false
                withFrameNanos { now ->
                    if (frameDue(last, now)) {
                        val (w, h) = box
                        fields.step(field, now, w, h, playing)
                        frame = now
                        last = now
                        stepped = true
                    }
                }
                // No frame is asked for until the next is nearly due: the field moves at 0.4 of real time, and 30 steps
                // a second are smooth. (On a faster screen the frame that comes a little early is passed over.)
                if (stepped) delay(THEME_FRAME_MS - 8)
            }
        }
    }
    val pictures = remember { HashMap<Pair<Sprite, Int>, ImageBitmap>() }
    val filters = remember { HashMap<Int, ColorFilter>() }
    val aurora = remember { AuroraHeld() }
    Canvas(modifier = modifier.fillMaxSize().testTag("theme-${if (over) "over" else "behind"}-$theme")) {
        frame
        box = size.width / density to size.height / density
        val pulse = fields.pulse
        when (preset.scenery) {
            Themes.Scenery.DEEP_WATER -> drawRect(Brush.verticalGradient(0f to Color(0xFF071C3F).copy(alpha = 0.25f * opacity), 1f to Color(0xFF010814).copy(alpha = 0.65f * opacity)))
            Themes.Scenery.AURORA -> drawAurora(field.time, pulse.level, opacity, aurora)
            Themes.Scenery.NONE -> Unit
        }
        if (field.hasWire) {
            var x = 0f
            var last: Offset? = null
            val wire = Color.White.copy(alpha = 0.35f * opacity)
            while (x <= size.width / density + 8f) {
                val at = Offset(x * density, field.wireAt(x) * density)
                last?.let { drawLine(wire, it, at, strokeWidth = 1.2f * density) }
                last = at
                x += 8f
            }
        }
        for (line in field.lines()) {
            drawLine(Color(0xFFC08A2A).copy(alpha = 0.7f * opacity), Offset(line.x1 * density, line.y1 * density), Offset(line.x2 * density, line.y2 * density), strokeWidth = density)
        }
        for (d in field.drawn(pulse.level, pulse.beat) { e, index -> Field.colourOf(e, index, tint) }) {
            val picture = pictures.getOrPut(d.sprite to d.frame) { Sprites.of(d.sprite, d.frame).asImageBitmap() }
            val tall = d.size * density
            val wide = tall * d.sprite.w / d.sprite.h
            val at = Offset(d.x * density, d.y * density)
            val filter = d.colour?.let { c -> filters.getOrPut(c) { ColorFilter.tint(Color(c), BlendMode.Modulate) } }
            rotateRad(d.angle, pivot = at) {
                val left = at.x - wide / 2f
                val top = if (d.sprite.topAnchored) at.y else at.y - tall / 2f
                drawImage(picture, IntOffset.Zero, IntSize(picture.width, picture.height), IntOffset(left.toInt(), top.toInt()), IntSize(wide.toInt().coerceAtLeast(1), tall.toInt().coerceAtLeast(1)), alpha = (d.alpha * opacity).coerceIn(0f, 1f), colorFilter = filter)
            }
        }
    }
}

/** The aurora's points, made again only when the screen's size changes. */
private class AuroraHeld {
    var verts = FloatArray(0)
    var colours = IntArray(0)
    var indices = ShortArray(0)
    var w = 0f
}

/** The aurora's curtains' colours: the reference's mint, blue and violet. */
private val AURORA = intArrayOf(0x4DE8B0, 0x6A8CFF, 0xD06AFF)

/**
 * The aurora (namida-themes.md §4): three curtains, each a band that fades in from a wavy
 * crest, is brightest a tenth of the screen lower and fades out raggedly below, brighter
 * with the music; drawn as triangles between columns 18 dp apart.
 */
private fun DrawScope.drawAurora(t: Float, level: Float, opacity: Float, held: AuroraHeld) {
    val wDp = size.width / density
    val h = size.height
    val columns = (wDp / 18f).toInt() + 2
    if (held.w != wDp) {
        held.w = wDp
        held.verts = FloatArray(columns * 3 * 2)
        held.colours = IntArray(columns * 3)
        val idx = ArrayList<Short>()
        for (c in 0 until columns - 1) for (row in 0 until 2) {
            val a = (c * 3 + row).toShort()
            val b = (c * 3 + row + 1).toShort()
            val a2 = ((c + 1) * 3 + row).toShort()
            val b2 = ((c + 1) * 3 + row + 1).toShort()
            idx += listOf(a, a2, b, b, a2, b2)
        }
        held.indices = idx.toShortArray()
    }
    val paint = android.graphics.Paint().apply { alpha = (opacity * 255).toInt() }
    for (b in 0 until 3) {
        val colour = AURORA[b % AURORA.size]
        for (c in 0 until columns) {
            val x = c * 18f
            val top = h * (0.03f + 0.07f * b)
            val drift = t * (0.30f - 0.06f * b)
            val wave = sin(0.010f * x + drift + 1.7f * b) + 0.5f * sin(0.023f * x - 0.7f * drift + b)
            val crest = top + wave * 0.04f * h
            val curtain = 0.5f + 0.5f * sin(0.017f * x + 0.22f * t + 2.3f * b)
            val bright = (0.22f + 0.30f * curtain) * (0.7f + 0.3f * level)
            val ys = floatArrayOf(crest, crest + 0.096f * h, crest + (0.24f + 0.06f * curtain) * h)
            val alphas = floatArrayOf(0f, bright, 0f)
            for (k in 0 until 3) {
                held.verts[(c * 3 + k) * 2] = x * density
                held.verts[(c * 3 + k) * 2 + 1] = ys[k]
                held.colours[c * 3 + k] = ((alphas[k] * 255).toInt().coerceIn(0, 255) shl 24) or colour
            }
        }
        drawIntoCanvas {
            it.nativeCanvas.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLES, held.verts.size, held.verts, 0, null, 0, held.colours, 0, held.indices, 0, held.indices.size, paint)
        }
    }
}

/**
 * The moment the calendar is read for (the themes' seasons, Wrapped's, a mix's day): now,
 * read again when its answer may change (midnight, or Christmas Eve's 18:00 and Christmas
 * Day's 06:00), whenever the app comes back to a new day or another zone (a phone asleep
 * does not count time for a timer), and when the phone's zone, time or date changes.
 */
@Composable
fun rememberCalendarNow(): LocalDateTime {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(now) {
        val wait = Duration.between(LocalDateTime.now(), Themes.nextLook(now)).toMillis().coerceAtLeast(1_000L)
        delay(wait)
        now = LocalDateTime.now()
    }
    // Back in the app: read again when the day moved on, or the phone is somewhere else now (its zone changed while away).
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val fresh = LocalDateTime.now()
        if (fresh.toLocalDate() != now.toLocalDate() || !fresh.isBefore(Themes.nextLook(now))) now = fresh
        onPauseOrDispose { }
    }
    // While open: the phone's zone, time or date changed (a flight, a clock set by hand).
    val context = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(context) {
        val told = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                now = LocalDateTime.now()
            }
        }
        val asked = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            addAction(android.content.Intent.ACTION_TIME_CHANGED)
            addAction(android.content.Intent.ACTION_DATE_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(context, told, asked, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(told) }
    }
    return now
}
