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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.Mesh
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.ui.components.RoxyImage

/**
 * The open player's background (Namida's "player background", namida-effects.md): the
 * cover of what plays, blurred and dimmed, breathing with the music; or a mesh gradient of
 * the cover's colours, drifting. [kind]: "cover", "mesh" or "off". [moves]: with the music
 * (the level is taken in the sound path: SoundLevel). Nothing moves where the phone's
 * animations are turned off.
 */
@Composable
fun PlayerBackdrop(
    kind: String,
    art: String?,
    seed: Color,
    page: Color,
    moves: Boolean,
    modifier: Modifier = Modifier,
    picture: (@Composable (String) -> Unit)? = null,
) {
    if (kind != "cover" && kind != "mesh") return
    val still = rememberAnimationsOff()
    val level = rememberLevel(moves && !still)
    Box(modifier = modifier.fillMaxSize().testTag("player-backdrop-$kind")) {
        when (kind) {
            "cover" -> CoverBackdrop(art, level, picture ?: { RoxyImage(it, "", modifier = Modifier.fillMaxSize(), placeholderTextSize = 0) })
            "mesh" -> MeshBackdrop(seed, level, still)
        }
        // Dimmed with the page's own colour so the words over it read, and darker at its edges.
        Box(modifier = Modifier.fillMaxSize().background(page.copy(alpha = dimOf(kind))))
        Box(
            modifier = Modifier.fillMaxSize().drawBehind {
                drawRect(Brush.radialGradient(0.45f to page.copy(alpha = 0f), 1f to page.copy(alpha = VIGNETTE), center = center, radius = size.minDimension * 0.95f))
            },
        )
    }
}

/** Whether [kind] is a background the player wears. */
fun backdropWorn(kind: String): Boolean = kind == "cover" || kind == "mesh"

/** How much of the page's colour lies over the picture: a blurred cover a little more than the softer mesh (Namida's dim: a half or more). */
internal fun dimOf(kind: String): Float = if (kind == "mesh") 0.5f else 0.6f

/** The vignette: the page's colour from none at 45% of its radius to this at its edge, its radius 0.95 of the screen's width (Namida's). */
internal const val VIGNETTE = 0.6f

/**
 * The player's lower panel, top to foot. Bare, it is the song's colour over the page; over a
 * background it is the page's colour at [PANEL_SHADE] with less of the song's colour, so the
 * song's name, its line and the buttons read on it whatever the picture under it (a white
 * cover is the worst: BackdropTest).
 */
fun panelColours(look: MusicLook, worn: Boolean): List<Color> =
    if (!worn) {
        listOf(look.panelTop(0.34f), look.panelFoot(0.10f))
    } else {
        val shade = look.page.copy(alpha = PANEL_SHADE)
        listOf(look.panelTop(0.12f, under = Color.Transparent).compositeOver(shade), look.panelFoot(0.05f, under = Color.Transparent).compositeOver(shade))
    }

internal const val PANEL_SHADE = 0.75f

/** How much white the mesh takes on at the loudest (its own way of moving with the music). */
internal const val MESH_LIFT = 0.10f

/**
 * The background the open player wears, as chosen on this phone (Prefs.musicBackdrop):
 * pages and drawings without it wear none. [picture] draws the cover in place of the
 * server's picture (the drawings: no picture loads there).
 */
class BackdropChoice(val kind: String = "off", val moves: Boolean = false, val picture: (@Composable (String) -> Unit)? = null)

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
                .then(if (blurs) Modifier.blur(48.dp, BlurredEdgeTreatment.Unbounded) else Modifier),
        ) { picture(shown) }
    }
}

/**
 * The cover's colours as a mesh that drifts (a loop about a minute), at most 30 frames a
 * second; a new song's colours come over 1.2 s. With the music it brightens a little on
 * loud parts (the picture's own movement stays its slow drift).
 */
@Composable
private fun MeshBackdrop(seed: Color, level: () -> Float, still: Boolean) {
    val palette = remember(seed) { Mesh.palette(seed.toArgb()) }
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
