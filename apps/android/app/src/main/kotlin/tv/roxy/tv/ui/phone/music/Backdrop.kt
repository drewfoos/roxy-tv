package tv.roxy.tv.ui.phone.music

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.CoverColour
import tv.roxy.tv.music.Mesh
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.ui.components.RoxyImage

/**
 * The open player's background (Namida's "player background", namida-effects.md): the
 * cover of what plays, blurred, breathing with the music; or a mesh gradient of the
 * cover's colours, drifting. [kind]: "cover", "mesh" or "off". [moves]: with the music
 * (the level is taken in the sound path: SoundLevel). Nothing moves where the phone's
 * animations are turned off. The picture is shaded a little everywhere and more only
 * where words lie on it, as much as THIS picture needs there ([shade]: [rememberShade]).
 */
@Composable
fun PlayerBackdrop(
    kind: String,
    art: String?,
    look: MusicLook,
    shade: Shade,
    moves: Boolean,
    modifier: Modifier = Modifier,
    picture: (@Composable (String) -> Unit)? = null,
) {
    if (!backdropWorn(kind)) return
    val still = rememberAnimationsOff()
    val level = rememberLevel(moves && !still)
    val page = look.page
    Box(modifier = modifier.fillMaxSize().testTag("player-backdrop-$kind")) {
        when (kind) {
            "cover" -> CoverBackdrop(art, level, picture ?: { RoxyImage(it, "", modifier = Modifier.fillMaxSize(), placeholderTextSize = 0) })
            "mesh" -> MeshBackdrop(meshPalette(look, art), level, still)
        }
        Box(modifier = Modifier.fillMaxSize().background(page.copy(alpha = dimOf(kind))))
        Box(
            modifier = Modifier.fillMaxSize().drawBehind {
                drawRect(Brush.radialGradient(0.45f to page.copy(alpha = 0f), 1f to page.copy(alpha = VIGNETTE), center = center, radius = size.minDimension * 0.95f))
            },
        )
        // Under the album's name at the top: solid down past the words, then gone.
        Box(modifier = Modifier.fillMaxWidth().height(TOP_SHADE_HEIGHT).background(Brush.verticalGradient(0f to page.copy(alpha = shade.top), 0.6f to page.copy(alpha = shade.top), 1f to page.copy(alpha = 0f))))
    }
}

/** Whether [kind] is a background the player wears. */
fun backdropWorn(kind: String): Boolean = kind == "cover" || kind == "mesh"

/** The page's colour over the whole picture: a little (the words have their own shading: [Shade]). */
internal fun dimOf(kind: String): Float = if (kind == "mesh") 0.40f else 0.35f

/** The vignette: the page's colour from none at 45% of its radius to this at its edge, its radius 0.95 of the screen's width. */
internal const val VIGNETTE = 0.35f

/** How far down the shading under the album's name reaches (solid for its first 60%: past the words, under the status bar and the top row). */
internal val TOP_SHADE_HEIGHT = 220.dp

/** How much white the mesh takes on at the loudest (its own way of moving with the music). */
internal const val MESH_LIFT = 0.10f

/**
 * How much of the page's colour lies under the words, besides [dimOf]: at the top ([top])
 * and on the lower panel ([panel]), each the least that keeps the words there readable
 * over the lightest part of the picture behind them ([shadeFor]).
 */
data class Shade(val top: Float, val panel: Float) {
    companion object {
        /** All the shading there is: while a cover's lightness is not known yet. */
        val MOST = Shade(1f, 1f)
    }
}

/** What the words at the top see: the picture's [light] under the dim and the top's shading. */
internal fun topSeen(look: MusicLook, kind: String, top: Float, light: Color): Color =
    look.page.copy(alpha = top).compositeOver(look.page.copy(alpha = dimOf(kind)).compositeOver(light))

/** What the words on the panel see, at its top (where the song's colour is strongest): the picture's [light], the dim, the panel. */
internal fun panelSeen(look: MusicLook, kind: String, panel: Float, light: Color): Color =
    panelColours(look, worn = true, shade = panel).first().compositeOver(look.page.copy(alpha = dimOf(kind)).compositeOver(light))

private fun contrast(a: Color, b: Color): Float {
    val hi = maxOf(a.luminance(), b.luminance())
    val lo = minOf(a.luminance(), b.luminance())
    return (hi + 0.05f) / (lo + 0.05f)
}

