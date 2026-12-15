package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * The music side's colours. Every one of them is made from a single colour, the [seed]:
 * Roxy's blue while nothing plays, and the cover of what plays once there is a player.
 * The whole side takes it, pages and cards and the bar alike, so the place looks like the
 * music in it. The shows-and-movies side keeps its own flat black.
 *
 * Only the seed's hue and how strong it is are taken. How light each surface is, is fixed
 * here, so a white cover does not make a white page and words stay readable on any cover:
 * surfaces are dark, what is written or drawn on them is light.
 */
@Immutable
class MusicLook(val seed: Color) {
    /** The page: nearly black, with a hint of the colour. */
    val page: Color = tone(seed, strength = 0.55f, light = 0.075f)

    /** A card on the page: a row of a list, a section. */
    val card: Color = tone(seed, strength = 0.45f, light = 0.135f)

    /** A card on a card, a pressed card, a cover that has no picture. */
    val cardHigh: Color = tone(seed, strength = 0.42f, light = 0.20f)

    /** The mark of what is chosen: the bar's current tab, a chip that is on. */
    val pill: Color = tone(seed, strength = 0.50f, light = 0.30f)

    /** What stands out: the play button, a link, the icon of the tab the app is on. A pale tone of the colour. */
    val accent: Color = tone(seed, strength = 1f, light = 1f, strongest = 0.50f)

    /** Words and icons on something filled with [accent]. */
    val onAccent: Color = tone(seed, strength = 0.60f, light = 0.10f)

    val text: Color = RoxyColors.onBackground

    /** Second lines: an artist under a title, a count. */
    val soft: Color = tone(seed, strength = 0.18f, light = 0.70f)

    override fun equals(other: Any?): Boolean = other is MusicLook && other.seed == seed
    override fun hashCode(): Int = seed.hashCode()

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

/** How round the music side's cards and covers are. */
object MusicShape {
    val card = RoundedCornerShape(18.dp)
    val cover = RoundedCornerShape(12.dp)
    val smallCover = RoundedCornerShape(9.dp)
}

/** The music side's colours for [content], made from [seed] (see [MusicLook]). */
@Composable
fun MusicColors(seed: Color = RoxyColors.accent, content: @Composable () -> Unit) {
    val look = remember(seed) { MusicLook(seed) }
    CompositionLocalProvider(LocalMusicLook provides look, content = content)
}

/** A page of the music side: its colours, and the tinted page itself under [content]. */
@Composable
fun MusicPage(seed: Color = RoxyColors.accent, content: @Composable () -> Unit) {
    MusicColors(seed) {
        Box(modifier = Modifier.fillMaxSize().background(LocalMusicLook.current.page)) { content() }
    }
}
