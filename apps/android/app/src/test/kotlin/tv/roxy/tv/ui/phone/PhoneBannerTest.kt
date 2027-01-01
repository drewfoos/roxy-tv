package tv.roxy.tv.ui.phone

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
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
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File
import java.util.Collections

/**
 * Drew 2026-12-21: "on the phone all banners should be vertical while the others
 * shouldn't be". Every full-width title banner of the phone (a series' page, a film's,
 * Discover's title page, Home's carousel) takes the title's vertical banner ("hero", a
 * poster with no words on it) when it has one, else the backdrop cropped tall (the title
 * pages took the backdrop always, Home the poster with its words), each asked for at the
 * width it is drawn. One rule, [PhoneBanner]; the TV keeps the backdrop (`TvBannersTest`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class PhoneBannerTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private data class Asked(val path: String, val width: Int?)
    private val asked: MutableList<Asked> = Collections.synchronizedList(mutableListOf())
    private fun images(id: String, vararg types: String) = types.associateWith { "/v1/items/$id/images/$it?v=1" }
    private fun imagesJson(id: String, vararg types: String) = types.joinToString(",", "{", "}") { """"$it":"/v1/items/$id/images/$it?v=1"""" }
    private val picture = java.io.ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(2, 3, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()
    private var home = "{}"
    private var showS1 = "{}"
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            if (path.endsWith("/candidates")) {
                asked += Asked(path, null)
                val list = """{"candidates":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, list.size.toLong())
                ex.responseBody.use { it.write(list) }
                return@createContext
            }
            if (path.contains("/images/") || path.startsWith("/tmdb/")) {
                asked += Asked(path, Regex("""(?:^|&)w=(\d+)""").find(ex.requestURI.query ?: "")?.groupValues?.get(1)?.toInt())
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val base = "http://127.0.0.1:${address.port}"
            val titles = mapOf(
                "5" to """{"tmdbId":5,"type":"movie","title":"Found Film","poster":"$base/tmdb/p.jpg","backdrop":"$base/tmdb/b.jpg","hero":"/v1/discover/movie/5/images/hero?v=abc"}""",
                "6" to """{"tmdbId":6,"type":"movie","title":"Wordy Film","poster":"$base/tmdb/p6.jpg","backdrop":"$base/tmdb/b6.jpg"}""",
            )
            val title = Regex("/v1/discover/movie/(\\d)/page").matchEntire(path)?.let { titles[it.groupValues[1]] }
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/home" -> home
                "/v1/items/s1" -> showS1
                else -> if (title != null) """{"title":$title,"films":null,"details":null}""" else "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }

    @After fun stop() {
        server.stop(0)
        runBlocking { app.prefs.clearSession() }
    }

    private fun waitFor(what: String, ok: (List<Asked>) -> Boolean) {
        try {
            compose.waitUntil(15_000) { ok(synchronized(asked) { asked.toList() }) }
        } catch (e: Throwable) {
            throw AssertionError("$what; pictures asked for: ${synchronized(asked) { asked.toList() }}", e)
        }
    }

    /** The banner as drawn: the size of the picture's node (its title is its description). */
    private fun box(description: String) =
        compose.onAllNodes(hasContentDescription(description), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.size.width }.size

    private fun titlePage(item: Item) = compose.setContent {
        RoxyTheme {
            val list = rememberLazyListState()
            LazyColumn(state = list) { item { TitleBanner(item, app.api, list) } }
        }
    }

    @Test fun aTitlePagesBannerIsItsVerticalBanner() {
        val show = Item(id = "s1", type = "series", title = "Show", images = images("s1", "poster", "backdrop", "hero", "logo"))
        titlePage(show)
        waitFor("the banner") { it.any { a -> a.path.startsWith("/v1/items/s1/images/") } }
        val b = box("Show")
        val kinds = synchronized(asked) { asked.map { it.path.substringAfterLast('/') to it.width } }
        assertEquals("a title with a vertical banner shows it, at the width it is drawn ($b)", listOf("hero" to serverWidth(maxOf(b.width, b.height * 2 / 3))), kinds)
    }

    /** Across a tablet the vertical banner was a strip of its middle, without the heads. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun acrossATabletItIsTheWideOne() {
        titlePage(Item(id = "s1", type = "series", title = "Show", images = images("s1", "poster", "backdrop", "hero", "logo")))
        waitFor("the banner") { it.any { a -> a.path.startsWith("/v1/items/s1/images/") } }
        compose.waitForIdle()
        assertEquals(listOf("backdrop"), synchronized(asked) { asked.map { it.path.substringAfterLast('/') } })
    }

    @Test fun everyPhonesBannersStandUpright() {
        for ((width, screen) in listOf(320 to 693, 344 to 882, 360 to 640, 384 to 832, 411 to 923, 448 to 997)) {
            assertEquals("a title's at $width dp", false, PhoneBanner.wide(width, bannerHeight(screen.dp).value.toInt()))
            assertEquals("Home's at $width dp", false, PhoneBanner.wide(width, heroHeight(screen.dp).value.toInt()))
        }
        assertEquals(true, PhoneBanner.wide(707, 520))
        val both = Item(id = "s1", type = "series", title = "Show", images = images("s1", "poster", "backdrop", "hero"))
        assertEquals("hero" to "backdrop", PhoneBanner.kindOf(both) to PhoneBanner.kindOf(both, wide = true))
        val tallOnly = Item(id = "s1", type = "series", title = "Show", images = images("s1", "poster", "hero"))
        assertEquals("one without a wide picture keeps what it has", "hero", PhoneBanner.kindOf(tallOnly, wide = true))
    }

    @Test fun aFilmWithNoVerticalBannerKeepsItsBackdropAtTheWidthItIsDrawn() {
        val film = Item(id = "m1", type = "movie", title = "Film", images = images("m1", "poster", "backdrop"))
        titlePage(film)
        waitFor("the banner") { it.any { a -> a.path.startsWith("/v1/items/m1/images/") } }
        val b = box("Film")
        val kinds = synchronized(asked) { asked.map { it.path.substringAfterLast('/') to it.width } }
        // Cropped tall: a 16:9 picture filling the box is its height's 16:9 wide.
        assertEquals(listOf("backdrop" to serverWidth(maxOf(b.width, (b.height * 16 + 8) / 9))), kinds)
    }

    @Test fun discoversTitlePageTakesTheVerticalBannerTheServerKeeps() {
        compose.setContent { RoxyTheme { PhoneDiscoverDetail(type = "movie", tmdbId = 5, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) } }
        waitFor("the banner") { it.any { a -> a.path.contains("/hero") || a.path.startsWith("/tmdb/b") } }
        compose.waitForIdle()
        val requests = synchronized(asked) { asked.toList() }
        val b = box("Found Film")
        assertTrue("Discover's banner took TMDB's backdrop where the title has a vertical banner: $requests", requests.none { it.path == "/tmdb/b.jpg" })
        assertEquals(
            "its vertical banner, the server's copy, at the width it is drawn ($b): $requests",
            listOf(serverWidth(maxOf(b.width, b.height * 2 / 3))), requests.filter { it.path == "/v1/discover/movie/5/images/hero" }.map { it.width },
        )
    }

    @Test fun discoversTitlePageWithNoVerticalBannerKeepsTheBackdrop() {
        compose.setContent { RoxyTheme { PhoneDiscoverDetail(type = "movie", tmdbId = 6, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) } }
        waitFor("the backdrop") { it.any { a -> a.path == "/tmdb/b6.jpg" } }
        assertTrue(synchronized(asked) { asked.none { it.path == "/tmdb/p6.jpg" } })
    }

    /** Home's carousel: the slide of a show with no vertical banner is its backdrop (it was the poster, words and all). */
    @Test fun homesCarouselGoesByTheSameRule() {
        val ep = """{"id":"e1","type":"episode","title":"One","seriesId":"s1","seriesTitle":"Slide Show","indexAired":1,"seasonAired":1,"images":${imagesJson("e1", "thumb")}}"""
        showS1 = """{"id":"s1","type":"series","title":"Slide Show","images":${imagesJson("s1", "poster", "backdrop", "logo")}}"""
        home = """{"rows":[{"key":"continue","title":"Continue Watching","items":[$ep]}]}"""
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme { PhoneHome(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, onDownloads = {}, onOpenDownloadedTitle = {}, onUnauthorized = {}, bottomInset = 0.dp) }
        }
        // Home's view model works on the main thread, which Robolectric runs only when the
        // test goes idle; the carousel turns by itself, so the clock is held and stepped.
        val until = System.currentTimeMillis() + 20_000
        while (synchronized(asked) { asked.none { it.path.startsWith("/v1/items/s1/images/") && !it.path.endsWith("/logo") } }) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            if (System.currentTimeMillis() > until) throw AssertionError("pictures asked for: ${synchronized(asked) { asked.toList() }}")
            Thread.sleep(100)
        }
        val slide = synchronized(asked) { asked.filter { it.path.startsWith("/v1/items/s1/images/") && !it.path.endsWith("/logo") }.map { it.path.substringAfterLast('/') }.toSet() }
        assertEquals("the slide of a show with no vertical banner", setOf("backdrop"), slide)
    }

    /** The title page's menu (admins) picks the vertical banner as it picks the other three pictures ("Change Home banner" before). */
    @Test fun theTitleMenuChangesTheVerticalBanner() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1", isAdmin = true)) }
        val show = Item(id = "s1", type = "series", title = "Show", images = images("s1", "poster", "backdrop", "hero"))
        compose.setContent {
            RoxyTheme {
                TitlePageScaffold(show, app.api, rememberLazyListState(), onBack = {}, playLabel = "Play", onPlay = {}, onSaved = {}, onMarkWatched = {}) { }
            }
        }
        compose.onNode(hasContentDescription("More")).performClick()
        // The four, in the menu (the picker itself is a dialog: a dialog's content is not
        // drawn again under Robolectric, so what it is opened for is read from the list).
        for ((words, _) in ArtChoices) compose.onNodeWithText(words).assertExists()
        assertEquals("hero", ArtChoices.toMap()["Change vertical banner"])
        assertEquals(listOf("backdrop", "poster", "logo", "hero"), ArtChoices.map { it.second })
    }

    /**
     * Every banner of the phone asks [PhoneBanner] which picture it takes: no page chooses
     * for itself. A new full-width banner draws through [TitleBannerArt] or names
     * [PhoneBanner] itself, and goes in this list.
     */
    @Test fun everyPhoneBannerGoesByTheOneRule() {
        val phone = File("src/main/kotlin/tv/roxy/tv/ui/phone")
        fun body(file: String, start: String): String {
            val text = File(phone, file).readText()
            val at = text.indexOf(start).also { assertTrue("$start is not in $file", it >= 0) }
            val next = text.indexOf("\n@Composable", at + start.length).let { if (it < 0) text.length else it }
            return text.substring(at, next)
        }
        val sites = mapOf(
            "a series' and a film's page" to body("PhoneSeries.kt", "fun TitleBanner("),
            "Home's carousel" to body("PhoneHome.kt", "private fun HeroSlide("),
        )
        for ((name, code) in sites) {
            assertTrue("$name does not go by PhoneBanner", "PhoneBanner." in code)
            assertTrue("$name chooses a picture kind itself", Regex(""""(backdrop|poster|hero)"""").find(code.replace("\"thumb\"", "")) == null)
        }
        // Every TitleBannerArt of the phone, and every WideTitleHero that picks for itself (a tablet's), is handed
        // PhoneBanner's choice: on the line, or as the "picture" its page chose for the two of them.
        phone.walk().filter { it.extension == "kt" }.forEach { f ->
            val lines = f.readLines()
            val named = lines.any { it.trimStart().startsWith("val picture = ") && "PhoneBanner.of" in it }
            lines.filter { ("TitleBannerArt(" in it || "WideTitleHero(" in it && "pick = " in it) && "fun TitleBannerArt(" !in it && !it.trimStart().startsWith("*") && !it.trimStart().startsWith("//") }.forEach { line ->
                assertTrue("${f.name}: a banner that does not go by PhoneBanner: ${line.trim()}", if ("pick = picture" in line) named else "PhoneBanner.of" in line)
            }
        }
        // The film's page draws the same banner as the series' page.
        assertTrue("PhoneMovie.kt draws its own banner", "TitleBanner(movie" in File(phone, "PhoneMovie.kt").readText())
    }
}
