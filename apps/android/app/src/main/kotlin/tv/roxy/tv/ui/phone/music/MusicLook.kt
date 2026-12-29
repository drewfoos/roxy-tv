package tv.roxy.tv.ui.phone.music

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.music.CoverColour
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * The music side's colours. Every one of them is made from a single colour, the [seed]:
 * the cover of what plays (of the album, the artist, the playlist a page is about). The
 * whole side takes it, pages and cards and the bar alike, so the place looks like the
 * music in it. While nothing plays there is no cover to take a colour from, and the side
 * wears the app's OWN colours ([own]): the shows' black page, their grey bar, Roxy's
 * blue. So the hat changes what is on the page and not the colour of the app. (It was a
 * look made from Roxy's blue as from a cover: a navy page and blue-grey cards, which no
 * other page of the app has.)
 *
 * How each surface is made from the colour was read in the source of the player whose
 * look the side follows (Namida; its measurements and rules, never its code: the figures
 * and where each stands are in namida-design-theme.md): a surface is a little of the
 * colour over a dark grey (a card 11%, a row of a list 14%, a sheet 6% over a darker one),
 * the page a near-black with the colour's hue, words are white made a little less than
 * white (82%, 71%, 67% by how much they matter) and never tinted. Ours, on purpose: the
 * colour things are FILLED with ([fill]) is held dark enough for white words on any cover
 * (theirs is one lightness for every hue, and a yellow cover gives a fill white cannot be
 * read on), and a cover that is nearly black or white still gives a fill that can be seen.
 */
@Immutable
class MusicLook(
    val seed: Color,
    /**
     * How much of the app's own colours is in the look: all of it while nothing plays (the
     * seed is then Roxy's blue, which stands for "no cover"), none under a cover's colour,
     * and something between only while one fades into the other.
     */
    val own: Float = if (seed == RoxyColors.accent) 1f else 0f,
) {
    /** The colour itself, fit to write on in white: the play button, the row of what plays. */
    val fill: Color = Color(CoverColour.forWords(seed.toArgb()))

    private val tintedPage: Color = CoverColour.hsl(seed.toArgb()).let { (h, s, _) -> Color(CoverColour.fromHsl(h, minOf(s * 0.35f, 0.22f), 0.10f)) }

    /** The page: nearly black, with the colour's hue; the shows' own black while nothing plays. */
    val page: Color = rest(tintedPage, RoxyColors.background)

    /** A card on the page: an album's, a chip, a badge. */
    val card: Color = rest(over(0.112f, 0xFF232323.toInt()), RoxyColors.surface)

    /** A row of a list (a song): a little more of the colour, and the page showing through. */
    val row: Color = rest(Color(CoverColour.blend(CoverColour.blend(fill.toArgb(), 0.144f, 0xFF232323.toInt()), 0.9f, tintedPage.toArgb())), RoxyColors.surface)

    /** A card on a card, a cover that has no picture, a field to type in. */
    val cardHigh: Color = rest(over(0.128f, 0xFF2B2B2B.toInt()), RoxyColors.surfaceHigh)

    /** The bar at the screen's foot: a card of the colour; the shows' own grey while nothing plays, so the bar does not change when the side does. */
    val bar: Color = rest(over(0.112f, 0xFF232323.toInt()), tv.roxy.tv.ui.phone.NavBarGrey)

    /** A field to type in, where it stands on the bar: a veil of white over the bar, so the box can be told from it under any colour (and under none). */
    val field: Color = Color.White.copy(alpha = 0.10f).compositeOver(bar)

    /** The mark of what is chosen: the bar's current tab, a chip that is on. */
    val pill: Color = rest(over(0.40f, 0xFF2A2A2A.toInt()), RoxyColors.accent.copy(alpha = 0.22f).compositeOver(tv.roxy.tv.ui.phone.NavBarGrey))

    /** What rises over a page: a menu, a window that asks. */
    val sheet: Color = rest(over(0.064f, 0xFF0C0C0C.toInt()), RoxyColors.surface)

    /** What stands out on a dark surface: a link, the icon of the tab the app is on, the played part of a line. A pale tone of the colour; Roxy's blue itself while nothing plays. */
    val accent: Color = rest(tone(seed, strength = 1f, light = 1f, strongest = 0.50f), RoxyColors.accent)

    /** Words and icons on something filled with [accent]. */
    val onAccent: Color = tone(seed, strength = 0.60f, light = 0.10f)

    /** Words and icons on something filled with [fill]. */
    val onFill: Color = Color.White

    /** Where a fill that fades ends (the row of what plays, from its top left to its bottom right). */
    val fillEnd: Color = Color(CoverColour.blend(fill.toArgb(), 0.4f, page.toArgb()))

    /** Words, by how much they matter: a name or a head, a row's first line, a second line. Never white, never tinted. */
    val text: Color = Color.White.copy(alpha = 0.82f)
    val mid: Color = Color.White.copy(alpha = 0.71f)
    val soft: Color = Color.White.copy(alpha = 0.67f)

    /**
     * The colour as it lies on the player's panel: made paler first (39% white in it at the
     * panel's top, 16% at its foot), then laid over the page ([strength]: how much of it;
     * [under]: what it lies on, the page unless the player wears a background).
     */
    fun panelTop(strength: Float, under: Color = page): Color = Color.White.copy(alpha = 0.39f).compositeOver(fill).copy(alpha = strength).compositeOver(under)
    fun panelFoot(strength: Float, under: Color = page): Color = Color.White.copy(alpha = 0.16f).compositeOver(fill).copy(alpha = strength).compositeOver(under)

    /** The play button's disc: the colour, paler towards its top left, and the glow about it. */
    val disc: Color = Color.White.copy(alpha = 0.26f).compositeOver(fill)
    val glow: Color = Color.White.copy(alpha = 0.18f).compositeOver(fill)

    /** Behind what rises over a page. */
    val scrim: Color = Color.Black.copy(alpha = 0.45f)

    /** A hairline: the border of a button that is not filled. */
    val line: Color = accent.copy(alpha = 0.18f)

    /** The inside of a button that is not filled: a breath of the colour. */
    val tint: Color = accent.copy(alpha = 0.06f)

    private fun over(alpha: Float, base: Int): Color = Color(CoverColour.blend(fill.toArgb(), alpha, base))

    /** [tinted] under a cover's colour, [ours] while nothing plays, and the one fading into the other between. */
    private fun rest(tinted: Color, ours: Color): Color = if (own <= 0f) tinted else if (own >= 1f) ours else androidx.compose.ui.graphics.lerp(tinted, ours, own)

    override fun equals(other: Any?): Boolean = other is MusicLook && other.seed == seed && other.own == own
    override fun hashCode(): Int = seed.hashCode() * 31 + own.hashCode()

    companion object {
        /** The look while nothing plays. */
        val Resting = MusicLook(RoxyColors.accent)
    }
}

