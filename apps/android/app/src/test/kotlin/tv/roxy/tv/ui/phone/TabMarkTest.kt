package tv.roxy.tv.ui.phone

import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session

/**
 * The tab the bottom bar marks, in the phone app as it really is put together ([PhoneRoot]),
 * pressed through its real bar. Drew 2026-12-20 (0.8.20 / 0.8.21): "if I search an artist in
 * the app go to the page then click home then click search home stays highlighted". A tab
 * comes back as it was left (openTab), so Search came back with the artist's page on top,
 * its own page never on top on the way; the mark of a page over the tabs was the last tab
 * seen on top, and that was Home.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class TabMarkTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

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
                        val body = when (path) {
                            "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                            // A server with music: the app stays on the music side.
                            "/v1/music" -> """{"counts":{"tracks":3,"albums":1,"artists":1}}"""
                            "/v1/music/search" -> """{"artists":[{"id":"ar1","name":"Kite Band","trackCount":3}]}"""
                            "/v1/music/artists/ar1" -> """{"artist":{"id":"ar1","name":"Kite Band","trackCount":3}}"""
                            else -> "{}"
                        }
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                        it.getOutputStream().flush()
                    }
                }
            }
        }
    }

    @After fun stop() {
        socket.close()
        // As found: the store is one per process, and other classes read it.
        runBlocking { app.prefs.setSide("video"); app.prefs.setHasMusic(false); app.prefs.clearSession() }
    }

    // Real time, for a real socket.
    private val WAIT_MS = 20_000L

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (true) {
            // The clock is the test's (the app's pages have animations that never end).
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
            if (runCatching(condition).getOrDefault(false)) return
            if (System.currentTimeMillis() > end) fail("waited in vain for: $what (the bar marks ${marked()}, the page is ${page()})")
            Thread.sleep(5)
        }
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** The tabs of the music's bar the bar marks as the one the app is on. */
    private fun marked(): List<String> = Side.Music.tabs.filter { tab ->
        compose.onAllNodesWithTag("music-tab-" + tab.name).fetchSemanticsNodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true }
    }.map { it.name }

    /** Which of the music's pages is in front, once the slide is over. */
    private fun page(): String = when {
        there("music-artist") -> "the artist's"
        there("music-search-box") -> "Search's"
        there("music-home") -> "Home's"
        else -> "(none yet)"
    }

    private fun press(tab: Tab) {
        compose.onNodeWithTag("music-tab-" + tab.name).performClick()
        // Past the fade between tabs and the slide of a page.
        compose.mainClock.advanceTimeBy(600)
    }

    private fun startOnTheMusic() {
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = url, token = "t", profileId = "p1", lastProfileId = "p1"))
            app.prefs.setHasMusic(true)
            app.prefs.setSide("music")
        }
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneRoot(onUnauthorized = {}) }
        until("the music's Home") { marked() == listOf("MusicHome") && page() == "Home's" }
    }

    private fun searchAndOpenTheArtist() {
        press(Tab.MusicSearch)
        until("the music's Search") { marked() == listOf("MusicSearch") && page() == "Search's" }
        compose.onNodeWithTag("music-search-field").performTextInput("Kite")
        // The keyboard's search key: asked at once.
        compose.onNodeWithTag("music-search-field").performImeAction()
        until("the artist found") { compose.onAllNodesWithText("Kite Band").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Kite Band").performClick()
        compose.mainClock.advanceTimeBy(600)
        until("the artist's page") { page() == "the artist's" }
        assertEquals("the artist's page keeps the bar, Search marked under it", listOf("MusicSearch"), marked())
    }

    @Test fun searchPressedAgainAfterHomeIsMarkedWithWhatWasLeftOnIt() {
        startOnTheMusic()
        searchAndOpenTheArtist()

        press(Tab.MusicHome)
        until("Home") { page() == "Home's" }
        assertEquals(listOf("MusicHome"), marked())

        press(Tab.MusicSearch)
        until("what was left on Search") { page() == "the artist's" }
        assertEquals("Search comes back as it was left, and it is Search that is marked", listOf("MusicSearch"), marked())

        // Pressed again on a page over it: Search's own page, the words and what they found kept.
        press(Tab.MusicSearch)
        until("Search's own page") { page() == "Search's" }
        assertEquals(listOf("MusicSearch"), marked())
        assertEquals(AnnotatedString("Kite"), compose.onNodeWithTag("music-search-field").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText))
        until("what was found, kept") { compose.onAllNodesWithText("Kite Band").fetchSemanticsNodes().isNotEmpty() }
    }

    // The same through another tab (Playlists): what was left on Search comes back under Search's mark.
    @Test fun anyTabComesBackMarkedWithWhatWasLeftOnIt() {
        startOnTheMusic()
        searchAndOpenTheArtist()

        press(Tab.MusicPlaylists)
        until("Playlists") { page() != "the artist's" && marked() == listOf("MusicPlaylists") }

        press(Tab.MusicSearch)
        until("what was left on Search") { page() == "the artist's" }
        assertEquals(listOf("MusicSearch"), marked())

        // And Home, pressed from there, is Home, with nothing of Search's over it.
        press(Tab.MusicHome)
        until("Home") { page() == "Home's" }
        assertEquals(listOf("MusicHome"), marked())
    }
}
