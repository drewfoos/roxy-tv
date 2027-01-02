package tv.roxy.tv.ui.phone.listen

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.listen.FakeEngine
import tv.roxy.tv.ui.phone.PhoneRoot

/** The podcasts' side in the phone app as it is really put together: from the hat to an episode that plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xhdpi")
class ListenSideTest : ListenPages() {
    private val engines = ArrayList<FakeEngine>()
    private val engine get() = engines.last()

    @Before fun noSound() { app.listen.engineInTests = { FakeEngine(System::currentTimeMillis).also { engines += it } } }
    @After fun silence() { compose.runOnUiThread { app.listen.player.letGo(); app.listen.copies.remove(app.listen.copies.all.value.keys.toList()) }; app.listen.engineInTests = null; runBlocking { app.prefs.setDownloadsWifiOnly(true) } }

    private fun start(side: String = "listen", hasListen: Boolean = true) {
        runBlocking { app.prefs.setHasListen(hasListen); app.prefs.setSide(side) }
        show { PhoneRoot(onUnauthorized = {}) }
    }
    private fun home() { start(); until("the side's Home") { has("listen-hero") } }
    private fun back() { compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; pass(800) }
    private fun words(w: String) { compose.onAllNodes(hasText(w) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick); pass(400) }
    private fun first(tag: String) { compose.onAllNodesWithTag(tag)[0].performSemanticsAction(SemanticsActions.OnClick); pass(400) }
    private fun type(w: String) { compose.onNode(hasSetTextAction()).performTextInput(w); pass(500) }
    private fun tabOn(name: String) = compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().any { it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true }
    private val now get() = app.listen.player.state.value

    @Test fun theServerIsAskedWhetherItHasPodcasts() {
        start("video", hasListen = false)
        until("the side offered") { app.prefs.hasListen.value }
    }

    @Test fun itIsASideUnderTheHatWithTabsOfItsOwn() {
        home()
        for (tab in listOf("Home", "Up Next", "Library", "Find", "Account")) assertTrue(tab, compose.onAllNodes(hasText(tab) and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
        press("side-hat"); until("it under the hat, beside the shows") { reads("Podcasts & Audiobooks") && reads("Shows & Movies") }
        words("Shows & Movies"); until("the shows' tabs") { app.prefs.side.value == "video" && reads("Browse") && !reads("Up Next") }
    }

    @Test fun aServerWithoutThemHasNoSuchSide() {
        says = { if (it.path.startsWith("/v1/listen")) 404 else null }
        start()
        until("the side gone") { !app.prefs.hasListen.value && !has("listen-home") }
    }

    @Test fun fromHomeToAnEpisodeThatPlaysAndBack() {
        home()
        assertTrue("what was begun is what it opens with", reads("Continue listening".uppercase()) && reads("The string"))
        press("listen-hero"); until("its page") { has("listen-item-play") && reads("Knots") }
        assertTrue("a page of the side keeps its bar", has("bar-in-its-own-colours"))
        press("listen-item-play"); until("its bar") { has("listen-bar") }
        assertTrue(now.playing); assertEquals("e1", now.item!!.id)
        assertTrue("a little before where it was left", engine.positionMs in 1_440_000..1_500_000)
        press("listen-bar-open"); until("the player") { has("listen-player") }
        assertTrue("its chapter", reads("Knots"))
        back(); until("the player away") { !has("listen-player-title") }; assertTrue("and it plays on", now.playing && has("listen-bar"))
        back(); until("Home again") { has("listen-hero") }
        press("listen-bar-open"); until("the player") { has("listen-player-show") }
        press("listen-player-show"); until("its podcast, the player put away") { has("listen-show") && !has("listen-player") }
    }

    @Test fun putAwayByASwipeItKeepsThePlaceAndCanBeTakenBack() {
        home(); press("listen-hero"); until("its page") { has("listen-item-play") }; press("listen-item-play"); until("its bar") { has("listen-bar") }
        compose.runOnUiThread { val undo = app.listen.player.close(); pass0 = undo }; until("the bar gone") { !has("listen-bar") }
        until("the place told") { server.asked.any { it.method == "PUT" && it.path == "/v1/listen/items/e1/place" && "stopped" in it.body } }
        compose.runOnUiThread { pass0!!() }; until("the bar back") { has("listen-bar") }
    }
    private var pass0: (() -> Unit)? = null

    @Test fun theVideosAndTheMusicGiveWayAndItGivesWayToThem() {
        home(); press("listen-hero"); until("its page") { has("listen-item-play") }; press("listen-item-play"); until("it plays") { now.playing }
        until("it is what sounded last") { app.prefs.lastSound.value == "listen" }
    }

    @Test fun whatIsNextIsPutInLineAndTakenOut() {
        home(); words("Up Next"); until("the line") { has("listen-next-says") && reads("2 to hear") }
        first("listen-more"); until("its menu") { reads("Take out of Up Next") }
        words("Take out of Up Next"); until("it is out") { server.next == listOf("b1") && reads("1 to hear") }
        until("that is said") { reads("Taken out of Up Next") }
        words("Undo"); until("it is back in its place") { server.next == listOf("e2", "b1") && reads("2 to hear") }
    }

    @Test fun aPodcastFoundIsFollowedFromItsTileAndOpened() {
        home(); words("Find"); until("what is popular") { reads("Popular podcasts") }
        type("night"); until("what was found") { has("listen-found-follow") }
        first("listen-found-follow"); until("it is followed") { "s2" in server.following }
        until("and said") { reads("Following Night Bus") }
        words("Night Bus"); until("its page") { has("listen-show") && reads("The Driver") }
        assertTrue("the tab it was opened from stays marked", tabOn("Find"))
    }

    @Test fun anAddressIsAddedAndARefusalStandsUnderTheField() {
        var refuse = true
        says = { a -> if (refuse && a.method == "POST" && a.path == "/v1/listen/shows") 404 else null }
        home(); words("Find"); until("the ways") { has("listen-way-address") }
        press("listen-way-address"); until("the field") { reads("Its feed, or a page that has it") }
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("night.test/feed"); pass(200)
        words("Add"); pass(1000)
        assertTrue("what was typed is still there", reads("night.test/feed")); assertFalse(has("listen-show"))
        refuse = false
        words("Add"); until("its page") { has("listen-show") && reads("Night Bus") }
        assertEquals("""{"url":"night.test/feed","follow":true}""", server.asked.last { it.method == "POST" && it.path == "/v1/listen/shows" }.body)
    }

    @Test fun whatIsOnThePhoneIsThereWithTheServerAway() {
        home(); press("listen-hero"); until("its page") { has("listen-act-keep") }
        runBlocking { app.prefs.setDownloadsWifiOnly(false) }
        press("listen-act-keep"); until("it is here") { app.listen.copies.page("e1") != null }
        until("its page says so") { reads("On this phone") }
        server.failing = 503
        back(); until("Home") { has("listen-hero") }
        words("Library"); until("the library") { has("listen-library") }; words("On this phone")
        until("the copy") { has("listen-kept-says") && reads("The string") }
        first("listen-play"); until("it plays from the phone") { now.playing && engine.parts.single().here }
    }

    @Test fun aPodcastsPageFollowsAndTakesItBackWhenTheServerSaysNo() {
        var no = false
        says = { a -> if (no && a.path.endsWith("/follow")) 503 else null }
        home(); up("listen-list"); compose.onAllNodes(hasText("Kite Club") and hasClickAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick); pass(400)
        until("its page and its episodes") { has("listen-show") && reads("The wind") }
        no = true; press("listen-follow"); until("it is followed still, and that is said") { reads("Kite Club is still followed.") && reads("Following") }
        no = false; press("listen-follow"); until("no longer") { server.following.isEmpty() && reads("No longer following Kite Club") }
        words("Undo"); until("again") { "s1" in server.following }
    }

    @Test fun noneYetSaysWhatToDo() {
        server.next.clear(); server.following.clear(); server.places.clear()
        says = { if (it.path == "/v1/listen") "{}" else null }
        start(); until("the words") { has("listen-empty") }
        press("listen-empty-find"); until("Find") { has("listen-find") }
        words("Up Next"); until("nothing in line") { has("listen-next-empty") }
        compose.onNodeWithTag("listen-next-empty").assertExists()
    }
}
