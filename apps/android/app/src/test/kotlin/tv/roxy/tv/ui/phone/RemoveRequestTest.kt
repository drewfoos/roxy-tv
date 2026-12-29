package tv.roxy.tv.ui.phone

import android.os.Looper
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.tv.TvDiscoverTitle
import java.net.InetSocketAddress
import java.util.Collections

/**
 * A request that failed or was declined could not be removed anywhere: "Withdraw" stood only
 * beside one under way, the admin's list and the TV had nothing. Every one can be now, by who
 * asked or an admin, and is asked about first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class RemoveRequestTest {
    @get:Rule val compose = createComposeRule()

    private val removed = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var server: HttpServer
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var status = "failed"
    @Volatile private var asker = "u1"
    @Volatile private var refuse = false

    private fun HttpExchange.json(body: String, code: Int = 200) {
        val b = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(code, b.size.toLong()); responseBody.use { it.write(b) }; close()
    }
    private fun request() = if (removed.isNotEmpty()) null else """{"id":"r1","type":"movie","tmdbId":7707,"title":"Bunny","status":"$status","error":"no id","userId":"$asker","userName":"Ann"}"""

    @Before fun start() {
        tv.roxy.tv.ui.titlePages.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/v1/system/info") { it.json("""{"product":"roxy"}""") }
        server.createContext("/v1/discover/movie/7707") {
            it.json("""{"tmdbId":7707,"type":"movie","title":"Bunny","requestsEnabled":true${request()?.let { r -> ""","request":$r""" }.orEmpty()}}""")
        }
        server.createContext("/v1/discover/movie/7707/page") { it.sendResponseHeaders(404, -1); it.close() }
        server.createContext("/v1/requests") { it.json("""{"requests":[${request().orEmpty()}]}""") }
        server.createContext("/v1/discover/requests/") {
            if (it.requestMethod == "DELETE" && refuse) it.json("""{"error":"only the requester or an admin can remove it"}""", 409)
            else { if (it.requestMethod == "DELETE") removed += it.requestURI.path.substringAfterLast('/'); it.sendResponseHeaders(204, -1); it.close() }
        }
        server.createContext("/") { it.sendResponseHeaders(404, -1); it.close() }
        server.start()
        sign(admin = false)
    }

    private fun sign(admin: Boolean) = runBlocking {
        app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p", isAdmin = admin))
    }

    @After fun stop() { server.stop(0) }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (runCatching(cond).getOrDefault(false)) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; removed $removed; on screen " + compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().flatMap { texts(it) })
            Thread.sleep(20)
        }
    }
    private fun texts(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } + n.children.flatMap { texts(it) }
    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun page() = compose.setContent { PhoneDiscoverDetail("movie", 7707, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) }

    @Test fun aFailedOneIsRemovedFromItsPage() {
        page()
        waitFor("both ways on") { shown("Request again") && shown("Remove") }
        compose.onNodeWithText("Remove").performClick()
        waitFor("it is asked first") { shown("Remove the request for Bunny?") }
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        waitFor("the question is gone") { !shown("Remove the request for Bunny?") }
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("Remove").performClick()
        waitFor("asked again") { shown("Cancel") }
        compose.onAllNodes(hasText("Remove"))[compose.onAllNodes(hasText("Remove")).fetchSemanticsNodes().size - 1].performClick()
        waitFor("it can be requested as new") { shown("Request") && !shown("Remove") }
        assertEquals(listOf("r1"), removed.toList())
    }

    @Test fun somebodyElsesIsNotOffered() {
        asker = ""
        page()
        waitFor("the page is up") { shown("Request again") }
        assertTrue(!shown("Remove"))
    }

    @Test fun anAdminRemovesAnyFromTheList() {
        sign(admin = true)
        status = "sent"
        refuse = true
        compose.setContent { PhoneRequests(onBack = {}, onOpen = { _, _ -> }) }
        val bin = "Remove request"
        waitFor("the list is up") { compose.onAllNodes(hasContentDescription(bin)).fetchSemanticsNodes().isNotEmpty() }
        fun remove() {
            // (Off while the one before is on its way and the list is read again.)
            waitFor("it can be pressed") { compose.onAllNodes(hasContentDescription(bin) and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(bin).performClick()
            waitFor("what stays is said") { shown("Radarr keeps the title and anything it is downloading. Remove it there to stop it.") }
            compose.onNodeWithText("Remove").performClick()
        }
        remove()
        waitFor("the refusal is said") { compose.onAllNodes(hasText("Only the requester", substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("and the request is still there", shown("Bunny"))
        refuse = false
        remove()
        waitFor("it is gone") { removed.size == 1 && !shown("Bunny") }
    }

    @Test @Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
    fun onTheTvItTakesTwoPresses() {
        compose.setContent { TvDiscoverTitle("movie", 7707, onOpenSeries = {}, onOpenMovie = {}) }
        waitFor("the row is there") { shown("Remove request") }
        compose.onNodeWithText("Remove request").performClick()
        waitFor("it asks") { shown("Press again to remove") && shown("It can be requested again at any time.") }
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("Press again to remove").performClick()
        waitFor("it is gone, and can be requested as new") { shown("Request") && !shown("Remove request") }
        assertEquals(listOf("r1"), removed.toList())
    }
}
