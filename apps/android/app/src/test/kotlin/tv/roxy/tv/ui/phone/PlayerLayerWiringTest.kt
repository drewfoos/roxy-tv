package tv.roxy.tv.ui.phone

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What ties the player's layer to the app and to the player, where a real player would
 * have to run to show it (PlayerLayerTest runs the rest for real): read from the source.
 */
class PlayerLayerWiringTest {
    private fun source(name: String) = File("src/main/kotlin/tv/roxy/tv/$name").readText()
    private val root = source("ui/phone/PhoneRoot.kt")
    private val page = source("ui/phone/PhoneEpisode.kt")
    private val session = source("player/PlayerSession.kt")

    @Test fun thePlayerIsDrawnAfterThePagesAndTheBarSoItIsOverThem() {
        val pages = root.indexOf("NavHost(\n")
        val bar = root.indexOf("BottomBar(\n")
        val player = root.indexOf("dock.request?.let { r ->")
        assertTrue("$pages < $bar < $player", pages in 0 until bar && bar < player)
        assertTrue("each opening is a player of its own", "androidx.compose.runtime.key(r.key) {\n                    PhoneEpisode(" in root)
        assertTrue("kept with the activity's state", "rememberSaveable(saver = PlayerDock.Saver) { PlayerDock() }" in root)
    }

    // The page's own Resume or the episode's row tapped under the docked player, or "Play on"
    // for what plays here: on the phone a new player in its place started the episode over
    // from the place last sent to the server (found on a phone: seconds back, from 0 early on).
    @Test fun aPlayOfWhatIsPlayingBringsThatPlayerToTheFront() {
        val at = root.indexOf("fun openEpisode(item: Item, fromStart: Boolean = false, startMs: Long? = null) {")
        val rule = root.substring(at, root.indexOf("DisposableEffect(nav, dock)", at))
        assertTrue("only while there is a player", "app.remote.activePlayer?.takeIf { !it.destroyed && dock.isOpen }" in rule)
        assertTrue(rule, "player.remotePause(false)\n            dock.expand()\n            return\n        }\n        app.items.put(item)\n        dock.open(item.id, item.title, fromStart, startMs)" in rule)
        // Every way a video is opened goes through that rule: the pages' rows and buttons, and the app's own asks.
        assertTrue("app.openPlayerPage = { item, fromStart, startMs -> openEpisode(item, fromStart, startMs) }" in root)
        assertTrue("nothing opens the dock past it", Regex("""dock\.open\(""").findAll(root).count() == 2) // this rule's, and an old stack's page (below)
    }

    // Music asked for before a video and still on its way (GivesWayTest, MenusTest) closed the video when it came. A podcast or a book stops for it too.
    @Test fun everyWayAVideoComesToTheFrontTakesTheSound() {
        assertTrue("opened, or brought back from the dock", "LaunchedEffect(dock.request?.key, dock.mini) { if (dock.isOpen && !dock.mini) { music.giveWay(); app.listen.player.pause() } }" in root)
        assertTrue("the menus' songs know it", "gaveWay = { music.gaveWay.value }," in root)
        assertTrue("and the TV's", "gaveWay = { music.gaveWay.value }," in source("MainActivity.kt") && "startVideo(context, intent, holdMusic = app.musicPlayer::giveWay)" in source("ui/Playback.kt"))
    }

    // Leaving the app by Back is leaving it as the Home gesture does: a playing video goes on in the floating window.
    @Test fun backOnTheFirstPageWithAVideoPlayingInTheDockIsTheFloatingWindow() {
        assertTrue("BackHandler(enabled = dock.isOpen && dock.mini && entry != null && nav.previousBackStackEntry == null && linkActivity?.pipSupported == true && linkActivity.pipArmed) {\n                linkActivity?.enterPip()\n            }" in root)
        // After the pages (it is theirs to go back through first) and before the player (open, Back docks it).
        val at = root.indexOf("BackHandler(enabled = dock.isOpen && dock.mini")
        assertTrue(root.indexOf("NavHost(\n") in 0 until at && at < root.indexOf("dock.request?.let { r ->"))
    }

    // A page opened under an open player would open unseen.
    @Test fun aTvSignInLinkOpensItsPageWithThePlayerDocked() {
        assertTrue("dock.minimize()\n        nav.navigate(Route.LinkTv(c))" in root)
    }

    // The app updated with the player open, when the player was still a page of the stack.
    @Test fun aPlayerPageLeftInAnOldStackOpensThePlayerAndTakesItselfAway() {
        val at = root.indexOf("composable<Route.Episode> { e ->")
        val block = root.substring(at, root.indexOf("composable<", at + 10))
        assertTrue(block, "dock.open(r.id, r.title, r.fromStart, r.startMs.takeIf { it >= 0 })" in block && "nav.popBackStack()" in block)
        assertTrue("and is no player itself", "PhoneEpisode(" !in block)
    }

    @Test fun aCastMembersPageOpensUnderTheDockedPlayer() {
        assertTrue("onOpenPerson = { nav.navigate(Route.Person(it.tmdbId, it.name)); dock.minimize() }" in root)
    }

    @Test fun dockedAndOnTheWayThePlayerHasNothingOfItsOwnOverThePicture() {
        assertTrue("val small by remember { androidx.compose.runtime.derivedStateOf { motion.progress.value > 0f } }" in page)
        assertTrue("override val inPip: Boolean get() = mainActivity?.inPip == true || mainActivity?.pipLeaving == true || small()" in page)
        assertTrue("host.small = { small }" in page)
        // Its controls go, and are back for a paused video opened again (so there is a Play).
        assertTrue("LaunchedEffect(inPip, goingToPip, small) {" in page)
        assertTrue("if (inPip || goingToPip || small) s.hideControls() else if (s.ui.paused) s.showControls()" in page)
    }

    @Test fun dockedThePagesAroundItHearOfWhatWasWatched() {
        assertTrue("LaunchedEffect(mini) { if (mini) session?.pagesInView() }" in page)
        assertTrue("fun pagesInView() {\n        reportProgress(\"tick\")\n        reporter.refreshLists()\n    }" in session)
    }

    @Test fun dockedThereIsNoFullscreenToBeIn() {
        assertTrue(".now(windowLandscape, inPip) && !mini" in page)
    }

    // Until its own first look, half a second on, a new player's controls were the TV's.
    @Test fun aNewPlayersControlsAreThePagesFromItsFirstFrame() {
        assertTrue("scope, host).also { it.refreshUi() }" in page)
    }

    // On the way to the dock the picture's place changes with every frame: the system hears of it when it rests.
    @Test fun thePicturesPlaceIsToldToTheSystemOnceItRests() {
        assertTrue("pictureBounds.collectLatest { r ->\n            kotlinx.coroutines.delay(120)\n            main?.updatePip(host, !s.ui.paused, r)" in page)
        assertTrue("not a state of the page's", "val pictureBounds = remember { kotlinx.coroutines.flow.MutableStateFlow<android.graphics.Rect?>(null) }" in page)
    }
}
