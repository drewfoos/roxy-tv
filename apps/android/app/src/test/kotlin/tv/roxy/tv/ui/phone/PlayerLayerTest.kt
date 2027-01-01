package tv.roxy.tv.ui.phone

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.Session
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The player in the phone app as it really is put together ([PhoneRoot]): a video opened
 * from a page covers the app; Back docks it over that page, with the app's bottom bar and
 * pages in use around it; a tap opens it again; its close button ends it.
 *
 * The video itself cannot play here (the player's library is not in these tests), so the
 * stand-in server never answers the question every play starts with, and the player stays
 * as it is while a video loads: its box, with no session in it. Everything asked of the
 * dock is the same either way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class PlayerLayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val over = CountDownLatch(1)

    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val url = "http://127.0.0.1:${socket.localPort}"
    @Suppress("unused")
    private val serving = kotlin.concurrent.thread(isDaemon = true) {
        while (!socket.isClosed) {
            val c = runCatching { socket.accept() }.getOrNull() ?: break
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    c.use {
                        val reader = it.getInputStream().bufferedReader()
                        val path = reader.readLine().orEmpty().split(" ").getOrElse(1) { "" }.substringBefore('?')
                        while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                        fun send(body: String, code: Int = 200) {
                            it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                            it.getOutputStream().flush()
                        }
                        when {
                            path == "/v1/system/info" -> send("""{"product":"roxy","id":"srv-1"}""")
                            // A video the server no longer has. (Said after a while: what the player shows
                            // before it, its picture and "S00", is not the error the test waits for.)
                            path == "/v1/items/gone" -> { Thread.sleep(300); send("""{"error":"No such item."}""", 404) }
                            // What a play asks first: held to the test's end, so the player stays loading.
                            path == "/v1/items/e1" || path == "/v1/items/e2" -> over.await(60, TimeUnit.SECONDS)
                            else -> send("{}")
                        }
                    }
                }
            }
        }
    }

    @After fun stop() { over.countDown(); socket.close() }

    // Real time, for a real socket.
    private val WAIT_MS = 20_000L

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (true) {
            // The clock is the test's (the app's pages have animations that never end).
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
            if (runCatching(condition).getOrDefault(false)) return
            if (System.currentTimeMillis() > end) fail("waited in vain for: $what")
            Thread.sleep(5)
        }
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun box(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private val screen: Rect get() = compose.onRoot().fetchSemanticsNode().boundsInRoot

    private fun start() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = url, token = "t", profileId = "p1", lastProfileId = "p1")) }
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneRoot(onUnauthorized = {}) }
        until("the phone's pages") { app.openPlayerPage != null && compose.onAllNodesWithText("Browse").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun play(id: String) {
        // (As a row of a page hands it over: with its picture, which is what makes it worth showing before the server has answered.)
        compose.runOnUiThread { app.openPlayerPage!!(Item(id = id, type = "episode", title = "Episode $id", seriesId = "show", seriesTitle = "Show", images = mapOf("thumb" to "t-$id")), false, null) }
    }

    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun open() = there("dock-video") && box("dock-video").let { it.left <= 1f && it.width >= screen.width - 1f && it.top < screen.height / 4 }
    private fun docked() = there("dock-card") && box("dock-video").let { it.width < screen.width * 0.5f && it.bottom > screen.height * 0.6f } && !shown("dock-ground")
    private fun shown(tag: String) = runCatching { compose.onNodeWithTag(tag).fetchSemanticsNode().layoutInfo.isPlaced }.getOrDefault(false)

    @Test fun aVideoOpenedFromAPageCoversTheAppAndBackDocksItOverThatPage() {
        start()
        assertFalse("no player until something is played", there("dock-video"))
        play("e1")
        until("the open player") { open() }
        assertTrue("it covers the app, bottom bar and all", shown("dock-ground") && box("dock-ground").height >= screen.height - 1f)
        assertFalse(there("dock-card"))
        assertEquals("open, it turns with the phone", ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)

        back()
        until("the docked player") { docked() }
        assertEquals("docked, the app is upright as it always is", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, compose.activity.requestedOrientation)
        // It rests above the app's bottom bar, a small picture at the right.
        val bar = compose.onAllNodesWithText("Browse").fetchSemanticsNodes().first().boundsInRoot
        val card = box("dock-video")
        assertTrue("above the bar: $card over $bar", card.bottom < bar.top)
        assertEquals("not quite half the screen wide", screen.width * DockLayout.MINI_WIDTH, card.width, 2f)
        assertTrue("at the right: $card", card.right > screen.width * 0.9f)

        // The app is in use under it: another tab opens, and the player is where it was.
        compose.onAllNodesWithText("My Lists").fetchSemanticsNodes() // (the bar is there)
        compose.onRoot().performTouchInput { click(Offset(bar.center.x, bar.center.y)) }
        until("the Browse tab's page") { compose.onAllNodesWithText("Newest").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("still docked", docked())

        // A tap on it opens it again.
        compose.onNodeWithTag("dock-card").performTouchInput { click(Offset(width / 2f, height * 0.7f)) }
        until("the player opened from its card") { open() && !there("dock-card") }
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)

        // Docked once more, its close button ends it.
        back()
        until("docked again") { docked() }
        compose.onNodeWithTag("dock-close").performClick()
        until("the player gone") { !there("dock-video") }
        assertTrue("and the page it was over is the one in front", compose.onAllNodesWithText("Newest").fetchSemanticsNodes().isNotEmpty())
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, compose.activity.requestedOrientation)
    }

    /** An error to read is not a video to keep playing in a corner: it cannot be docked, and Back takes it away. */
    @Test fun withNothingToPlayThePlayerClosesInsteadOfDocking() {
        start()
        play("gone")
        until("the player saying it cannot play") {
            open() && compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("dock-video"))).fetchSemanticsNodes()
                .any { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { ' ' in it.text.trim() } == true }
        }
        compose.onNodeWithTag("dock-video").performTouchInput { swipe(center, center + Offset(0f, height * 6f), durationMillis = 400) }
        until("the drag to have done whatever it does") { compose.mainClock.advanceTimeBy(1_000); true }
        assertTrue("it does not follow a finger down", open() && !there("dock-card"))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
        back()
        until("the player gone") { !there("dock-video") }
        assertEquals("an open player that goes leaves the app upright again", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, compose.activity.requestedOrientation)
    }

    @Test fun anotherVideoPlayedWhileOneIsDockedOpensInItsPlace() {
        start()
        play("e1")
        until("the open player") { open() }
        back()
        until("the docked player") { docked() }
        play("e2")
        until("the new one, open") { open() && !there("dock-card") }
        assertEquals("one player, not two", 1, compose.onAllNodesWithTag("dock-video").fetchSemanticsNodes().size)
        val texts = compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("dock-page"))).fetchSemanticsNodes().mapNotNull { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text } }
        assertTrue("its page is the new one's: $texts", texts.any { "Episode e2" in it })
        assertFalse("and nothing of the one before it: $texts", texts.any { "Episode e1" in it })
    }

    /**
     * A tablet on its side does not turn when it is asked (Android 16). The player went by
     * the window alone: every video was in fullscreen, and Back, which asked for an upright
     * screen, led nowhere. Now it opens with its page beside the picture, and Back docks it.
     */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun onATabletLyingOnItsSideAVideoOpensWithItsPageAndBackDocksIt() {
        start()
        assertEquals("its pages lie as the tablet does", ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
        play("e1")
        until("the open player") { there("dock-video") && box("dock-video").let { it.left <= 1f && it.top < screen.height / 4 } && shown("dock-page") }
        val picture = box("dock-video")
        val page = box("dock-page")
        assertTrue("the picture leaves the page its room: $picture, $page", picture.width < screen.width * 0.75f && page.left >= picture.right - 1f && page.right >= screen.width - 1f)
        back()
        until("the docked player") { there("dock-card") && !shown("dock-ground") }
        assertTrue("a card in the corner, not half the page: ${box("dock-video")}", box("dock-video").width < screen.width * 0.3f)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
        compose.onNodeWithTag("dock-close").performClick()
        until("the player gone") { !there("dock-video") }
        assertEquals("nothing holds the tablet upright", ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
    }

    /** Half a phone's screen, beside another app, counts as lying on its side and does not turn either: Back led nowhere there too. */
    @Test @Config(qualifiers = "w384dp-h364dp-land-xxhdpi") fun inHalfAScreenAVideoOpensWithItsPageAndBackDocksIt() {
        org.robolectric.Shadows.shadowOf(compose.activity).setInMultiWindowMode(true)
        start()
        play("e1")
        until("the open player") { there("dock-video") && box("dock-video").let { it.left <= 1f && it.width >= screen.width - 1f } && shown("dock-page") && box("dock-page").top >= box("dock-video").bottom - 1f }
        back()
        until("the docked player") { there("dock-card") && !shown("dock-ground") }
    }
}
