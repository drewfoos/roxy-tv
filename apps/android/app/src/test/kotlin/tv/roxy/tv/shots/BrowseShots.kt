package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.PhoneBrowse
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The shows' Browse tab drawn without a phone, over a stand-in library: to look at it
 * before and after a change of its look. ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest
 * --tests '*BrowseShots*' (pictures in app/build/shots/).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowseShots {
    @get:Rule val compose = createComposeRule()
    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    /**
     * Real posters for a drawing that looks as the phone will: a local folder named in
     * ROXY_SHOT_POSTERS holding n.jpg and items.json ([{title, type, year}], in that order).
     * Nothing of it is in the repo.
     */
    private val posters = System.getenv("ROXY_SHOT_POSTERS")?.let(::File)?.takeIf { File(it, "items.json").isFile }
    private val realItems: String? = posters?.let { dir ->
        val list = org.json.JSONArray(File(dir, "items.json").readText())
        (0 until list.length()).joinToString(",") { i ->
            val o = list.getJSONObject(i)
            val year = if (o.isNull("year")) "null" else o.getInt("year").toString()
            """{"id":"r$i","type":"${o.getString("type")}","title":${org.json.JSONObject.quote(o.getString("title"))},"year":$year,"genres":["Drama"],"images":{"poster":"/img/$i.jpg"}}"""
        }
    }
    private val items = realItems ?: listOf(
        Triple("Bocchi the Rock!", "series", "Comedy\",\"Music"), Triple("Frieren", "series", "Adventure\",\"Fantasy"), Triple("Spirited Away", "movie", "Fantasy"),
        Triple("Vinland Saga", "series", "Action\",\"Drama"), Triple("Your Name", "movie", "Drama\",\"Romance"), Triple("KonoSuba", "series", "Comedy\",\"Fantasy"),
        Triple("Mob Psycho 100", "series", "Action\",\"Comedy"), Triple("Perfect Blue", "movie", "Thriller"), Triple("Toradora!", "series", "Romance\",\"Comedy"),
    ).mapIndexed { i, (t, type, g) -> """{"id":"i$i","type":"$type","title":"$t","year":${2001 + i},"genres":["$g"]}""" }.joinToString(",")
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            if (posters != null && path.startsWith("/img/")) {
                val picture = File(posters, path.removePrefix("/img/")).readBytes()
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items" -> """{"items":[$items],"total":9}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @After fun stop() = server.stop(0)

    @Test fun phoneBrowse() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent {
            RoxyTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) }
                    // The shows' chips elsewhere (Discover, Requests, settings): chosen, not chosen, with an arrow.
                    androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.padding(16.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        tv.roxy.tv.ui.phone.Chip("All · 12", selected = true) {}
                        tv.roxy.tv.ui.phone.Chip("Waiting · 3", selected = false) {}
                        tv.roxy.tv.ui.phone.Chip("Popular", selected = false, trailing = androidx.compose.material.icons.Icons.Filled.ArrowDropDown) {}
                    }
                }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("browse-chips")).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodesWithText(if (realItems != null) "Drama" else "Bocchi the Rock!", substring = true).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText(if (realItems != null) "·" else "Bocchi the Rock!", substring = true).fetchSemanticsNodes().isNotEmpty() }
        // (Real posters are fetched and decoded on threads of their own: given time.)
        if (realItems != null) repeat(30) { Thread.sleep(100); compose.waitForIdle() }
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, (System.getenv("SHOT_NAME") ?: "phone-browse") + ".png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // The filter of the genres, opened.
        if (compose.onAllNodes(androidx.compose.ui.test.hasTestTag("browse-filter")).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(androidx.compose.ui.test.hasTestTag("browse-filter")).performClick()
            compose.waitForIdle()
            val open = compose.onRoot().captureToImage().asAndroidBitmap()
            File(dir, (System.getenv("SHOT_NAME") ?: "phone-browse") + "-genres.png").outputStream().use { open.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        runBlocking { app.prefs.clearSession() }
    }

    /** A card's menu on the shows' side: the music's sheet, risen from the screen's foot over Browse. */
    @Test fun phoneCardMenu() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        val sheet = tv.roxy.tv.ui.phone.music.SheetHost()
        compose.setContent {
            RoxyTheme {
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalSheet provides sheet) {
                    androidx.compose.foundation.layout.Box {
                        PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp)
                        tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(sheet) }
                    }
                }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithText(if (realItems != null) "·" else "Bocchi the Rock!", substring = true).fetchSemanticsNodes().isNotEmpty() }
        // With real posters, the third title of the set and its own poster; else a stand-in.
        val pick = posters?.let { org.json.JSONArray(File(it, "items.json").readText()).getJSONObject(2) }
        val film = tv.roxy.tv.api.Item(
            id = "i2", type = pick?.getString("type") ?: "movie", title = pick?.getString("title") ?: "Spirited Away",
            year = pick?.let { if (it.isNull("year")) null else it.getInt("year") } ?: 2001, images = mapOf("poster" to "/img/2.jpg"),
        )
        val none = tv.roxy.tv.ui.phone.CardActions({}, {}, {}, {}, {}, {}, {}, {})
        sheet.show(tv.roxy.tv.ui.phone.cardMenuAsk(film, if (realItems != null) "http://127.0.0.1:${server.address.port}/img/2.jpg" else null, null, 0, false, none))
        if (realItems != null) repeat(30) { Thread.sleep(100); compose.waitForIdle() }
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "phone-card-menu.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        runBlocking { app.prefs.clearSession() }
    }

}
