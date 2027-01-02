package tv.roxy.tv.ui.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * The app's sides. A side is one kind of media with a bottom bar of its own; the hat at
 * the top left of every tab switches between them. Shows and movies were the whole app;
 * music is the second side, manga the third, podcasts and audiobooks the fourth, and more may come, so nothing here counts
 * on how many there are: a new kind of media is a new entry, not a tab on another's bar.
 *
 * [tabs] is the side's bottom bar, its Home first. Account is the same page on every side.
 */
internal enum class Side(val key: String, val label: String, val icon: ImageVector, val tabs: List<Tab>) {
    Video("video", "Shows & Movies", Icons.Outlined.Movie, listOf(Tab.Home, Tab.Discover, Tab.Browse, Tab.Watchlist, Tab.Account)),
    Music("music", "Music", Icons.Outlined.MusicNote, listOf(Tab.MusicHome, Tab.MusicLibrary, Tab.MusicPlaylists, Tab.MusicSearch, Tab.Account)),
    Manga("manga", "Manga", Icons.Outlined.AutoStories, listOf(Tab.MangaHome, Tab.Account)),
    Listen("listen", "Podcasts & Audiobooks", Icons.Outlined.Podcasts, listOf(Tab.ListenHome, Tab.ListenNext, Tab.ListenLibrary, Tab.ListenFind, Tab.Account));

    /** The side's first page: the foot of its pages, where Back leaves the app. */
    val home: Tab get() = tabs.first()
}

/**
 * The sides this server has something for: shows and movies always, music and manga when it
 * has any, and podcasts wherever the server knows of them ([hasListen]): what there is to
 * hear is found from there, so an empty one is where it begins.
 */
internal fun sidesOffered(hasMusic: Boolean, hasManga: Boolean = false, hasListen: Boolean = false): List<Side> = Side.entries.filter {
    when (it) {
        Side.Video -> true
        Side.Music -> hasMusic
        Side.Manga -> hasManga
        Side.Listen -> hasListen
    }
}

/** The side to show for the one last used ([saved], a [Side.key]): that one while it is offered, else shows and movies. */
internal fun sideShown(saved: String, offered: List<Side>): Side = offered.firstOrNull { it.key == saved } ?: Side.Video

/**
 * Goes to [tab] of [side], in that side's own pages. The side's Home stays at their foot,
 * so Back on any other tab comes to Home first; each tab is back as it was left.
 */
internal fun NavController.openTab(tab: Tab, side: Side, /** With what was opened from the tab over it, as it was left; false: the tab's own page. */ asLeft: Boolean = true) {
    navigate(tab.route) {
        popUpTo(side.home.route) { saveState = true }
        launchSingleTop = true
        restoreState = asLeft
    }
}

/**
 * A navigation controller for every side: each side has pages of its own. A side's Home
 * is its first page with nothing under it, so Back there leaves the app whichever side
 * the app opened on, and a side that is left keeps its pages untouched until it is
 * returned to.
 *
 * (One set of pages for all sides was tried first. Navigation keeps what was open on a
 * tab under the page it pops up to, so a side's Home could not be both the foot of its
 * tabs and what the side's pages are kept under: a side came back empty.)
 */
@Composable
internal fun rememberSideNavs(): Map<Side, NavHostController> {
    val navs = LinkedHashMap<Side, NavHostController>()
    for (side in Side.entries) key(side.key) { navs[side] = rememberNavController() }
    return navs
}

/**
 * The pages of the side the app is on: [pages] draws a side's own with its controller
 * (a NavHost that starts on the side's Home). Sides change with the short fade the tabs
 * have. What a page of a side remembers of itself (how far a list was scrolled) is kept
 * while another side is shown, as it is from tab to tab. A side that is not shown takes
 * no part in Back: its pages are not on screen (SidePagesTest holds Navigation to that).
 */
@Composable
internal fun SidePages(side: Side, navs: Map<Side, NavHostController>, modifier: Modifier = Modifier, pages: @Composable (Side, NavHostController) -> Unit) {
    val kept = rememberSaveableStateHolder()
    AnimatedContent(targetState = side, modifier = modifier, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(160)) }, label = "side") { shown ->
        kept.SaveableStateProvider(shown.key) { pages(shown, navs.getValue(shown)) }
    }
}

/**
 * The tab the bottom bar marks, or null for no bar. On a tab it is that tab ([onTab]). A
 * page pushed over the tabs has no bar, but for the pages behind the music side's tiles and
 * the podcasts' ([keepsBar]): they keep their side's bar, with the tab they were opened
 * from ([tabUnder]) still marked.
 */