/**
 * The seed's hue at a lightness of our choosing. [strength] scales how much colour is in
 * it (a grey cover gives greys), [strongest] bounds it where a full colour would be hard
 * to read as a fill.
 */
private fun tone(seed: Color, strength: Float, light: Float, strongest: Float = 1f): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(seed.toArgb(), hsv)
    return Color.hsv(hsv[0], (hsv[1] * strength).coerceIn(0f, strongest), light.coerceIn(0f, 1f))
}

val LocalMusicLook = compositionLocalOf { MusicLook.Resting }

/** The colour the music's side is tinted with just now: the cover of what plays, Roxy's blue while nothing does (see CoverSeed.kt). */
val LocalMusicSeed = compositionLocalOf { RoxyColors.accent }

/** How long the side takes to change colour when the song does. */
const val LOOK_CHANGES_MS = 250

/** How round things are: a row of a list is not (it is a band across the page); a cover, a card, a button and what rises are, each by its own amount. */
object MusicShape {
    val card = RoundedCornerShape(12.dp)
    val cover = RoundedCornerShape(10.dp)
    val smallCover = RoundedCornerShape(8.dp)
    val chip = RoundedCornerShape(8.dp)
    val button = RoundedCornerShape(20.dp)
    val panel = RoundedCornerShape(20.dp)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val window = RoundedCornerShape(24.dp)
    val toast = RoundedCornerShape(12.dp)
}

/**
 * The sizes of the side's words. Three roles tell words apart, by weight more than by
 * size: a head (700), a row's first line and a button (600), a second line (400 to 500).
 * (The figures are the reference's as it draws them: it writes 17, 15 and 13 and draws
 * all its words at 0.85.)
 */
