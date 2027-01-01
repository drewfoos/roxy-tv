package tv.roxy.tv.ui.phone

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.phone.music.MusicTab

/**
 * The tabs of a tablet and of an open fold: a rail down the left side, where a phone has its
 * bar at the foot. Along the foot of a screen that wide the five of them lay a hand apart,
 * and the bar took the height a screen on its side has least of. The hat that switches the
 * app's sides leads the rail, as it leads a tab's head on a phone.
 *
 * It lies UNDER the pages: a tab's page leaves its place free ([BesideRail]), and a page
 * pushed over the tabs covers it as it slides in and bares it as it goes. So it is always
 * there; while it is covered ([covered]) it is nothing to press or to read out.
 */
internal val RailWidth = 80.dp

/** How high a tab of the rail is. */
private val RailTab = 66.dp

/** The hat stands on the rail here, so a tab's head has none of its own. */
internal val LocalHatOnRail = compositionLocalOf { false }

/** How much of the screen's left the tabs' rail takes: nothing on a phone. */
@Composable
internal fun railWidth(): Dp = if (titleWide()) RailWidth else 0.dp

/**
 * [content], the page of a tab, beside the rail. It is told of a screen as wide as what the
 * rail leaves, so its columns and cards are reckoned from the room it has. (One place for it
 * with and without a rail: a fold that opens keeps the page as it was.)
 */
@Composable
internal fun BesideRail(content: @Composable () -> Unit) {
    val rail = railWidth()
    val screen = LocalConfiguration.current
    val left = remember(screen, rail) { if (rail == 0.dp) screen else Configuration(screen).apply { screenWidthDp -= rail.value.toInt() } }
    CompositionLocalProvider(LocalConfiguration provides left, LocalHatOnRail provides (rail > 0.dp)) {
        Box(modifier = Modifier.fillMaxSize().padding(start = rail)) { content() }
    }
}

/** The rail of the [side] the app is on; [look]: the music's colours, on its own side and while its bar is on the screen. */
@Composable
internal fun TabRail(
    side: Side, current: Tab, covered: Boolean, profileName: String, avatarUrl: String?, modifier: Modifier = Modifier, homeReloading: Boolean = false, updateDot: Boolean = false,
    look: MusicLook? = null, onSelect: (Tab) -> Unit,
) {
    Column(
        modifier = modifier.fillMaxHeight().width(RailWidth).background(look?.bar ?: NavBarGrey).statusBarsPadding().navigationBarsPadding().testTag("tab-rail")
            .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) { SideHat(size = 32.dp) }
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState(), enabled = !covered).padding(bottom = 56.dp), verticalArrangement = Arrangement.Center) {
            side.tabs.forEach { tab ->
                val place = Modifier.fillMaxWidth().heightIn(min = RailTab)
                if (side == Side.Music) MusicTab(tab, tab == current, profileName, avatarUrl, updateDot, place, enabled = !covered, onSelect = onSelect)
                else ShowsTab(tab, tab == current, profileName, avatarUrl, homeReloading, updateDot, look, place, enabled = !covered, onSelect = onSelect)
            }
        }
    }
}

/** The colours the rail wears: the music's on its side and while its bar is there ([musicBar]), else the shows' own grey and blue. Inside the music's colours. */
@Composable
internal fun railLook(side: Side, musicBar: Boolean): MusicLook? = if (side == Side.Music || musicBar) LocalMusicLook.current else null
