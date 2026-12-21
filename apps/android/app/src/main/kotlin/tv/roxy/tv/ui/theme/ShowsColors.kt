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

/** What the shows side's controls are drawn in just now (see [ShowsAccent]). */
object ShowsColors {
    val accent: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.accent

    val onAccent: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.onAccent

    val mark: Color
        @Composable @ReadOnlyComposable get() = LocalShowsAccent.current.mark
}
