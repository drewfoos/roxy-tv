package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.AppUpdate
import tv.roxy.tv.data.UpdateState
import tv.roxy.tv.ui.phone.music.LocalToast
import tv.roxy.tv.ui.phone.music.MusicBottomBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.ToastHost
import java.io.File

/**
 * The server away and an app update, said without strips at the screen's foot (where the
 * music's player lies on the bottom bar, and the two strips made a stack of five): a cloud
 * in the tabs' heads, a dot on the Account tab, a card on the Account page and a word in
 * passing (Notices.kt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class NoticesTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun <T> setFlow(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(owner) as MutableStateFlow<T>).value = value
    }

    private val build = AppUpdate(versionCode = 300, versionName = "0.9.0", notes = "Music", size = 48_000_000)

    private fun dots() = compose.onAllNodes(hasTestTag("update-dot"), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun clouds() = compose.onAllNodes(hasTestTag("offline-mark"), useUnmergedTree = true).fetchSemanticsNodes().size

    // ---- the rules

    @Test fun anUpdateIsSaidInPassingOnceABuild() {
        assertEquals(build, updateToTell(UpdateState.Available(build), told = 0))
        assertEquals("an older build was said", build, updateToTell(UpdateState.Available(build), told = 299))
        assertNull("this build was said", updateToTell(UpdateState.Available(build), told = 300))
        assertNull("on its way: Update was pressed", updateToTell(UpdateState.Downloading(build, 0.4f), told = 0))
        assertNull(updateToTell(UpdateState.None, told = 0))
    }

    @Test fun theDotStaysWhileTheUpdateIsWaiting() {
        assertFalse(updateWaiting(UpdateState.None))
        assertTrue(updateWaiting(UpdateState.Available(build)))
        assertTrue(updateWaiting(UpdateState.Downloading(build, 0.4f)))
        assertTrue(updateWaiting(UpdateState.Failed(build, "no room")))
    }

    // ---- the dot on the Account tab, on both sides' bars

    @Test fun theShowsBarDotsTheAccountTabWhileAnUpdateWaits() {
        val on = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { BottomBar(current = Tab.Home, profileName = "Drew", avatarUrl = null, updateDot = on.value, onSelect = {}) }
        assertEquals(0, dots())
        on.value = true
        compose.waitForIdle()
        assertEquals(1, dots())
    }

    @Test fun theMusicBarDotsTheAccountTabWhileAnUpdateWaits() {
        compose.setContent { MusicColors { MusicBottomBar(Side.Music.tabs, Tab.MusicHome, profileName = "Drew", avatarUrl = null, updateDot = true, onSelect = {}) } }
        assertEquals(1, dots())
    }

    // ---- the card on the Account page

    @Test fun theCardOffersTheUpdateAndPutsItAway() {
        var installs = 0
        var dismissed = 0
        compose.setContent { UpdateCard(UpdateState.Available(build), onInstall = { installs++ }, onDismiss = { dismissed++ }) }
        compose.onNodeWithText("Roxy TV 0.9.0 is available").assertExists()
        compose.onNodeWithTag("update-install").performClick()
        assertEquals(1, installs)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Not now")).performClick()
        assertEquals(1, dismissed)
    }

    @Test fun whileItDownloadsTheCardHasNothingToPress() {
        compose.setContent { UpdateCard(UpdateState.Downloading(build, 0.42f), onInstall = {}, onDismiss = {}) }
        compose.onNodeWithText("Downloading Roxy TV 0.9.0  ·  42%").assertExists()
        assertEquals(0, compose.onAllNodes(hasTestTag("update-install")).fetchSemanticsNodes().size)
    }

    @Test fun noUpdateNoCard() {
        compose.setContent { UpdateCard(UpdateState.None, onInstall = {}, onDismiss = {}) }
        assertEquals(0, compose.onAllNodes(hasTestTag("update-card")).fetchSemanticsNodes().size)
    }

    // ---- the server away

    @Test fun aTabsHeadShowsTheCloudWhileTheServerIsAway() {
        compose.setContent { TabHeader("Browse") }
        assertEquals(0, clouds())
        setFlow(app.server, "_online", false)
        compose.waitForIdle()
        assertEquals(1, clouds())
        setFlow(app.server, "_online", true)
        compose.waitForIdle()
        assertEquals(0, clouds())
    }

    @Test fun theServerGoingAndComingBackIsSaidInPassing() {
        val toast = ToastHost()
        compose.setContent { androidx.compose.runtime.CompositionLocalProvider(LocalToast provides toast) { ShellNotices(toast) } }
        assertNull("how it is at the start is not news", toast.said)
        setFlow(app.server, "_hasNetwork", false)
        setFlow(app.server, "_online", false)
        compose.waitForIdle()
        assertEquals("You're offline", toast.said?.second)
        setFlow(app.server, "_online", true)
        compose.waitForIdle()
        assertEquals("Back online", toast.said?.second)
        setFlow(app.server, "_hasNetwork", true)
    }

    @Test fun anUpdateOfferedIsSaidOnceWithUpdateOnIt() {
        kotlinx.coroutines.runBlocking { app.prefs.setToldUpdate(0) }
        val toast = ToastHost()
        compose.setContent { ShellNotices(toast) }
        setFlow(app.updates, "_state", UpdateState.Available(build))
        compose.waitForIdle()
        assertEquals("Roxy TV 0.9.0 is available", toast.said?.second)
        assertEquals("Update", toast.action?.label)
        assertEquals("remembered as said", 300, app.prefs.toldUpdate.value)
        // Offered again (the next start's check): not said again.
        toast.gone(toast.said!!.first)
        setFlow(app.updates, "_state", UpdateState.None)
        compose.waitForIdle()
        setFlow(app.updates, "_state", UpdateState.Available(build))
        compose.waitForIdle()
        assertNull(toast.said)
        setFlow(app.updates, "_state", UpdateState.None)
    }

    // ---- an update under way: said until Android's window opens (found on the phone: the word went, and Android's window came out of nowhere)

    @Test fun whatIsSaidWhileAnUpdateIsUnderWay() {
        assertEquals("Downloading Roxy TV 0.9.0  ·  42%", updateWork(UpdateState.Downloading(build, 0.42f)))
        val file = File("x.apk")
        assertEquals("Handing Roxy TV 0.9.0 to Android…", updateWork(UpdateState.Ready(build, file, installing = true)))
        assertNull("Android's window is open: nothing under way", updateWork(UpdateState.Ready(build, file, installing = false)))
        assertNull(updateWork(UpdateState.Available(build)))
        assertNull(updateWork(UpdateState.Failed(build, "no room")))
        assertNull(updateWork(UpdateState.None))
    }

    @Test fun aHeldSayingStaysAndChangesItsWordsWhereItStands() {
        val toast = ToastHost()
        toast.hold("Downloading  ·  1%")
        val n = toast.said!!.first
        toast.hold("Downloading  ·  2%")
        assertEquals(n to "Downloading  ·  2%", toast.said)
        toast.show("Added to the queue")
        assertFalse("something said in passing takes its place for its own time", toast.held)
        toast.letGo()
        assertEquals("and letting go of the held one does not take that away", "Added to the queue", toast.said?.second)
        toast.hold("Downloading  ·  3%")
        toast.letGo()
        assertNull(toast.said)
    }

    @Test fun anUpdateUnderWayIsSaidUntilAndroidsWindowOpens() {
        val toast = ToastHost()
        compose.mainClock.autoAdvance = false
        compose.setContent { ShellNotices(toast); MusicColors { tv.roxy.tv.ui.phone.music.ToastLayer(toast, bottomInset = 0.dp) } }
        fun now(state: UpdateState, ms: Long = 100) {
            setFlow(app.updates, "_state", state)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(ms)
        }
        now(UpdateState.Downloading(build, 0.1f))
        now(UpdateState.Downloading(build, 0.42f), ms = 10_000)
        assertEquals("long past a word's own time", "Downloading Roxy TV 0.9.0  ·  42%", toast.said?.second)
        val file = File("x.apk")
        now(UpdateState.Ready(build, file, installing = true), ms = 10_000)
        assertEquals("Handing Roxy TV 0.9.0 to Android…", toast.said?.second)
        now(UpdateState.Ready(build, file, installing = false))
        assertNull("Android's window is open", toast.said)
        setFlow(app.updates, "_state", UpdateState.None)
    }

    @Test fun anUpdateThatFailsUnderWaySaysSoWithRetry() {
        val toast = ToastHost()
        compose.mainClock.autoAdvance = false
        compose.setContent { ShellNotices(toast) }
        setFlow(app.updates, "_state", UpdateState.Downloading(build, 0.5f))
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        setFlow(app.updates, "_state", UpdateState.Failed(build, "HTTP 500"))
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        assertEquals("The update failed", toast.said?.second)
        assertEquals("Retry", toast.action?.label)
        setFlow(app.updates, "_state", UpdateState.None)
    }

    // ---- where the words said in passing stand (Drew 2026-12-16: lower with no music, above its bar with it)

    @Test fun aWordInPassingStandsJustAboveWhatIsAtTheFoot() {
        val bars = 150.androidx_dp()
        val system = 24.androidx_dp()
        assertEquals("above the bars (the music's bar counted in them)", bars, toastFoot(barShown = true, musicPlayerOpen = false, bars = bars, system = system))
        assertEquals("a page without the bar: only the system's own", system, toastFoot(barShown = false, musicPlayerOpen = false, bars = bars, system = system))
        assertEquals("a player of sound open over everything: not over its buttons", system, toastFoot(barShown = true, musicPlayerOpen = true, bars = bars, system = system))
        val root = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneRoot.kt").readText()
        assertTrue("ToastLayer(toast, toastFoot(barShown = barTab != null, musicPlayerOpen = playerOpen && musicBar || listenOpen && listenBar, bars = bottomInset, system = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()))" in root)
    }

    private fun Int.androidx_dp() = androidx.compose.ui.unit.Dp(this.toFloat())

    // ---- the shell: nothing of the two at the screen's foot any more

    @Test fun theFootHoldsNoUpdateOrOfflineStrip() {
        val root = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneRoot.kt").readText()
        val at = root.indexOf("Column(modifier = Modifier.align(Alignment.BottomCenter).padding(start = rail).onSizeChanged { barsHeight = it.height }.takesTouches()) {")
        assertTrue(at > 0)
        val foot = root.substring(at, root.indexOf("// The music's now-playing page lies over the pages and the bar", at))
        assertFalse(foot, "UpdateBar(" in foot || "UpdateCard(" in foot || "OfflineStrip(" in foot)
        assertTrue("said in passing instead", "ShellNotices(toast)" in root)
        // The tab pages end above what is really there (a remote's bar too), not above a sum of guesses.
        assertTrue("with(density) { barsHeight.toDp() }" in root)
    }
}