internal fun barTab(onTab: Tab?, keepsBar: Boolean, side: Side, tabUnder: Tab): Tab? =
    onTab ?: if (keepsBar && (side == Side.Music || side == Side.Listen)) tabUnder.takeIf { it in side.tabs } ?: side.home else null

/** The tab a page is, or null: a page pushed over the tabs. */
internal fun tabOf(page: NavDestination): Tab? = Tab.entries.firstOrNull { page.hasRoute(it.route::class) }

/**
 * The tab the page in front was opened from: the nearest of [side]'s tabs under it in the
 * side's pages ([stack]: what [tabOf] says of each, the foot first), else the side's Home.
 *
 * Read from the pages themselves, never remembered as the last tab that was in front: a
 * tab comes back as it was left ([openTab] restores its pages whole), with what was opened
 * on it in front and its own page never in front on the way, so the tab left before it
 * stayed marked (Drew 2026-12-20: an artist opened from Search, then Home, then Search,
 * and Home stayed marked).
 */
internal fun tabUnder(stack: List<Tab?>, side: Side): Tab = stack.lastOrNull { it != null && it in side.tabs } ?: side.home

/** The tab the rail marks (TabRail), which is there under every page: see [tabUnder]. */
@Composable
internal fun rememberTabUnder(nav: NavHostController, side: Side): Tab {
    // A state of its own for each side's controller: one carried over from the side left would be its pages for a frame.
    val stack by key(nav) { nav.currentBackStack.collectAsStateWithLifecycle() }
    return tabUnder(stack.map { tabOf(it.destination) }, side)
}

/**
 * The tab the bottom bar marks for the page in front of [nav] (see [barTab]): [onTab] the
 * tab that page is, if it is one; [keepsBar] it is one of the music's own pages.
 */
@Composable
internal fun rememberBarTab(nav: NavHostController, side: Side, onTab: Tab?, keepsBar: Boolean): Tab? {
    return barTab(onTab, keepsBar, side, rememberTabUnder(nav, side))
}

/** What the hat needs: the side the app is on, the sides it can go to, and the going. */
internal class SideSwitch(
    val current: Side, val offered: List<Side>,
    /** The list of sides is open: one of them is about to be gone to. */
    val opened: () -> Unit = {},
    val pick: (Side) -> Unit,
)

/** Set by the phone's shell. Null where there is nothing to switch (a page drawn on its own in a test): the hat is then the mark alone. */
internal val LocalSideSwitch = compositionLocalOf<SideSwitch?> { null }

/** There is another side to go to: the tabs' headers lead with the hat only then (and not where it stands on the tabs' rail: TabRail). */
@Composable
internal fun canSwitchSides(): Boolean = !LocalHatOnRail.current && (LocalSideSwitch.current?.offered?.size ?: 0) > 1

/**
 * Roxy's hat. Where the server has more than one kind of media it carries a small arrow
 * and opens the list of the app's sides, the one the app is on ticked; a press on another
 * goes there. On a server with shows and movies alone it is the mark it always was: no
 * arrow, nothing to press. On a tablet the rail of the tabs has it, and a page none.
 */
@Composable
internal fun SideHat(modifier: Modifier = Modifier, size: Dp = 32.dp) {
    if (LocalHatOnRail.current) return
    val switch = LocalSideSwitch.current
    if (switch == null || switch.offered.size < 2) {
        WitchHat(modifier = modifier, size = size)
        return
    }
    var open by remember { mutableStateOf(false) }
    // The arrow points the way the list goes: down to open it, up while it is open.
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(180), label = "side arrow")
    Box(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable { open = true; switch.opened() }
                .semantics { contentDescription = "${switch.current.label}. Switch to another part of Roxy"; role = Role.Button }
                .testTag("side-hat"),
        ) {
            WitchHat(size = size)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(22.dp).rotate(turn).testTag("side-arrow"))
        }
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            switch.offered.forEach { side ->
                val here = side == switch.current
                DropdownMenuItem(
                    text = { Text(side.label, fontSize = 15.sp, fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal, color = RoxyColors.onBackground) },
                    leadingIcon = { Icon(side.icon, contentDescription = null, tint = if (here) ShowsColors.accent else RoxyColors.onBackground, modifier = Modifier.size(22.dp)) },
                    trailingIcon = { if (here) Icon(Icons.Filled.Check, contentDescription = "You are here", tint = ShowsColors.accent, modifier = Modifier.size(20.dp)) },
                    onClick = {
                        open = false
                        if (!here) switch.pick(side)
                    },
                    modifier = Modifier.padding(end = 6.dp).testTag("side-" + side.key),
                )
            }
        }
    }
}