object MusicType {
    val head = 14.5.sp
    val medium = 13.sp
    val small = 11.5.sp
    /** A page's own name (an album's, "On this phone"). */
    val page = 23.sp
    /** What plays, on its page. */
    val playing = 17.sp
    /** The app's own name at the head of Home (the reference writes its own at 32 and draws it at 0.85). */
    val brand = 27.sp
}

/**
 * A text of one line takes exactly [height], whatever it is written in. Japanese and other
 * scripts are drawn in the system's fonts, whose lines are taller, and a text grows by that
 * whatever its line height says: a card with such a name was taller than the one beside it,
 * and a sideways row grew as it came into view. The letters keep their middle.
 */
fun Modifier.oneLine(height: TextUnit): Modifier = layout { text, constraints ->
    val drawn = text.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val high = height.roundToPx()
    layout(drawn.width, high) { drawn.placeRelative(0, (high - drawn.height) / 2) }
}

/** The music side's colours for [content], made from [seed] (see [MusicLook]); a change of colour is a quick fade, not a jump. */
@Composable
fun MusicColors(seed: Color = LocalMusicSeed.current, content: @Composable () -> Unit) {
    val shown by animateColorAsState(seed, tween(LOOK_CHANGES_MS), label = "music colour")
    // The app's own colours while nothing plays, a cover's while something does; one fades into the other with the colour.
    val own by androidx.compose.animation.core.animateFloatAsState(if (seed == RoxyColors.accent) 1f else 0f, tween(LOOK_CHANGES_MS), label = "music colour own")
    val look = remember(shown, own) { MusicLook(shown, own) }
    // Every word of the side is written in the side's own typeface, where the build has it (MusicFont.kt).
    val font = musicFont(LocalContext.current)
    val words = LocalTextStyle.current
    CompositionLocalProvider(LocalMusicLook provides look, LocalTextStyle provides if (font == null) words else words.copy(fontFamily = font), content = content)
}

/**
 * Where a picture of a cover is read from: [address], and under it, until that is there,
 * [under] (null: nothing).
 */
data class ArtFrom(val address: String?, val under: String? = null)

/**
 * The cover named [art] as it is drawn [widthPx] wide. What is on the phone is never waited
 * for: a kept song's cover came with it (KeptExtras), and is what is drawn, with the server
 * there too. (Until 2026-12-27 it was drawn with the server away only, so on a slow line the
 * covers of songs that were on the phone came in one by one.) The name is the picture's own
 * hash, so the copy is never an older one. A picture larger than the copy (the player's, an
 * album's banner) is still the server's while it is there, with the copy under it until it
 * has come.
 */
internal fun artFrom(art: String?, widthPx: Int, online: Boolean, kept: (String?) -> java.io.File?, server: (String?, Int) -> String?): ArtFrom {
    val here = kept(art)?.let { android.net.Uri.fromFile(it).toString() } ?: return ArtFrom(server(art, widthPx))
    return if (online && widthPx > tv.roxy.tv.music.KEPT_COVER_PX) ArtFrom(server(art, widthPx), under = here) else ArtFrom(here)
}

/** See [artFrom]. */
@Composable
fun rememberArt(art: String?, widthPx: Int): ArtFrom {
    val app = tv.roxy.tv.RoxyApp.get(LocalContext.current)
    // Whether the server is there is asked only where it changes something: every row that is drawn would follow it otherwise.
    val online = if (widthPx > tv.roxy.tv.music.KEPT_COVER_PX) app.server.online.collectAsStateWithLifecycle().value else true
    return remember(art, widthPx, online) { artFrom(art, widthPx, online, kept = { app.keptSongs.extras?.cover(it) }, server = app.api.music::artUrl) }
}

/** The one address of the cover named [art] at [widthPx], where it is drawn small or blurred. */
@Composable
fun artAddress(art: String?, widthPx: Int): String? = rememberArt(art, widthPx).address

/** A page of the music side: its colours, and the tinted page itself under [content]. */
@Composable
fun MusicPage(seed: Color = LocalMusicSeed.current, content: @Composable () -> Unit) {
    MusicColors(seed) {
        Box(modifier = Modifier.fillMaxSize().background(LocalMusicLook.current.page)) {
            // The theme behind the page's own (ThemeLayer.kt), when one is on, and not while something hides the page
            // (the open player, a video: it went on drawing under them, six-area audit L1).
            val themes = LocalTheme.current
            val theme = themes.behindShown
            if (theme != tv.roxy.tv.music.Themes.NONE && !themes.covered) ThemeLayer(theme, over = false)
            content()
        }
    }
}
