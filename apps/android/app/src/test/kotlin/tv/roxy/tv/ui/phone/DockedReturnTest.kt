package tv.roxy.tv.ui.phone

import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import tv.roxy.tv.player.FakeHolder
import tv.roxy.tv.player.ShowServer
import tv.roxy.tv.player.SlowMpv
import tv.roxy.tv.player.newReportQueue
import kotlin.math.abs

/**
 * The same return as BackToTheAppPlaceTest's (2026-12-26: 480p, the app left and opened
 * again, the bar at 0:00 before the picture), in the app as it is put together: the player
 * docked over the music's Search, the app left there, opened again, and the player opened
 * from its card before the conversion has a picture again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class DockedReturnTest {
    // (The pages' work is resumed on the test's own thread, which is the app's main one, as in
    // the app; the rule's own way resumes it on whichever thread an answer came in, and the
    // player was made on one while the main thread already heard its first events.)
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(effectContext = StandardTestDispatcher())
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val show = ShowServer()
    private var mpv: SlowMpv? = null
    private val holder = FakeHolder()

    @After fun stop() {
        show.close()
        runBlocking { app.prefs.setSide(Side.Video.key); app.prefs.setHasMusic(false); app.prefs.clearSession(); app.prefs.saveSettings(PlayerSettings()) }
    }

    private fun step(ms: Long = 50) {
        Snapshot.sendApplyNotifications()
        mpv?.plays(ms / 1000.0)
        compose.mainClock.advanceTimeBy(ms)
        // (The player's own looks and waits are on the main thread's clock, not on the pages'.)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        Thread.sleep(2)
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            step()
            if (runCatching(condition).getOrDefault(false)) return
            if (System.currentTimeMillis() > end) fail("waited in vain for: $what")
        }
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun box(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private val screen get() = compose.onRoot().fetchSemanticsNode().boundsInRoot
    private fun open() = there("dock-video") && !there("dock-card") && box("dock-video").width >= screen.width - 1f
    private fun docked() = there("dock-card") && box("dock-video").width < screen.width * 0.5f

    private fun surfaces(v: View, out: MutableList<SurfaceView> = mutableListOf()): List<SurfaceView> {
        if (v is SurfaceView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) surfaces(v.getChildAt(i), out)
        return out
    }
    /** The system gives the page its surface, or takes it (Robolectric's holders do neither). */
    private fun surface(on: Boolean) = compose.runOnUiThread {
        for (sv in surfaces(compose.activity.window.decorView)) for (cb in shadowOf(sv).fakeSurfaceHolder.callbacks.toList())
            if (on) cb.surfaceCreated(holder) else cb.surfaceDestroyed(holder)
    }

    /** What the open player's time says, or null while it is not drawn. */
    private fun times(): List<String> = compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("dock-video")), useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() }.filter { Regex("""\d+:\d\d.*""").matches(it) }

    @Test fun dockedOverTheMusicsSearchTheAppLeftAndOpenedAgain() {
        newReportQueue()
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = show.server.url, token = "t", profileId = "p1", lastProfileId = "p1", serverId = "srv-1"))
            app.prefs.saveSettings(app.prefs.settings.value.copy(qualityWifi = "480", qualityMobile = "480", autoSkip = false))
            app.prefs.setHasMusic(true); app.prefs.setSide(Side.Music.key)
        }
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneRoot(onUnauthorized = {}) }
        until("the music's pages") { app.openPlayerPage != null && compose.onAllNodesWithText("Search").fetchSemanticsNodes().isNotEmpty() }
        val before = runCatching { MPVLib.newest() }.getOrNull()
        compose.runOnUiThread { app.openPlayerPage!!(Item(id = "i1", type = "episode", title = "Episode 1", seriesId = "show", seriesTitle = "Show"), false, 195_600L) }
        until("the open player") { open() && runCatching { MPVLib.newest() !== before }.getOrDefault(false) && surfaces(compose.activity.window.decorView).isNotEmpty() }
        val m = SlowMpv(MPVLib.newest()).also { mpv = it }
        surface(on = true)
        until("the conversion asked for") { m.asked.isNotEmpty() }
        assertTrue(m.asked.toString(), "height=480" in m.asked.last().url)
        m.opened(); step(); m.picture(); repeat(60) { step() }
        assertTrue("it plays: ${m.place}", m.place!! > 197.0)

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        until("the docked player") { docked() }
        // Another page of the app: the music's Search.
        val bar = compose.onAllNodesWithText("Search").fetchSemanticsNodes().maxBy { it.boundsInRoot.top }.boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(bar.center.x, bar.center.y)) }
        repeat(20) { step() }
        assertTrue("still docked", docked())

        // The app is left: stopped, then its surface goes. And opened again.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        surface(on = false)
        repeat(6) { step() }
        val at = m.place!!
        val asked = m.asked.size
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        surface(on = true)
        until("the conversion asked for again") { m.asked.size > asked }
        assertEquals("from where it was", at, m.asked.last().begins, 0.05)
        m.opened()
        repeat(10) { step() }
        assertEquals("mpv has no place of it yet", 0.0, m.place!!, 0.0)

        // Opened from its card, still without a picture.
        compose.onNodeWithTag("dock-card").performTouchInput { click(Offset(width / 2f, height * 0.7f)) }
        until("the player opened from its card") { open() }
        val clock = "%d:%02d".format(at.toInt() / 60, at.toInt() % 60)
        val seen = mutableSetOf<String>()
        repeat(60) { step(); seen += times() }
        assertTrue("its bar is drawn: $seen", seen.isNotEmpty())
        assertTrue("$clock all the while, never the beginning: $seen", seen.none { it.startsWith("0:0") || it.startsWith("0:1") } && seen.any { clock in it })
        m.picture(); repeat(20) { step() }
        assertTrue("and there it goes on: ${m.place}", abs(m.place!! - at) < 2.0)
        until("the reports sent") { show.server.seen.any { it.path == "/v1/me/progress" } }
        val places = show.server.seen.filter { it.path == "/v1/me/progress" }.map { Regex(""""positionMs":(\d+)""").find(it.body)!!.groupValues[1].toLong() }
        assertTrue("nothing before it was saved: $places", places.all { it >= 195_000 })
    }
}
