package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.Session
import java.util.concurrent.atomic.AtomicInteger

/**
 * File info on an episode handed over without its file. The player page's Next Episode
 * row did that (Bunny Girl Senpai S01E03, 2026-12-02): the box read "? 8-bit 0x0 | ?"
 * and "audio: none | subs: none" for a file that is fine. It must ask the server for the
 * episode and show that, say so when it cannot, and not ask when it has the file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class EpisodeInfoFetchTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val asked = AtomicInteger()
    @Volatile private var status = 200

    private val full = """{"id":"e3","type":"episode","title":"The World Without You","seasonAired":1,"indexAired":3,
        "mediaSources":[{"id":"s3","container":"matroska","size":941433168,"isPrimary":true,"streams":[
        {"index":0,"type":"video","codec":"hevc","profile":"Main 10","bitDepth":10,"width":1920,"height":1080},
        {"index":2,"type":"audio","codec":"opus","language":"jpn"},
        {"index":3,"type":"audio","codec":"eac3","language":"eng"},
        {"index":6,"type":"subtitle","codec":"ass","language":"eng"}]}]}"""

    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val url = "http://127.0.0.1:${socket.localPort}"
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
                        when (path) {
                            "/v1/system/info" -> send("""{"product":"roxy","id":"srv-1"}""")
                            "/v1/items/e3" -> { asked.incrementAndGet(); if (status == 200) send(full) else send("""{"error":"boom"}""", status) }
                            else -> send("{}")
                        }
                    }
                }
            }
        }
    }

    @After fun stop() { socket.close() }

    // Real time, for a real socket: generous, because the first test of a cold run on a busy
    // machine once needed more than the 5 s this was (a timeout there, not a wrong answer).
    private val WAIT_MS = 20_000L

    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun open(ep: Item) {
        runBlocking { app.prefs.saveSession(Session(serverUrl = url, token = "t", profileId = "p1", lastProfileId = "p1")) }
        compose.setContent { EpisodeInfoDialog(ep, app.api) {} }
    }

    private val bare = Item(id = "e3", type = "episode", title = "The World Without You", seasonAired = 1, indexAired = 3)

    @Test fun anEpisodeWithoutItsFileIsAskedForAndShown() {
        open(bare)
        compose.waitUntil(WAIT_MS) { shown("hevc Main 10 10-bit 1920x1080") }
        assertEquals(true, shown("eac3/eng"))
        assertEquals(false, shown("none"))
        assertEquals(1, asked.get())
    }

    @Test fun aFailedAskSaysSoInsteadOfInventingAFile() {
        status = 500
        open(bare)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTag("file-info-failed").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(false, shown("0x0"))
    }

    @Test fun anEpisodeThatHasItsFileIsNotAskedFor() {
        val withFile = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(Item.serializer(), full)
        open(withFile)
        compose.waitUntil(WAIT_MS) { shown("hevc Main 10") }
        compose.waitForIdle()
        assertEquals(0, asked.get())
    }
}
