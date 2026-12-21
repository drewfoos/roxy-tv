package tv.roxy.tv.ui.phone

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import tv.roxy.tv.ui.phone.music.LOOK_CHANGES_MS
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.theme.LocalShowsAccent
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsAccent

/*
 * Where the shows side's controls take their colour from (ui/theme/ShowsColors.kt): the
 * music's while its small player is on the screen, the shows' own blue otherwise. Decided
 * here once, by the phone's shell, for every page: the Account and Settings pages under the
 * bars in a song's colour looked odd in blue (Drew 2026-12-15), and the video side's controls
 * now follow the song as its bars do (Drew 2026-12-21).
 */

/**
 * The music's colours as the shows side wears them: [seed] (the cover of what plays) while
 * [musicBar] (the music's small player is on the screen), Roxy's blue while it is not. A
 * change is the music's own quick fade, the bars' and the controls' together.
 */
@Composable
fun rememberShowsLook(seed: Color, musicBar: Boolean): MusicLook {
    val target = if (musicBar) seed else RoxyColors.accent
    val shown by animateColorAsState(target, tween(LOOK_CHANGES_MS), label = "shows colour")
    val own by animateFloatAsState(if (target == RoxyColors.accent) 1f else 0f, tween(LOOK_CHANGES_MS), label = "shows colour own")
    return remember(shown, own) { MusicLook(shown, own) }
}

/**
 * The accent of [look] for the shows' controls: its pale tone, with its dark words on it
 * (MusicLookTest and ShowsAccentTest hold both readable for every kind of cover); the shows'
 * own exactly while the look is the app's own.
 */
fun showsAccentOf(look: MusicLook): ShowsAccent = when {
    look.own >= 1f -> ShowsAccent.Own
    look.own <= 0f -> ShowsAccent(look.accent, look.onAccent)
    // Half way (the fade as the bar comes or goes): the words go from one dark to the other; a knob stays dark until the
    // blue is whole again (a white one on a track half way to a pale tone could not be seen).
    else -> ShowsAccent(look.accent, lerp(look.onAccent, ShowsAccent.Own.onAccent, look.own), mark = lerp(look.onAccent, ShowsAccent.Own.onAccent, look.own))
}

/**
 * [content] with the shows' controls in [look]'s accent. The music's own parts used on the
 * shows' pages (its chips, heads and counts: Browse, Downloads) take the same look, so a
 * chip and a button beside it never differ.
 */
@Composable
fun ShowsColorsOf(look: MusicLook, content: @Composable () -> Unit) {
    val accent = remember(look) { showsAccentOf(look) }
    CompositionLocalProvider(LocalShowsAccent provides accent, LocalMusicLook provides look, content = content)
}
