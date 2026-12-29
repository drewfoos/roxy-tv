package tv.roxy.tv.ui.phone

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import tv.roxy.tv.ui.phone.music.LOOK_CHANGES_MS
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.theme.LocalShowsAccent
import tv.roxy.tv.ui.theme.LocalShowsGround
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsAccent
import tv.roxy.tv.ui.theme.ShowsGround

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

/** What the shows' pages lie on in [look]: its page, card and raised card; the shows' own while the look is the app's own. */
fun showsGroundOf(look: MusicLook): ShowsGround = ShowsGround(look.page, look.card, look.cardHigh)

/**
 * A page every side has (Account, the settings and lists that open from it): in the colours
 * of the [side] it is opened on. On the music's it lies on the song's colour as the tabs
 * beside it do, and its controls wear it whether or not the small player is on the screen;
 * on the shows' it lies on the shows' black, whatever plays (the owner's choice, 2026-12-21).
 */
@Composable
internal fun SharedPage(side: Side, content: @Composable () -> Unit) {
    if (side != Side.Music) {
        Box(modifier = Modifier.fillMaxSize().background(RoxyColors.background)) { content() }
        return
    }
    val look = rememberShowsLook(LocalMusicSeed.current, musicBar = true)
    val ground = remember(look) { showsGroundOf(look) }
    ShowsColorsOf(look) {
        CompositionLocalProvider(LocalShowsGround provides ground) {
            Box(modifier = Modifier.fillMaxSize().background(ground.page)) { content() }
        }
    }
}
