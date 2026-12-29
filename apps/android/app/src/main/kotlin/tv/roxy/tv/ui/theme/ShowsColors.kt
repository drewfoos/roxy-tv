package tv.roxy.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The colour the shows side's controls wear (its buttons, chips, switches, progress, links
 * and marks): Roxy's blue, except on the phone while the music's small player is on the
 * screen, when it is the colour of what plays (Drew 2026-12-21: "I'd make the video
 * controls follow the music player's active color theme whenever the mini-player is
 * visible"). The phone's shell decides which, in one place (ui/phone/ShowsLook.kt), for
 * every page under it; a page reads [ShowsColors] and never decides it. Only the controls
 * change: the pages, cards and words keep the shows' own colours.
 */
@Immutable
class ShowsAccent(
    /** What stands out on a dark surface, and what a button is filled with. */
    val accent: Color,
    /** Words and icons on something filled with [accent]. */
    val onAccent: Color,
    /**
     * A switch's knob, or a small mark, laid on [accent]: white on Roxy's blue as it always
     * was; on a cover's pale tone (white itself for a grey cover) the dark words' colour, or
     * the knob could not be told from the track it lies on.
     */
    val mark: Color = onAccent,
) {
    override fun equals(other: Any?): Boolean = other is ShowsAccent && other.accent == accent && other.onAccent == onAccent && other.mark == mark
    override fun hashCode(): Int = (accent.hashCode() * 31 + onAccent.hashCode()) * 31 + mark.hashCode()

    companion object {
        /** The shows side's own: Roxy's blue, with dark words on it (Crunchyroll's black on orange) and white knobs. */
        val Own = ShowsAccent(RoxyColors.accent, Color(0xFF07182B), mark = Color.White)
    }
}

/** The accent for what is under it; the shows' own where nothing says otherwise (the TV, a page drawn on its own). */
val LocalShowsAccent = compositionLocalOf { ShowsAccent.Own }

/**
 * What a page of the shows' lies on: the shows' own black, card and raised card. The pages
 * both sides have (Account and all that opens from it) take the music's where they are
 * opened on the music's side: every other tab there wears the song's colour, and they stood
 * black among them (2026-12-28).
 */
@Immutable
data class ShowsGround(val page: Color, val card: Color, val cardHigh: Color) {
    companion object {
        val Own = ShowsGround(RoxyColors.background, RoxyColors.surface, RoxyColors.surfaceHigh)
    }
}

/** The ground of what is under it; the shows' own where nothing says otherwise. */
val LocalShowsGround = compositionLocalOf { ShowsGround.Own }

/** What the shows side's controls are drawn in just now (see [ShowsAccent]), and what they lie on (see [ShowsGround]). */
object ShowsColors {
    val page: Color
        @Composable @ReadOnlyComposable get() = LocalShowsGround.current.page

    val card: Color
        @Composable @ReadOnlyComposable get() = LocalShowsGround.current.card

    val cardHigh: Color
        @Composable @ReadOnlyComposable get() = LocalShowsGround.current.cardHigh

    val accent: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.accent

    val onAccent: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.onAccent

    val mark: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.mark
}
