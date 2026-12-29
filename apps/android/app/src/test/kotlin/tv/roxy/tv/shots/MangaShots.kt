package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.annotation.DelicateCoilApi
import coil3.imageDecoderEnabled
import coil3.request.crossfade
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
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.ui.phone.manga.MangaHomePage
import tv.roxy.tv.ui.phone.manga.MangaReaderPage
import tv.roxy.tv.ui.phone.manga.MangaSeriesView
import tv.roxy.tv.ui.phone.manga.MangaServer
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The manga side drawn without a phone (pictures in app/build/shots/):
 * ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*MangaShots*'
 *
 * With a server's own answers in the folder named in ROXY_SHOT_MANGA (home.json, shelf.json,
 * series/<id>.json, volumes/<id>.json, pages/<id>/<n>, art/<hash>, backs/<name>) it is drawn
 * with real covers and pages; without it, with a small library of plain ones. Nothing of
 * such a folder is in the repo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MangaShots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val real = System.getenv("ROXY_SHOT_MANGA")?.let(::File)?.takeIf { File(it, "home.json").isFile }
    /** Its own small library after all: what the folder has no case of. */
    private var plain = false
    private var empty = false
    private val server = MangaServer { a ->
        if (empty && a.path == "/v1/manga") return@MangaServer "{}"
        val dir = real?.takeIf { !plain } ?: return@MangaServer null
        val p = a.path.removePrefix("/v1/manga").trim('/')
        val file = when {
            a.method != "GET" -> return@MangaServer "{}"
            p.isEmpty() -> "home.json"
            p == "shelf" -> "shelf.json"
            p.startsWith("series/") || p.startsWith("volumes/") && "/pages/" !in p -> "$p.json"
            "/pages/" in p -> "pages/" + p.removePrefix("volumes/").replace("/pages/", "/")
            else -> p
        }
        var f = File(dir, file)
        // (Only some of a volume's pages are in the folder: another one stands in for the rest.)
        if ("/pages/" in p && !f.isFile) f = File(f.parentFile, "" + (f.name.toInt() % 6))
        if (!f.isFile) 404 else if (file.endsWith(".json")) f.readText() else f.readBytes()
    }

    @After fun stop() {
        server.close()
        runBlocking { app.prefs.setMangaLook(MangaLook()); app.prefs.clearSession() }
    }

    @OptIn(DelicateCoilApi::class)
    private fun show(look: MangaLook = MangaLook(), font: Float = 1f, page: @Composable () -> Unit) {
        // (Without the fade: it goes by a clock that a drawing does not wait for.)
        coil3.SingletonImageLoader.setUnsafe(app.newImageLoader(app).newBuilder().imageDecoderEnabled(false).crossfade(false).build())
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")); app.prefs.setMangaLook(look) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { Box(Modifier.fillMaxSize().background(RoxyColors.background)) { page() } } }
        }
        settle()
    }

    /** (Pictures are fetched and opened on threads of their own.) */
    private fun settle(ms: Int = 2500, clock: Long = 5) {
        repeat(ms / 25) { Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeBy(clock * 3) }
    }
    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        File(dir, "manga-$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun up(tag: String, by: Float) { compose.onNodeWithTag(tag).performTouchInput { swipeUp(height * 0.8f, height * (0.8f - by), 400) }; settle(1500, 10) }

    private fun openHome(look: MangaLook = MangaLook(), font: Float = 1f) = show(look, font) { MangaHomePage(80.dp, null, {}, {}, {}) }

    @Test fun home() {
        openHome(); shot("home")
        up("manga-list", 0.6f); shot("home-shelf")
        val id = compose.onAllNodesWithTag("manga-board").fetchSemanticsNodes()
        assumeTrue(id.isNotEmpty())
        compose.onAllNodesWithTag("manga-board")[0].performTouchInput { click(Offset(width * 0.3f, height * 0.5f)) }
        settle(1200, 10); shot("home-book-out")
    }
    @Test fun homeCovers() { openHome(MangaLook(shelf = false)); up("manga-list", 0.6f); shot("home-covers") }
    @Test fun homeEmpty() { empty = true; openHome(); shot("home-empty") }
    @Test fun homeLargeText() { openHome(font = 1.6f); shot("home-large"); up("manga-list", 0.6f); shot("home-large-shelf") }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun homeSideways() { openHome(); shot("home-side"); up("manga-list", 0.6f); shot("home-side-shelf") }

    private val frieren = if (real != null) "31b4659d30dfb1c5c062be1c" else "s1"
    private fun openSeries(id: String, look: MangaLook = MangaLook(), font: Float = 1f) = show(look, font) { MangaSeriesView(id, "A series", {}, {}, {}, {}) }
    @Test fun series() { openSeries(frieren); shot("series"); up("manga-series-list", 0.6f); shot("series-down") }
    @Test fun seriesCovers() { openSeries(if (real != null) "aec6da801b0e9e4a5db22f65" else "s1", MangaLook(shelf = false)); shot("series-covers"); up("manga-series-list", 0.6f); shot("series-covers-down") }
    @Test fun seriesPlain() { openSeries(if (real != null) "d7eeb5f395c7b7e9b2ba6f68" else "s1"); shot("series-one") }
    @Test fun seriesLargeText() { openSeries(frieren, font = 1.6f); shot("series-large"); up("manga-series-list", 0.6f); shot("series-large-down") }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun seriesSideways() { openSeries(frieren); shot("series-side") }

    private fun open(id: String, plain: String, look: MangaLook = MangaLook(), font: Float = 1f) = show(look, font) { MangaReaderPage(if (real != null) id else plain, {}, {}) }
    private val book = "683492d212a3f1b16801fe5e"
    private fun zone(at: Float) { compose.onNodeWithTag("manga-reader").performTouchInput { click(Offset(width * at, height * 0.5f)) }; settle(1200, 10) }
    private fun controls() { if (!has("manga-controls")) zone(0.5f) }

    @Test fun reader() {
        open(book, "v1"); shot("reader-open")
        zone(0.05f); shot("reader-page")
        controls(); shot("reader-controls")
        compose.onNodeWithTag("manga-slider").performTouchInput { down(Offset(width * 0.86f, height / 2f)); moveTo(Offset(width * 0.87f, height / 2f)) }
        settle(1500, 10); shot("reader-slider")
        compose.onNodeWithTag("manga-slider").performTouchInput { up() }; settle()
        compose.onNodeWithTag("manga-open-chapters").performClick(); settle(1500, 10); shot("reader-chapters")
    }
    @Test fun readerSettings() { open(book, "v1"); compose.onNodeWithTag("manga-open-settings").performClick(); settle(1500, 10); shot("reader-settings") }
    @Test fun readerLargeText() {
        open(book, "v1", font = 1.6f); shot("reader-large")
        compose.onNodeWithTag("manga-open-settings").performClick(); settle(1500, 10); shot("reader-large-settings")
    }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun readerSideways() {
        open(book, "v1"); zone(0.05f); zone(0.05f); shot("reader-two")
        controls(); shot("reader-two-controls")
        compose.onNodeWithTag("manga-open-settings").performClick(); settle(1500, 10); shot("reader-two-settings")
    }
    @Test fun readerZoomed() {
        open(book, "v1"); zone(0.05f)
        compose.onNodeWithTag("manga-reader").performTouchInput { val p = Offset(width * 0.5f, height * 0.4f); click(p); advanceEventTime(80); click(p) }
        settle(1500, 10); shot("reader-zoomed")
    }
    @Test fun readerStrip() { open("78ba2b76b8347ff15fda5012", "vStrip"); up("manga-strip", 0.7f); shot("reader-strip") }
    @Test fun readerWide() { open("118af9c11d241d4a9b37f8dc", "v1", MangaLook(back = "white")); zone(0.05f); zone(0.05f); shot("reader-wide") }
    @Test fun end() { ends("v1"); shot("reader-end") }
    @Test fun endOfAll() { plain = true; ends("v3"); shot("reader-end-last") }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun endSideways() { ends("v1"); shot("reader-end-side") }
    @Test fun endLargeText() { ends("v1", 1.6f); shot("reader-end-large") }
    private fun ends(id: String, font: Float = 1f) {
        show(font = font) { MangaReaderPage(if (real != null && !plain) book else id, {}, {}) }
        controls()
        compose.onNodeWithTag("manga-slider").performTouchInput { down(Offset(2f, height / 2f)); up() }; settle(1500, 10)
        while (has("manga-controls")) zone(0.5f)
        zone(0.05f)
    }
    @Test fun aPageThatIsBroken() {
        show { MangaReaderPage(if (real != null) book else "v1", {}, {}) }
        server.failing = 503
        compose.onNodeWithTag("manga-slider").performTouchInput { down(Offset(width * 0.5f, height / 2f)); up() }
        settle(); shot("reader-broken")
    }
}
