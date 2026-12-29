package tv.roxy.tv.ui.phone.music

import android.os.Build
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import tv.roxy.tv.music.BackdropPicture
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asImageBitmap
import tv.roxy.tv.music.Ambient
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.Image
import kotlinx.coroutines.delay
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.CoverColour
import tv.roxy.tv.music.Mesh
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.ui.components.RoxyImage

/**
 * The width a blurred cover is asked for at (the player's background, the lyrics' ground):
 * blurred by 24-28 dp, it needs no more than the mini-player's copy, and asks that very one.
 */
const val BLURRED_COVER_PX = 320

/**
 * The open player's background (Namida's "player background", namida-effects.md): one of
 * [BACKDROPS]. The cover of what plays (or a picture of the listener's own, [own]),
 * blurred, breathing with the music; a mesh of the cover's colours drifting; stage lights
 * in them; or soft discs of them rising. [moves]: with the music (the level is taken in
 * the sound path: SoundLevel). Nothing moves where the phone's animations are turned off.
 * The scene is shaded a little everywhere and more only where words lie on it, as much as
 * THIS scene needs there ([shade]: [rememberShade]).
 */

@Composable
fun PlayerBackdrop(
    kind: String,
    art: String?,
    look: MusicLook,
    shade: () -> Shade,
    moves: Boolean,
    modifier: Modifier = Modifier,
    picture: (@Composable (String) -> Unit)? = null,
    own: ImageBitmap? = null,
    scene: SceneLight? = null,
    /** How far down the shading under the album's name reaches: less on a screen that is wide and low. */
    topShade: Dp = TOP_SHADE_HEIGHT,
    /** Something lies over the player (a menu): the picture stands where it is until that is gone. Drawn on, it took a TV's graphics half of every picture, and the menu scrolled in jerks. */
    held: () -> Boolean = { false },
) {
    if (!backdropWorn(kind)) return
    val still = rememberAnimationsOff()
    val level = if (kind == COVER || kind == IMAGE) rememberLevel(moves && !still, held) else rememberLevelDrawn(moves && !still)
    val page = look.page
    Box(modifier = modifier.fillMaxSize().testTag("player-backdrop-$kind")) {
        when (kind) {
            COVER -> {
                val url = artAddress(art, BLURRED_COVER_PX)
                BlurredBackdrop(url, level, picture ?: { RoxyImage(it, "", modifier = Modifier.fillMaxSize(), placeholderTextSize = 0) })
            }
            IMAGE -> if (own == null && picture != null) BlurredBackdrop(IMAGE, level, picture) else BlurredBackdrop(own, level) { Image(it, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            MESH -> MeshBackdrop(meshPalette(look, art), level, still, held)
            Ambient.LIGHTS, Ambient.BOKEH -> AmbientBackdrop(kind, meshPalette(look, art), level, still, scene, held)
        }
        if (dimOf(kind) > 0f) Box(modifier = Modifier.fillMaxSize().background(page.copy(alpha = dimOf(kind))))
        // Darker at the edges (a picture or the mesh; the lights and the discs lie on a dark ground of their own, as the reference has them).
        if (vignetted(kind)) {
            Box(
                modifier = Modifier.fillMaxSize().drawBehind {
                    drawRect(Brush.radialGradient(0.45f to page.copy(alpha = 0f), 1f to page.copy(alpha = VIGNETTE), center = center, radius = size.minDimension * 0.95f))
                },
            )
        }
        // Under the album's name at the top: solid down past the words, then gone.
        Box(
            modifier = Modifier.fillMaxWidth().height(topShade).drawBehind {
                val top = shade().top
                drawRect(Brush.verticalGradient(0f to page.copy(alpha = top), 0.6f to page.copy(alpha = top), 1f to page.copy(alpha = 0f)))
            },
        )
    }
}

const val COVER = "cover"
const val MESH = "mesh"
const val IMAGE = "image"

/** The backgrounds there are, in the order the player's menu offers them, with their names. */
val BACKDROPS = listOf("off" to "Off", COVER to "Cover", MESH to "Colours", Ambient.LIGHTS to "Lights", Ambient.BOKEH to "Bokeh", IMAGE to "Your picture")

/** Whether [kind] is a background the player wears. */
fun backdropWorn(kind: String): Boolean = kind != "off" && BACKDROPS.any { it.first == kind }

/** The page's colour over the whole scene: a little (the words have their own shading: [Shade]); none over the lights and the discs, which lie on a dark ground of their own. */
internal fun dimOf(kind: String): Float = when (kind) {
    MESH -> 0.40f
    Ambient.LIGHTS, Ambient.BOKEH -> 0f
    else -> 0.35f
}

/** Whether [kind] is darkened at its edges (the pictures and the mesh). */
internal fun vignetted(kind: String): Boolean = kind != Ambient.LIGHTS && kind != Ambient.BOKEH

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
 * The shading for what the player shows now, read when drawn (a moving scene changes it
 * often: reading it while drawing redraws, nothing more): a cover's by its lightness as
 * read with its colour (CoverLights; all of it until then, so no word is ever unreadable);
 * the mesh's by its own lightest colour; the lights' and the discs' by what lies behind
 * the words at this moment ([scene], said by the scene as it moves). Shading that must
 * grow grows at once; shading that may lessen eases off over a second.
 */
@Composable
fun rememberShade(kind: String, art: String?, look: MusicLook, light: CoverLight? = null, scene: SceneLight? = null): () -> Shade {
    val known = light ?: art?.takeIf { kind != IMAGE }?.let { CoverLights.of(it) }
    fun targetOf(live: CoverLight?): Shade = when {
        !backdropWorn(kind) -> Shade(0f, 0f)
        kind == MESH -> meshLight(look.seed, known?.vivid.orEmpty()).let { shadeFor(look, kind, it, it) }
        kind == Ambient.LIGHTS || kind == Ambient.BOKEH -> live?.let { shadeFor(look, kind, Color(it.top), Color(it.low)) } ?: Shade.MOST
        known == null -> Shade.MOST
        else -> shadeFor(look, kind, Color(known.top), Color(known.low))
    }
    // The scene's light is followed inside the effect, never read here: a moving scene would otherwise make the whole page again each time it moved.
    val first = remember { androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { targetOf(scene?.light) } }
    val top = remember { androidx.compose.animation.core.Animatable(first.top) }
    val panel = remember { androidx.compose.animation.core.Animatable(first.panel) }
    LaunchedEffect(kind, look.seed, known, scene) {
        androidx.compose.runtime.snapshotFlow { targetOf(scene?.light) }.collectLatest { target ->
            coroutineScope {
                launch { if (target.top >= top.value) top.snapTo(target.top) else top.animateTo(target.top, tween(EASE_OFF_MS)) }
                launch { if (target.panel >= panel.value) panel.snapTo(target.panel) else panel.animateTo(target.panel, tween(EASE_OFF_MS)) }
            }
        }
    }
    return { Shade(top.value, panel.value) }
}

/** How long shading that may lessen takes to ease off. */
internal const val EASE_OFF_MS = 1000

/**
 * What lies behind the words of a moving scene at this moment (the lights, the discs): said
 * by the scene a few times a second, read by the shading. Only a change is written.
 */
class SceneLight {
    var light by mutableStateOf<CoverLight?>(null)
        private set

    fun say(now: CoverLight) {
        if (now != light) light = now
    }
}

/**
 * The lightest a scene of lights or discs is behind the words at [seconds] (the music at
 * its loudest), as drawn on a [w] by [h] screen: at the top (the album's name: the top 14%)
 * and on the lower panel (from 60% of the height down); on a screen wider than high
 * anywhere, for its words lie all over it (TvMusicPlaying.kt). Each channel is taken up to
 * the next sixteenth, so a scene that hardly changes says nothing new.
 */
fun sceneLight(kind: String, palette: IntArray, w: Float, h: Float, seconds: Float, age: Float): CoverLight {
    val m = Ambient.moment(kind, w, h, seconds, age, glow = 1f, palette = palette)
    val columns = columnsOf(kind, wide = w > h)
    if (w > h) return upToSixteenths(Ambient.lightestIn(m, columns, 0f, 1f)).let { CoverLight(it, it) }
    return CoverLight(top = upToSixteenths(Ambient.lightestIn(m, columns, 0f, 0.14f)), low = upToSixteenths(Ambient.lightestIn(m, columns, 0.6f, 1f)))
}

internal fun upToSixteenths(colour: Int): Int {
    fun up(v: Int) = minOf(255, (v + 15) / 16 * 16)
    return (0xFF shl 24) or (up((colour shr 16) and 0xFF) shl 16) or (up((colour shr 8) and 0xFF) shl 8) or up(colour and 0xFF)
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

private class MeshHeld(private val columns: Int) {
    var w = 0f
    var h = 0f
    var verts = FloatArray(0)
    var indices = ShortArray(0)
    var out = IntArray(0)

    fun make(width: Float, height: Float) {
        val (v, i) = Mesh.grid(width, height, columns)
        w = width
        h = height
        verts = v
        indices = i
        out = IntArray(v.size / 2)
    }
}

/** The listener's own picture (BackdropPicture) as the player shows it, and how light it is where words lie (as a cover's is read). */
class OwnPicture(val bitmap: ImageBitmap, val light: CoverLight)

/** The listener's own picture, read again whenever it is replaced; null while it is read, or when there is none. */
@Composable
fun rememberOwnPicture(): OwnPicture? {
    val context = LocalContext.current
    val version by BackdropPicture.version.collectAsState()
    return produceState<OwnPicture?>(null, version) {
        value = withContext(Dispatchers.IO) {
            BackdropPicture.load(context)?.let { picture ->
                val small = android.graphics.Bitmap.createScaledBitmap(picture, 32, 32, true)
                val pixels = IntArray(32 * 32).also { small.getPixels(it, 0, 32, 0, 0, 32, 32) }
                OwnPicture(picture.asImageBitmap(), CoverLight.of(pixels, 32))
            }
        }
    }.value
}

/**
 * The music's level as the picture shows it: followed frame by frame while [on], 0
 * otherwise; it stands while the picture is [held].
 */
@Composable
private fun rememberLevel(on: Boolean, held: () -> Boolean): () -> Float {
    val waits by rememberUpdatedState(held)
    var shown by remember { mutableFloatStateOf(0f) }
    if (on) {
        DisposableEffect(Unit) {
            val stop = SoundLevel.watch()
            onDispose { stop(); shown = 0f }
        }
        LaunchedWhileStarted {
            var last = 0L
            while (true) {
                // Silence shown and silence heard (paused, between songs): look again in a tenth of a second, asking for no frame meanwhile.
                if (waits() || (shown == 0f && SoundLevel.now() == 0f)) {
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
 * The level for a scene that moves by its own clock ([rememberSeconds]): worked out each time
 * the scene is drawn, and nothing is drawn for it. Followed frame by frame as a picture's is,
 * it had the lights and the discs drawn 60 times a second for the 30 they move.
 */
@Composable
private fun rememberLevelDrawn(on: Boolean): () -> Float {
    val drawn = remember { LevelDrawn() }
    if (!on) return { 0f }
    DisposableEffect(Unit) {
        val stop = SoundLevel.watch()
        onDispose { stop(); drawn.shown = 0f }
    }
    return drawn::now
}

private class LevelDrawn {
    var shown = 0f
    private var last = 0L

    fun now(): Float {
        val at = System.nanoTime()
        // (A scene that stood still a while goes on from the level it had, not with a leap to the music's.)
        val dt = if (last == 0L) 16f else ((at - last) / 1_000_000f).coerceAtMost(100f)
        last = at
        shown = Mesh.follow(shown, SoundLevel.now(at), dt)
        return shown
    }
}

/** How far a picture is blurred: past recognition, short of one colour (Namida's, at its default, comes to about this). */
private val BLUR = 30.dp

/**
 * A picture ([key]: the cover's address, or the listener's own picture), blurred far past
 * recognition and a little larger than the page (the blur's soft edges stay off it),
 * breathing with the music; another fades in over half a second. The cover is asked for
 * small (the blur takes all detail anyway). Before Android 12 there is no blur to be had
 * here: the picture is dimmed further instead.
 */
@Composable
private fun <T : Any> BlurredBackdrop(key: T?, level: () -> Float, picture: @Composable (T) -> Unit) {
    val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Crossfade(targetState = key, animationSpec = tween(500), label = "backdrop-picture") { shown ->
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

/** Seconds the scene has moved for, moved on at most 30 times a second; 0 for ever where nothing may move, and standing while it is [held]: it goes on from there. */
@Composable
private fun rememberSeconds(still: Boolean, held: () -> Boolean): () -> Float {
    var seconds by remember { mutableFloatStateOf(0f) }
    val waits by rememberUpdatedState(held)
    if (!still) {
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                if (waits()) {
                    delay(100)
                    last = 0L
                    continue
                }
                var moved = false
                withFrameNanos { now ->
                    if (last == 0L) {
                        last = now
                    } else if (frameDue(last, now)) {
                        // (Never a leap: with the app away for an hour no frame came, and the scene goes on from where it was.)
                        seconds += ((now - last) / 1_000_000_000f).coerceAtMost(LEAP_SECONDS)
                        last = now
                        moved = true
                    }
                }
                // Until the next frame is nearly due, no frame is asked for (asked at every one of the screen's, the
                // main thread woke 60 to 120 times a second for 30 that moved).
                if (moved) delay(THEME_FRAME_MS - 8)
            }
        }
    }
    return { seconds }
}

/** The most a scene moves on at once. */
private const val LEAP_SECONDS = 0.25f

/**
 * Drawn [by] times smaller and stretched to its place. For a scene of soft glows only: the
 * drawing costs a sixteenth of the pixels at 4, and while the scene stands still it is one
 * picture that is laid down again, whatever else of the page is drawn anew.
 */
internal fun Modifier.drawnSmall(by: Int): Modifier = layout { scene, room ->
    val w = room.maxWidth
    val h = room.maxHeight
    val small = scene.measure(Constraints.fixed((w + by - 1) / by, (h + by - 1) / by))
    layout(w, h) {
        small.placeWithLayer(0, 0) {
            scaleX = by.toFloat()
            scaleY = by.toFloat()
            transformOrigin = TransformOrigin(0f, 0f)
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
}

/** How many times smaller the lights, the discs and the mesh are drawn. */
private const val SCENE_SMALLER = 4

/** Four colours that come to new ones over 1.2 s (another song's). */
@Composable
private fun rememberPalette(palette: IntArray): () -> IntArray {
    val colours = palette.mapIndexed { i, c -> animateColorAsState(Color(c), tween(1200), label = "palette-$i") }
    return { IntArray(colours.size) { colours[it].value.toArgb() } }
}

/**
 * A scene drawn as a grid of triangles, [columns] across, whose corners [paint] colours
 * (the box's size, the seconds, the music's level, the corners as x, y pairs, the colours
 * out); the grid is made again only when the box's size changes (not state: it is drawn,
 * not shown). [after] draws over it.
 */
@Composable
private fun GridBackdrop(
    columns: Int,
    tag: String,
    seconds: () -> Float,
    level: () -> Float,
    paint: (w: Float, h: Float, seconds: Float, level: Float, verts: FloatArray, out: IntArray) -> Unit,
    after: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = {},
) {
    val held = remember(columns) { MeshHeld(columns) }
    val brush = remember { android.graphics.Paint() }
    Canvas(modifier = Modifier.fillMaxSize().drawnSmall(SCENE_SMALLER).testTag(tag)) {
        val (w, h) = size.width to size.height
        if (w <= 0f || h <= 0f) return@Canvas
        if (held.w != w || held.h != h) held.make(w, h)
        paint(w, h, seconds(), level(), held.verts, held.out)
        drawIntoCanvas {
            it.nativeCanvas.drawVertices(
                android.graphics.Canvas.VertexMode.TRIANGLES, held.verts.size, held.verts, 0, null, 0, held.out, 0, held.indices, 0, held.indices.size, brush,
            )
        }
        after()
    }
}

/**
 * The cover's colours as a mesh that drifts (a loop about a minute); a new song's colours
 * come over 1.2 s. With the music it brightens a little on loud parts (the picture's own
 * movement stays its slow drift).
 */
@Composable
private fun MeshBackdrop(palette: IntArray, level: () -> Float, still: Boolean, held: () -> Boolean) {
    val colours = rememberPalette(palette)
    val seconds = rememberSeconds(still, held)
    GridBackdrop(
        Mesh.COLUMNS, "player-mesh", seconds, level,
        paint = { w, h, s, _, _, out -> Mesh.colours(w, h, s, colours(), out) },
        after = { level().let { lift -> if (lift > 0f) drawRect(Color.White.copy(alpha = lift * MESH_LIFT)) } },
    )
}

/**
 * Stage lights or rising discs in the cover's colours (Ambient.kt), on a dark ground of
 * their own; the music makes them glow. The lights' grid is coarse (their glows are wide
 * and soft), the discs' fine enough that a small disc is round.
 */
@Composable
private fun AmbientBackdrop(kind: String, palette: IntArray, level: () -> Float, still: Boolean, scene: SceneLight?, held: () -> Boolean) {
    val colours = rememberPalette(palette)
    val seconds = rememberSeconds(still, held)
    val waits by rememberUpdatedState(held)
    // What lies behind the words, said ten times a second (worked out on the screen's shape in dp: the scene is the same at any scale).
    val shape = LocalConfiguration.current.let { it.screenWidthDp.toFloat() to it.screenHeightDp.toFloat() }
    if (scene != null) {
        // A scene that does not move (animations off, Battery Saver) is said until a new song's colours have come
        // (1.2 s), and then not again until the next song's: not ten times a second for a picture that stands still.
        LaunchedWhileStarted(kind, shape, still, if (still) palette.toList() else null) {
            var said = 0
            while (!still || said++ < STILL_SAYS) {
                if (!still && waits()) {
                    delay(SAY_EVERY_MS)
                    continue
                }
                val s = seconds()
                val pal = colours()
                val now = withContext(Dispatchers.Default) { sceneLight(kind, pal, shape.first, shape.second, s, age = if (still) Ambient.SWING_SECONDS else s) }
                scene.say(now)
                delay(SAY_EVERY_MS)
            }
        }
    }
    GridBackdrop(
        columnsOf(kind, wide = shape.first > shape.second), "player-$kind", seconds, level,
        paint = { w, h, s, glow, verts, out ->
            // Where nothing may move, the swinging beams stand where they come to rest.
            Ambient.colours(Ambient.moment(kind, w, h, s, age = if (still) Ambient.SWING_SECONDS else s, glow = glow, palette = colours()), verts, out)
        },
    )
}

internal const val LIGHTS_COLUMNS = 16

/** How many columns a scene's grid has. A screen wider than high needs more for the same roundness: the discs and the glows are sized by its lesser side. */
internal fun columnsOf(kind: String, wide: Boolean): Int = (if (kind == Ambient.LIGHTS) LIGHTS_COLUMNS else BOKEH_COLUMNS) * (if (wide) 7 else 4) / 4

/** How often a moving scene says what lies behind the words (it moves slowly; the music is counted at its loudest). */
internal const val SAY_EVERY_MS = 100L

/** How many times a scene that does not move is said: until its colours have come over (1.2 s). */
private const val STILL_SAYS = 15
internal const val BOKEH_COLUMNS = 28
