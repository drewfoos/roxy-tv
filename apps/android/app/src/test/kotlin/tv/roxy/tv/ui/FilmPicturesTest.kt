package tv.roxy.tv.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.phone.PhoneMovie
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.TvMovie

/**
 * Every picture on a film's page is asked for at the size it is drawn (the server's step at or
 * above it), and what is fetched ahead of the page is what the page then asks for, address for
 * address: a pixel's difference between the two would fetch each picture twice.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // (a logo's box is its picture's)
@Config(sdk = [35])
class FilmPicturesTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun images(id: String, vararg types: String) = types.joinToString(",", "{", "}") { "\"$it\":\"/v1/items/$id/images/$it?v=1\"" }
    private val film = """{"id":"m1","type":"movie","title":"The Film","overview":"A story.","images":${images("m1", "backdrop", "logo", "poster", "hero")}}"""
    private val likeIt = (1..3).joinToString(",") { """{"id":"r$it","type":"series","title":"Related $it","images":${images("r$it", "poster")}}""" }
    private val server = PictureServer { path -> if (path == "/v1/items/m1/page") """{"item":$film,"partOf":[$likeIt],"similar":[],"extras":[],"details":{"item":$film,"directors":["A Director"]}}""" else null }

    @Before fun signIn() {
        movieSides.clear()
        PictureServer.readPicturesHere(app)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    }
    @After fun stop() { server.close(); movieSides.clear(); runBlocking { app.prefs.clearSession() } }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (true) {
            ShadowLooper.idleMainLooper()
            compose.waitForIdle()
            if (ok()) return
            if (System.currentTimeMillis() > until) throw AssertionError("$what; asked for ${server.pictures.map { it.address }} and ${server.paths}")
            Thread.sleep(10)
        }
    }
    private fun box(which: SemanticsMatcher): Rect = compose.onAllNodes(which, useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.size.width }.boundsInRoot
    private val item get() = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<Item>(film)

    /** Opened as the app opens it: the pictures are on their way when the page asks for them. */
    private fun open(page: @androidx.compose.runtime.Composable () -> Unit) {
        server.slow = 400
        app.items.put(item)
        app.pages.ahead.opening(app.pages.of(item))
        server.waitFor("m1")
        compose.setContent { RoxyTheme { page() } }
        waitFor("the row's posters") { (1..3).all { server.asked("r$it") > 0 } }
        waitFor("the film's own") { server.pictures.count { it.item == "m1" } >= 2 }
        // (What the page would ask for a second time comes after what it waits for.)
        val until = System.currentTimeMillis() + 1_200
        waitFor("a while") { System.currentTimeMillis() > until }
        assertEquals("each picture is fetched once", emptyList<String>(), server.pictures.groupBy { it.address }.filter { it.value.size > 1 }.keys.toList())
        assertEquals("the page is read in one", listOf("/v1/items/m1/page"), server.paths.filter { "/items/" in it })
        for (n in 1..3) assertEquals("a poster", serverWidth(box(hasContentDescription("Related $n")).width.toInt()), server.pictures.single { it.item == "r$n" }.width)
    }

    private fun logo(drawn: Rect) {
        val asked = server.pictures.single { it.item == "m1" && it.type == "logo" }
        assertEquals("the logo's box, both ways: ${asked.address}", serverWidth(drawn.width.toInt()) to drawn.height.toInt(), asked.width to asked.height)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun onTheTv() {
        val ui = app.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager
        org.robolectric.Shadows.shadowOf(ui).setCurrentModeType(android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
        open { TvMovie("m1", "The Film", onOpenSeries = {}, onOpenMovie = {}) }
        val drawn = box(hasTestTag("film-picture"))
        val asked = server.pictures.single { it.item == "m1" && it.type != "logo" }
        assertEquals("the big picture: ${asked.address}", "backdrop" to serverWidth(drawn.width.toInt()), asked.type to asked.width)
        assertTrue("no wider than a quarter over what is drawn", asked.width!! <= drawn.width * 1.25)
        logo(box(hasContentDescription("The Film")))
    }

    @Test @Config(qualifiers = "w412dp-h2400dp-port-xxhdpi")
    fun onThePhone() {
        open { PhoneMovie("m1", "The Film", onBack = {}, onOpenSeries = {}) }
        val drawn = box(hasTestTag("title-banner"))
        val asked = server.pictures.single { it.item == "m1" && it.type != "logo" }
        assertEquals("the banner: ${asked.address}", "hero" to serverWidth(maxOf(drawn.width, drawn.height * 2 / 3).toInt()), asked.type to asked.width)
        logo(box(hasTestTag("title-logo")))
    }
}
