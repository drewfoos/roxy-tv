package tv.roxy.tv.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.serverWidth
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.detail.seriesPages
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.PhoneDiscoverDetail
import tv.roxy.tv.ui.phone.PhoneSeries
import tv.roxy.tv.ui.phone.music.MusicAlbumPage
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.TvDiscoverTitle
import tv.roxy.tv.ui.tv.TvMusicSongs
import tv.roxy.tv.ui.tv.TvSeries
import tv.roxy.tv.ui.tv.TvMusicHands

/**
 * The pages of a series, of a title on Discover and of an album: what is fetched at the press
 * is what the page then draws, address for address and at its drawn size, so every picture
 * comes once; and the page itself is read in one answer. (A film's: [FilmPicturesTest].)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // (a logo's box is its picture's)
@Config(sdk = [35])
class PagePicturesTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private fun images(id: String, vararg types: String) = types.joinToString(",", "{", "}") { "\"$it\":\"/v1/items/$id/images/$it?v=1\"" }
    private val show = """{"id":"s1","type":"series","title":"The Show","overview":"A story.","images":${images("s1", "backdrop", "logo", "poster", "hero")}}"""
    private val episodes = (1..3).joinToString(",") { """{"id":"e$it","type":"episode","title":"Part $it","parentId":"y1","seasonAired":1,"indexAired":$it,"images":${images("e$it", "thumb")}}""" }
    private val address get() = "/v1/items/d7/images"
    private val server: PictureServer = PictureServer { path ->
        when (path) {
            "/v1/items/s1/page" -> """{"item":$show,"seasons":[{"id":"y1","type":"season","title":"Season 1","indexAired":1}],"sections":[],"counts":{"y1":3},"next":null,
                "episodes":{"parent":"y1","recursive":false,"items":[$episodes],"total":3},"related":[],"partOf":[],"extras":[],"similar":[],"details":{"item":$show}}"""
            "/v1/discover/tv/7/page" -> """{"title":{"tmdbId":7,"type":"tv","title":"The Title","backdrop":"${here()}$address/backdrop?v=1","logo":"${here()}$address/logo?v=1","hero":"$address/hero?v=1"},"films":null,"details":null}"""
            "/v1/music/albums/al1" -> """{"album":{"id":"al1","title":"The Album","artist":"Someone","art":"cover1"},"tracks":[{"id":"t1","title":"A song"}]}"""
            else -> null
        }
    }
    private fun here() = server.url

    @Before fun signIn() {
        forget()
        PictureServer.readPicturesHere(app)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    }
    @After fun stop() { server.close(); forget(); runBlocking { app.prefs.clearSession() } }
    private fun forget() { movieSides.clear(); seriesPages.clear(); titlePages.clear(); albumPages.clear() }

    private fun settle() { ShadowLooper.idleMainLooper(); compose.waitForIdle(); Thread.sleep(10) }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (true) { settle(); if (ok()) return; if (System.currentTimeMillis() > until) throw AssertionError("$what; asked for ${server.pictures.map { it.address }} and ${server.paths}") }
    }
    private fun box(which: SemanticsMatcher): Rect = compose.onAllNodes(which, useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.size.width }.boundsInRoot

    private fun aTv() = Shadows.shadowOf(app.getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)

    /** Opened as the app opens it: the pictures are on their way when the page asks for them. [reads]: all that is asked for besides pictures. */
    private fun open(page: PageRef<*>?, reads: List<String>, vararg pictures: Pair<String, String>, draw: @Composable () -> Unit) {
        server.slow = 400
        app.pages.ahead.opening(page)
        server.waitFor(pictures.first().first)
        compose.setContent { RoxyTheme { draw() } }
        waitFor("its pictures") { pictures.all { (of, type) -> server.pictures.any { it.item == of && it.type == type } } }
        // (What the page would ask for a second time comes after what it waits for.)
        val until = System.currentTimeMillis() + 1_200
        while (System.currentTimeMillis() < until) settle()
        assertEquals("each picture is fetched once", pictures.map { it.first + "/" + it.second }.sorted(), server.pictures.map { it.item + "/" + it.type }.sorted())
        assertEquals("the page is read in one", reads, server.paths.filter { "/items/" in it || "/discover/" in it || "/albums/" in it })
    }
    private fun picture(of: String, type: String) = server.pictures.single { it.item == of && it.type == type }

    private val item get() = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<Item>(show)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun aSeriesOnTheTv() {
        aTv()
        app.items.put(item)
        open(app.pages.of(item), listOf("/v1/items/s1/page"), "s1" to "backdrop", "s1" to "logo", "e1" to "thumb", "e2" to "thumb", "e3" to "thumb") { TvSeries("s1", "The Show", onOpenSeries = {}, onOpenMovie = {}) }
        assertEquals("across the screen", 1920, picture("s1", "backdrop").width)
        val still = compose.onAllNodes(hasContentDescription("E1", substring = true), useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.size.width }
        assertEquals("a still as wide as it is drawn", serverWidth(still), picture("e1", "thumb").width)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun aSeriesOnThePhone() {
        app.items.put(item)
        open(app.pages.of(item), listOf("/v1/items/s1/page"), "s1" to "hero", "s1" to "logo", "e1" to "thumb", "e2" to "thumb", "e3" to "thumb") { PhoneSeries("s1", "The Show", onBack = {}, onOpenMovie = {}, onOpenSeries = {}) }
        val drawn = box(hasTestTag("title-banner"))
        assertEquals("the banner", serverWidth(maxOf(drawn.width, drawn.height * 2 / 3).toInt()), picture("s1", "hero").width)
        val logo = box(hasTestTag("title-logo"))
        assertEquals("the logo's box, both ways", serverWidth(logo.width.toInt()) to logo.height.toInt(), picture("s1", "logo").let { it.width to it.height })
    }

    /** On a wide page the picture is the wide one, at the width it stands there, and the logo's box is another. */
    private fun aSeriesOnAWidePage() {
        app.items.put(item)
        open(app.pages.of(item), listOf("/v1/items/s1/page"), "s1" to "backdrop", "s1" to "logo", "e1" to "thumb", "e2" to "thumb", "e3" to "thumb") { PhoneSeries("s1", "The Show", onBack = {}, onOpenMovie = {}, onOpenSeries = {}) }
        val drawn = box(hasTestTag("title-banner"))
        assertEquals("the picture", serverWidth(maxOf(drawn.width, drawn.height * 16 / 9).toInt()), picture("s1", "backdrop").width)
        val logo = box(hasTestTag("title-logo"))
        assertEquals("the logo's box, both ways", serverWidth(logo.width.toInt()) to logo.height.toInt(), picture("s1", "logo").let { it.width to it.height })
    }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun aSeriesOnATablet() = aSeriesOnAWidePage()
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi") fun aSeriesOnATabletHeldUpright() = aSeriesOnAWidePage()

    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun aTitleOnATablet() {
        open(app.pages.title("tv", 7), listOf("/v1/discover/tv/7/page"), "d7" to "backdrop", "d7" to "logo") { PhoneDiscoverDetail("tv", 7, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun aTitleOnTheTv() {
        aTv()
        open(app.pages.title("tv", 7), listOf("/v1/discover/tv/7/page"), "d7" to "backdrop", "d7" to "logo") { TvDiscoverTitle("tv", 7, onOpenSeries = {}, onOpenMovie = {}) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun aTitleOnThePhone() {
        open(app.pages.title("tv", 7), listOf("/v1/discover/tv/7/page"), "d7" to "hero", "d7" to "logo") { PhoneDiscoverDetail("tv", 7, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) }
        val drawn = box(hasTestTag("title-banner"))
        assertEquals("the banner", serverWidth(maxOf(drawn.width, drawn.height * 2 / 3).toInt()), picture("d7", "hero").width)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun anAlbumOnTheTv() {
        aTv()
        open(app.pages.at(Route.MusicAlbum("al1")), listOf("/v1/music/albums/al1"), "cover1" to "cover") { TvMusicSongs(Route.MusicAlbum("al1"), NowPlaying(), TvMusicHands(PlayerHands(), menus = null, sheet = SheetHost(), hearts = null)) }
        assertEquals("the cover", serverWidth(box(hasContentDescription("The Album")).width.toInt()), picture("cover1", "cover").width)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun anAlbumOnThePhone() {
        open(app.pages.at(Route.MusicAlbum("al1")), listOf("/v1/music/albums/al1"), "cover1" to "cover") { MusicAlbumPage("al1", bottomInset = androidx.compose.ui.unit.Dp(0f), onBack = {}, onOpenArtist = { _, _ -> }) }
        assertEquals("the banner", serverWidth(box(hasTestTag("page-banner")).width.toInt()), picture("cover1", "cover").width)
    }

    /** There the cover stands whole beside the words, and is asked for at that size. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun anAlbumOnATablet() {
        open(app.pages.at(Route.MusicAlbum("al1")), listOf("/v1/music/albums/al1"), "cover1" to "cover") { MusicAlbumPage("al1", bottomInset = androidx.compose.ui.unit.Dp(0f), onBack = {}, onOpenArtist = { _, _ -> }) }
        assertEquals("the cover", serverWidth(box(hasContentDescription("The Album")).width.toInt()), picture("cover1", "cover").width)
    }
}