/** Whether every word of the top reads on [surface] (what is written there: the count, the album's name). */
internal fun topReads(look: MusicLook, surface: Color): Boolean =
    listOf(look.mid, look.soft).all { contrast(it.compositeOver(surface), surface) >= WORDS }

/** Whether every word and mark of the panel reads on [surface]: the song's name, its artist, the times, the lit buttons and the line of what was heard. */
internal fun panelReads(look: MusicLook, surface: Color): Boolean =
    listOf(look.text, look.mid, look.soft).all { contrast(it.compositeOver(surface), surface) >= WORDS } && contrast(look.accent, surface) >= MARKS

/** What a word needs against what is behind it (WCAG's for ordinary text), and a mark (WCAG's for parts of the page). */
internal const val WORDS = 4.5f
internal const val MARKS = 3f

/**
 * The least shading that keeps the words readable over a picture whose lightest parts are
 * [topLight] behind the top's words and [lowLight] behind the panel's: a dark cover is
 * hardly shaded, a white one a great deal.
 */
fun shadeFor(look: MusicLook, kind: String, topLight: Color, lowLight: Color): Shade {
    fun least(reads: (Float) -> Boolean): Float = (0..40).map { it / 40f }.firstOrNull(reads) ?: 1f
    return Shade(
        top = least { topReads(look, topSeen(look, kind, it, topLight)) },
        panel = least { panelReads(look, panelSeen(look, kind, it, lowLight)) },
    )
}

/**
 * The shading for what the player shows now: a cover's by its lightness as read with its
 * colour (CoverLights; all of it until then, so no word is ever unreadable, and eased to
 * the right amount once known); the mesh's by its own lightest colour.
 */
@Composable
fun rememberShade(kind: String, art: String?, look: MusicLook, light: CoverLight? = null): Shade {
    val known = light ?: art?.let { CoverLights.of(it) }
    val target = when {
        !backdropWorn(kind) -> Shade(0f, 0f)
        kind == "mesh" -> meshLight(look.seed, known?.vivid.orEmpty()).let { shadeFor(look, kind, it, it) }
        known == null -> Shade.MOST
        else -> shadeFor(look, kind, Color(known.top), Color(known.low))
    }
    val top by androidx.compose.animation.core.animateFloatAsState(target.top, tween(600), label = "shade-top")
    val panel by androidx.compose.animation.core.animateFloatAsState(target.panel, tween(600), label = "shade-panel")
    return Shade(top, panel)
}

/** The lightest the mesh can be anywhere: a corner is a mix of its four colours, so never lighter than the lightest of them, lifted as on the loudest hit. */
fun meshLight(seed: Color, vivid: List<Int>): Color =
    Color.White.copy(alpha = MESH_LIFT).compositeOver(Color(Mesh.palette(seed.toArgb(), vivid).maxBy { CoverColour.luminance(it) }))

/** The mesh's four colours: the cover's colour turned, and mixed with the cover's own vivid colours where they are known. */
@Composable
private fun meshPalette(look: MusicLook, art: String?): IntArray {
    val vivid = (LocalBackdrop.current.light ?: art?.let { CoverLights.of(it) })?.vivid.orEmpty()
    return remember(look.seed, vivid) { Mesh.palette(look.seed.toArgb(), vivid) }
}

/**
 * The player's lower panel, top to foot. Bare, it is the song's colour over the page; over a
 * background it is the page's colour at [shade] (rememberShade) with a little of the
 * song's colour, so the song's name, its line and the buttons read on it whatever the
 * picture under it (BackdropTest).
 */
fun panelColours(look: MusicLook, worn: Boolean, shade: Float = 1f): List<Color> =
    if (!worn) {
        listOf(look.panelTop(0.34f), look.panelFoot(0.10f))
    } else {
        val under = look.page.copy(alpha = shade)
        listOf(look.panelTop(0.12f, under = Color.Transparent).compositeOver(under), look.panelFoot(0.05f, under = Color.Transparent).compositeOver(under))
    }

/**
 * The background the open player wears, as chosen on this phone (Prefs.musicBackdrop):
 * pages and drawings without it wear none. [picture] draws the cover in place of the
 * server's picture, and [light] says how light it is (the drawings: no picture loads there).
 */
class BackdropChoice(val kind: String = "off", val moves: Boolean = false, val picture: (@Composable (String) -> Unit)? = null, val light: CoverLight? = null)

