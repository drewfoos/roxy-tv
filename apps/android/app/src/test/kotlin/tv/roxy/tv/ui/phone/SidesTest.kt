package tv.roxy.tv.ui.phone

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app's sides (shows and movies, music, more to come): which of them a server offers,
 * which one the app opens on, and what the hat at the top left does. How the pages of the
 * sides are kept apart is SidePagesTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class SidesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun musicIsOfferedOnlyWhereThereIsSome() {
        assertEquals(listOf(Side.Video), sidesOffered(hasMusic = false))
        assertEquals(listOf(Side.Video, Side.Music), sidesOffered(hasMusic = true))
    }

    @Test fun mangaIsOfferedOnlyWhereThereIsSome() {
        assertEquals(listOf(Side.Video, Side.Manga), sidesOffered(hasMusic = false, hasManga = true))
        assertEquals(listOf(Side.Video, Side.Music, Side.Manga), sidesOffered(hasMusic = true, hasManga = true))
        assertEquals(Side.Manga, sideShown("manga", sidesOffered(hasMusic = true, hasManga = true)))
        assertEquals("the manga went", Side.Video, sideShown("manga", sidesOffered(hasMusic = true)))
    }

    @Test fun podcastsAreOfferedWhereTheServerKnowsOfThem() {
        assertEquals(listOf(Side.Video, Side.Listen), sidesOffered(hasMusic = false, hasListen = true))
        assertEquals("the last of them", listOf(Side.Video, Side.Music, Side.Manga, Side.Listen), sidesOffered(hasMusic = true, hasManga = true, hasListen = true))
        assertEquals("a server from before them", Side.Video, sideShown("listen", sidesOffered(hasMusic = true, hasManga = true)))
    }

    @Test fun theAppOpensOnTheSideLastUsedWhileItIsStillOffered() {
        assertEquals(Side.Music, sideShown("music", sidesOffered(hasMusic = true)))
        assertEquals("the music went (another server, an emptied folder)", Side.Video, sideShown("music", sidesOffered(hasMusic = false)))
        assertEquals(Side.Video, sideShown("video", sidesOffered(hasMusic = true)))
        assertEquals("a side this build does not know", Side.Video, sideShown("radio", sidesOffered(hasMusic = true)))
    }

    // What the shell counts on for every side there is or will be.
    @Test fun everySideHasItsHomeFirstAndTheAccountTab() {
        assertEquals("a side is known by its key in what is kept", Side.entries.size, Side.entries.map { it.key }.toSet().size)
        for (side in Side.entries) {
            assertTrue("${side.name}: its bar has tabs", side.tabs.size >= 2)
            assertEquals("${side.name}: no tab twice", side.tabs.size, side.tabs.toSet().size)
            assertEquals("${side.name}: Home is what the bar starts with", "Home", side.home.label)
            assertTrue("${side.name}: Account is on every side", Tab.Account in side.tabs)
            assertTrue("${side.name}: at most five tabs fit a phone's bar", side.tabs.size <= 5)
        }
        assertEquals("only Account is on two bars", listOf(Tab.Account), Tab.entries.filter { t -> Side.entries.count { t in it.tabs } > 1 })
        assertEquals("a tab that is on no bar cannot be reached", emptyList<Tab>(), Tab.entries.filter { t -> Side.entries.none { t in it.tabs } })
    }

    // The pages behind the music's tiles keep the music's bar; no other pushed page has one.
    @Test fun theBarStaysOnTheMusicsOwnPagesWithTheTabTheyCameFromMarked() {
        assertEquals("on a tab, that tab", Tab.Browse, barTab(Tab.Browse, keepsBar = false, side = Side.Video, tabUnder = Tab.Home))
        assertEquals("an album opened from the Library", Tab.MusicLibrary, barTab(null, keepsBar = true, side = Side.Music, tabUnder = Tab.MusicLibrary))
        assertEquals("one opened from Home", Tab.MusicHome, barTab(null, keepsBar = true, side = Side.Music, tabUnder = Tab.MusicHome))
        assertNull("a show's page has no bar, on either side", barTab(null, keepsBar = false, side = Side.Music, tabUnder = Tab.MusicHome))
        assertNull(barTab(null, keepsBar = false, side = Side.Video, tabUnder = Tab.Browse))
        assertNull("nor a music page that was somehow opened on the shows' side: that bar has no tab for it", barTab(null, keepsBar = true, side = Side.Video, tabUnder = Tab.Browse))
        assertEquals("and the podcasts' pages keep theirs", Tab.ListenFind, barTab(null, keepsBar = true, side = Side.Listen, tabUnder = Tab.ListenFind))
        assertNull("a series of manga has none", barTab(null, keepsBar = true, side = Side.Manga, tabUnder = Tab.MangaHome))
        assertEquals("a tab that is not the music's: its Home", Tab.MusicHome, barTab(null, keepsBar = true, side = Side.Music, tabUnder = Tab.Browse))
    }

    // The tab a page was opened from is read from the side's pages (TabMarkTest presses it through the real bar).
    @Test fun theTabUnderAPageIsTheNearestTabUnderItInTheSidesPages() {
        val artist: Tab? = null // a page pushed over the tabs
        assertEquals("an artist opened from Search, Search come back to as it was left", Tab.MusicSearch, tabUnder(listOf(Tab.MusicHome, Tab.MusicSearch, artist), Side.Music))
        assertEquals("pages opened from pages", Tab.MusicLibrary, tabUnder(listOf(Tab.MusicHome, Tab.MusicLibrary, artist, artist, artist), Side.Music))
        assertEquals("one opened from Home", Tab.MusicHome, tabUnder(listOf(Tab.MusicHome, artist), Side.Music))
        assertEquals("the navigation graph's own entry is no tab", Tab.MusicHome, tabUnder(listOf(null, Tab.MusicHome, artist), Side.Music))
        assertEquals("Account is on both sides", Tab.Account, tabUnder(listOf(Tab.MusicHome, Tab.Account, artist), Side.Music))
        assertEquals("no tab of the side's under it: its Home", Tab.MusicHome, tabUnder(listOf(artist), Side.Music))
        assertEquals(Tab.MusicHome, tabUnder(emptyList(), Side.Music))
        assertEquals("the shows' side the same", Tab.Browse, tabUnder(listOf(Tab.Home, Tab.Browse, artist), Side.Video))
        assertEquals("a tab of the other side's is not this side's", Tab.Home, tabUnder(listOf(Tab.Home, Tab.MusicSearch, artist), Side.Video))
    }

    // ---- the hat

    private var picked: Side? = null

    private fun hat(switch: SideSwitch?) {
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalSideSwitch provides switch) { TabHeader("Browse") }
            }
        }
    }

    private fun both(on: Side) = SideSwitch(on, listOf(Side.Video, Side.Music)) { picked = it }

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun onAServerWithShowsAloneATabsHeaderIsAsItWas() {
        hat(SideSwitch(Side.Video, listOf(Side.Video)) { picked = it })
        assertEquals("no hat to press", 0, count("side-hat"))
        assertEquals("and no arrow", 0, count("side-arrow"))
        // Nor the hat as a mark: the tab's name starts where it always did.
        assertEquals(PhonePad, compose.onNodeWithText("Browse").getUnclippedBoundsInRoot().left)
    }

    // Home draws the hat itself (it always had it): with one side it stays the mark alone.
    @Test fun withNowhereToGoTheHatIsTheMarkAlone() {
        compose.setContent {
            PhoneTheme {
                androidx.compose.foundation.layout.Column {
                    // A server with shows alone, and a page drawn outside the shell.
                    CompositionLocalProvider(LocalSideSwitch provides SideSwitch(Side.Video, listOf(Side.Video)) { picked = it }) { SideHat() }
                    CompositionLocalProvider(LocalSideSwitch provides null) { SideHat() }
                }
            }
        }
        assertEquals("nothing to press", 0, count("side-hat"))
        assertEquals("no arrow", 0, count("side-arrow"))
    }

    @Test fun withMusicToGoToTheHatLeadsTheTabsNameAndCarriesAnArrow() {
        hat(both(Side.Video))
        assertEquals(1, count("side-hat"))
        assertEquals(1, count("side-arrow"))
        assertTrue("the name comes after the hat", compose.onNodeWithText("Browse").getUnclippedBoundsInRoot().left > PhonePad + 28.dp)
        compose.onAllNodes(hasContentDescription("Shows & Movies. Switch to another part of Roxy")).assertCountEquals(1)
    }

    @Test fun theHatListsTheSidesAndTicksTheOneTheAppIsOn() {
        hat(both(Side.Music))
        assertEquals("closed until it is pressed", 0, count("side-music"))
        compose.onNodeWithTag("side-hat").performClick()
        compose.waitForIdle()
        assertEquals(1, count("side-video"))
        assertEquals(1, count("side-music"))
        compose.onAllNodes(hasContentDescription("You are here"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun aPressOnAnotherSideGoesThereAndClosesTheList() {
        hat(both(Side.Video))
        compose.onNodeWithTag("side-hat").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("side-music").performClick()
        compose.waitForIdle()
        assertEquals(Side.Music, picked)
        assertEquals(0, count("side-music"))
    }

    @Test fun aPressOnTheSideTheAppIsOnOnlyClosesTheList() {
        hat(both(Side.Video))
        compose.onNodeWithTag("side-hat").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("side-video").performClick()
        compose.waitForIdle()
        assertNull("nowhere to go", picked)
        assertEquals(0, count("side-video"))
    }
}
