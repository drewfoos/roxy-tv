package tv.roxy.tv.ui.phone

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The tabs of a tablet and an open fold: a rail at the left with the hat on top, the tab's
 * page beside it and laid out for the room it has; on a phone, however it is held, nothing of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class TabRailTest {
    @get:Rule val compose = createComposeRule()

    private var told: Configuration? = null
    private var columns = 0
    private var hatThere = false
    private var made = 0

    @Composable private fun ThePage() {
        remember { made++ }
        told = LocalConfiguration.current
        columns = columnsFor(3)
        hatThere = LocalHatOnRail.current
        Box(Modifier.fillMaxSize().testTag("page"))
    }

    private fun at(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun theTabsPageHasWhatTheRailLeaves() {
        compose.setContent { PhoneTheme { BesideRail { ThePage() } } }
        assertEquals(DpRect(80.dp, 0.dp, 1280.dp, 800.dp), at("page"))
        assertEquals("it is told how wide it is", 1200 to 800, told!!.let { it.screenWidthDp to it.screenHeightDp })
        assertEquals("posters are counted from that", 9, columns)
        assertTrue("and the hat is not its own to draw", hatThere)
        assertTrue("still a tablet's page", TitleWide.on(told!!.smallestScreenWidthDp.toFloat()))
    }

    @Test @Config(qualifiers = "w707dp-h823dp-port-mdpi") fun alsoOnAnOpenFold() {
        compose.setContent { PhoneTheme { BesideRail { ThePage() } } }
        assertEquals(DpRect(80.dp, 0.dp, 707.dp, 823.dp), at("page"))
        assertEquals(627 to 5, told!!.screenWidthDp to columns)
    }

    private fun aPhonesPage(wide: Int, high: Int) {
        compose.setContent { PhoneTheme { BesideRail { ThePage() } } }
        assertEquals(DpRect(0.dp, 0.dp, wide.dp, high.dp), at("page"))
        assertEquals(wide to false, told!!.screenWidthDp to hatThere)
    }
    @Test @Config(qualifiers = "w384dp-h832dp-port-mdpi") fun aPhoneHasNoRail() = aPhonesPage(384, 832)
    @Test @Config(qualifiers = "w832dp-h384dp-land-mdpi") fun norOneLyingOnItsSideBehindAVideo() = aPhonesPage(832, 384)

    /** A fold that is opened has the page it had, where it was. */
    @Test fun aFoldThatOpensKeepsItsPage() {
        var open by mutableStateOf(false)
        compose.setContent {
            val here = LocalConfiguration.current
            val screen = Configuration(here).apply { smallestScreenWidthDp = if (open) 707 else 384; screenWidthDp = smallestScreenWidthDp }
            CompositionLocalProvider(LocalConfiguration provides screen) { PhoneTheme { BesideRail { ThePage() } } }
        }
        compose.waitForIdle()
        assertEquals(384, told!!.screenWidthDp)
        open = true
        compose.waitForIdle()
        assertEquals(627, told!!.screenWidthDp)
        assertEquals("the page was made once", 1, made)
    }

    private val pressed = mutableListOf<Tab>()
    private var picked: Side? = null
    private var covered by mutableStateOf(false)
    private fun rail(side: Side, on: Tab) = compose.setContent {
        PhoneTheme {
            CompositionLocalProvider(LocalSideSwitch provides SideSwitch(side, listOf(Side.Video, Side.Music)) { picked = it }) {
                Box(Modifier.fillMaxSize()) {
                    tv.roxy.tv.ui.phone.music.MusicColors { TabRail(side, on, covered, "Owl", null, look = railLook(side, false), onSelect = { pressed += it }) }
                    BesideRail { TabHeader("The page") }
                }
            }
        }
    }

    @Test fun theTabsStandUnderEachOtherAtTheSideAndAreWhatTheBarHas() {
        rail(Side.Video, Tab.Home)
        assertEquals(DpRect(0.dp, 0.dp, 80.dp, 800.dp), at("tab-rail"))
        val places = Side.Video.tabs.map { tab -> compose.onNodeWithText(tab.label).getUnclippedBoundsInRoot() }
        assertEquals("one under the other, in the bar's order", places.map { it.top }.sorted(), places.map { it.top })
        assertTrue("about the middle of the screen: $places", places.first().top > 200.dp && places.last().bottom < 600.dp)
        Side.Video.tabs.forEach { compose.onNodeWithText(it.label).performClick() }
        assertEquals(Side.Video.tabs, pressed)
        // The place between two tabs, at the rail's very edge, is a tab's as well.
        pressed.clear()
        compose.onRoot().performTouchInput { click(Offset(3f, places[1].top.value)) }
        assertEquals(listOf(Side.Video.tabs[1]), pressed)
    }

    @Test fun theHatLeadsTheRailAndNotThePage() {
        rail(Side.Video, Tab.Browse)
        assertEquals("one hat", 1, count("side-hat"))
        val hat = at("side-hat")
        assertTrue("on the rail: $hat", hat.left >= 0.dp && hat.right <= 80.dp && hat.bottom < 90.dp)
        assertEquals("the page's name begins at its edge", 80.dp + PhonePad, compose.onNodeWithText("The page").getUnclippedBoundsInRoot().left)
        compose.onNodeWithTag("side-hat", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Music").performClick()
        assertEquals("it switches the sides as a phone's does", Side.Music, picked)
    }

    @Test fun underAPageItIsNothingToPressOrToReadOut() {
        rail(Side.Music, Tab.MusicHome)
        val middle = compose.onNodeWithTag("music-tab-MusicHome").getUnclippedBoundsInRoot().let { Offset((it.left.value + it.right.value) / 2, (it.top.value + it.bottom.value) / 2) }
        compose.onRoot().performTouchInput { click(middle) }
        assertEquals(listOf(Tab.MusicHome), pressed)
        covered = true
        compose.waitForIdle()
        assertEquals("nothing of it is read out", 0, (Side.Music.tabs.map { "music-tab-" + it.name } + "side-hat").sumOf { compose.onAllNodes(hasTestTag(it)).fetchSemanticsNodes().size })
        compose.onRoot().performTouchInput { click(middle) }
        assertEquals("and a finger on it does nothing", listOf(Tab.MusicHome), pressed)
    }

    @Test fun pagesOfSettingsAreAColumnInTheMiddle() {
        assertEquals(listOf(240.dp, 0.dp, 0.dp), listOf(1200, 720, 384).map { Across.besideColumn(it) })
        compose.setContent { PhoneTheme { PhoneChangePassword(onBack = {}) } }
        val field = compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().first().boundsInRoot
        assertTrue("a field is as wide as the column: $field", field.left in 296f..312f && field.right in 968f..984f) // (its words stand in from its edge)
    }

    /** Every page of settings is such a column; one that was forgotten has its switches a screen away from their words. */
    @Test fun everyPageOfSettingsIsOne() {
        val here = java.io.File("src/main/kotlin/tv/roxy/tv/ui/phone")
        val pages = listOf(
            "PhoneAccount", "PhoneTranscodingSettings", "PhoneWebhooks", "PhoneListeningHistory", "PhoneLegal", "PhoneArrSettings", "PhoneUsers", "PhoneRequests",
            "PhoneChangePassword", "PhoneLinkTv", "PhoneLibrarySettings", "PhoneMediaFolders", "PhoneFanartSettings", "PhoneServerAddresses",
        )
        val without = pages.filter { p -> java.io.File(here, "$p.kt").readText().let { "ColumnPad" !in it && "besideColumn()" !in it } }
        assertEquals(emptyList<String>(), without)
        // What is called a page of settings and is in no list.
        val unknown = here.listFiles()!!.map { it.nameWithoutExtension }.filter { it.startsWith("Phone") && ("Settings" in it || it.endsWith("History")) && it !in pages }
        assertEquals("new pages of settings: is it a column on a tablet?", emptyList<String>(), unknown)
    }
}