val LocalBackdrop = androidx.compose.runtime.compositionLocalOf { BackdropChoice() }

private class MeshHeld {
    var w = 0f
    var h = 0f
    var verts = FloatArray(0)
    var indices = ShortArray(0)
    var out = IntArray(0)

    fun make(width: Float, height: Float) {
        val (v, i) = Mesh.grid(width, height)
        w = width
        h = height
        verts = v
        indices = i
        out = IntArray(v.size / 2)
    }
}

/** Whether the phone's animations are off (Settings → Accessibility → Remove animations). */
@Composable
private fun rememberAnimationsOff(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** The music's level as the picture shows it: followed frame by frame while [on], 0 otherwise. */
@Composable
private fun rememberLevel(on: Boolean): () -> Float {
    var shown by remember { mutableFloatStateOf(0f) }
    if (on) {
        DisposableEffect(Unit) {
            val stop = SoundLevel.watch()
            onDispose { stop(); shown = 0f }
        }
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                // Silence shown and silence heard (paused, between songs): look again in a tenth of a second, asking for no frame meanwhile.
                if (shown == 0f && SoundLevel.now() == 0f) {
                    delay(100)
                    last = 0L
                    continue
                }
                withFrameNanos { now ->
                    val dt = if (last == 0L) 16f else (now - last) / 1_000_000f
                    last = now
                    shown = Mesh.follow(shown, SoundLevel.now(), dt)
                }
            }
        }
    }
    return { shown }
}

/**
 * The cover, blurred far past recognition and a little larger than the page (the blur's
 * soft edges stay off it), breathing with the music; another song's fades in over half a
 * second. Drawn small (the blur takes all detail anyway). Before Android 12 there is no
 * blur to be had here: the cover is dimmed further instead.
 */
/** How far the cover is blurred: past recognition, short of one colour (Namida's, at its default, comes to about this). */
private val BLUR = 30.dp

@Composable
private fun CoverBackdrop(art: String?, level: () -> Float, picture: @Composable (String) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val url = remember(art) { app.api.music.artUrl(art, 240) }
    val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Crossfade(targetState = url, animationSpec = tween(500), label = "backdrop-cover") { shown ->
        if (shown == null) return@Crossfade
        Box(
            modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    val s = Mesh.swell(level()) * 1.25f
                    scaleX = s
                    scaleY = s
                    alpha = if (blurs) 1f else 0.5f
                }
                .then(if (blurs) Modifier.blur(BLUR, BlurredEdgeTreatment.Unbounded) else Modifier),
        ) { picture(shown) }
    }
}

/**
 * The cover's colours as a mesh that drifts (a loop about a minute), at most 30 frames a
 * second; a new song's colours come over 1.2 s. With the music it brightens a little on
 * loud parts (the picture's own movement stays its slow drift).
 */
@Composable
private fun MeshBackdrop(palette: IntArray, level: () -> Float, still: Boolean) {
    val colours = palette.mapIndexed { i, c -> animateColorAsState(Color(c), tween(1200), label = "mesh-$i").value }
    var seconds by remember { mutableFloatStateOf(0f) }
    if (!still) {
        LaunchedEffect(Unit) {
            var start = 0L
            var drawn = 0L
            while (true) {
                withFrameNanos { now ->
                    if (start == 0L) start = now
                    if (now - drawn >= 33_000_000L) {
                        drawn = now
                        seconds = (now - start) / 1_000_000_000f
                    }
                }
            }
        }
    }
    // The grid for the box's size, and the colours of its corners (made again only when the size changes; not state: it is drawn, not shown).
    val held = remember { MeshHeld() }
    val paint = remember { android.graphics.Paint() }
    Canvas(modifier = Modifier.fillMaxSize().testTag("player-mesh")) {
        val (w, h) = size.width to size.height
        if (w <= 0f || h <= 0f) return@Canvas
        if (held.w != w || held.h != h) held.make(w, h)
        val verts = held.verts
        val indices = held.indices
        val out = held.out
        Mesh.colours(w, h, seconds, IntArray(4) { colours[it].toArgb() }, out)
        drawIntoCanvas {
            it.nativeCanvas.drawVertices(
                android.graphics.Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, null, 0, out, 0, indices, 0, indices.size, paint,
            )
        }
        val lift = level()
        if (lift > 0f) drawRect(Color.White.copy(alpha = lift * MESH_LIFT))
    }
}
