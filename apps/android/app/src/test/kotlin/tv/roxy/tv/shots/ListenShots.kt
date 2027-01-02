package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import coil3.annotation.DelicateCoilApi
import coil3.imageDecoderEnabled
import coil3.request.crossfade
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
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.data.Session
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.ListenPlaces
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.ui.phone.PhoneRoot
import tv.roxy.tv.ui.phone.listen.ListenHands
import tv.roxy.tv.ui.phone.listen.ListenPlayerPage
import tv.roxy.tv.ui.phone.listen.ListenServer
import tv.roxy.tv.ui.phone.listen.LocalListen
import tv.roxy.tv.ui.phone.listen.LocalListenNow
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetLayer
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The podcasts' and audiobooks' side drawn without a phone (pictures in app/build/shots/):
 * ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ListenShots*'
 *
 * With a server's own answers in the folder named in ROXY_SHOT_LISTEN (home.json, find.json,
 * popular.json, shows/<id>.json, shows/<id>/episodes.json, items/<id>.json, art/<key>) it is
 * drawn with real covers and names; without it, with a small library of plain ones. Nothing
 * of such a folder is in the repo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListenShots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val real = System.getenv("ROXY_SHOT_LISTEN")?.let(::File)?.takeIf { File(it, "home.json").isFile }
    /** What the folder has no case of: [special] says it. */
    private var special: (String) -> Any? = { null }
    private val server = ListenServer { a ->
        val p = a.path.removePrefix("/v1/listen").trim('/')
        special(p)?.let { return@ListenServer it }
        val dir = real?.takeIf { a.path.startsWith("/v1/listen") && a.method == "GET" } ?: return@ListenServer null
        val f = File(dir, when { p.isEmpty() -> "home.json"; p == "find" -> if (a.query.isEmpty()) "popular.json" else "find.json"; p.startsWith("art/") -> p; else -> "$p.json" })
        if (!f.isFile) 404 else if (f.name.endsWith(".json")) f.readText() else f.readBytes()
    }

    @After fun stop() {
        server.close()
        runBlocking { app.prefs.setSide("video"); app.prefs.setHasListen(false); app.prefs.clearSession() }
    }

    @OptIn(DelicateCoilApi::class)
    private fun show(font: Float = 1f, page: @Composable () -> Unit) {
        // (Without the fade: it goes by a clock that a drawing does not wait for.)
        coil3.SingletonImageLoader.setUnsafe(app.newImageLoader(app).newBuilder().imageDecoderEnabled(false).crossfade(false).build())
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1")); app.prefs.setHasListen(true); app.prefs.setHasMusic(true); app.prefs.setSide("listen") }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { Box(Modifier.fillMaxSize().background(RoxyColors.background)) { page() } } }
        }
        settle()
    }
    private fun open(font: Float = 1f) = show(font) { PhoneRoot(onUnauthorized = {}) }

    /** (Pictures are fetched and opened on threads of their own.) */
    private fun settle(ms: Int = 2500, clock: Long = 5) {
        repeat(ms / 25) { Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper(25, java.util.concurrent.TimeUnit.MILLISECONDS); compose.mainClock.advanceTimeBy(clock * 3) }
    }
    /** [root]: of several windows, which; the last where nothing else is said. */
    private fun shot(name: String, root: Int? = null) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val roots = compose.onAllNodes(isRoot())
        File(dir, "listen-$name.png").outputStream().use { roots[root ?: (roots.fetchSemanticsNodes().size - 1)].captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun up(tag: String, by: Float = 0.6f) { compose.onNodeWithTag(tag).performTouchInput { swipeUp(height * 0.85f, height * (0.85f - by), 400) }; settle(1500, 10) }
    private fun press(tag: String, n: Int = 0) { compose.onAllNodesWithTag(tag)[n].performSemanticsAction(SemanticsActions.OnClick); settle(1500, 10) }
    private fun tab(name: String) { compose.onNode(hasText(name) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick); settle(1800, 10) }
    private fun row(words: String) { compose.onAllNodes(hasText(words, substring = true) and hasClickAction(), useUnmergedTree = false)[0].performSemanticsAction(SemanticsActions.OnClick); settle(2500, 10) }

    private val sheet = SheetHost()
    private fun begin(of: String, atMs: Long, at: Float = 1f, how: (ListenNow) -> ListenNow = { it }, chapters: Boolean = false, font: Float = 1f) {
        val file = real?.let { dir -> File(dir, "items").listFiles()!!.map { it.readText() }.filter { "\"kind\": \"$of\"" in it }.maxByOrNull { Regex("startMs").findAll(it).count() } }
        val page = file?.let { ListenPlaces.json.decodeFromString(ListenItemPage.serializer(), it) }
            ?: ListenItemPage("e1", of, "The string", showId = "s1", showTitle = "Kite Club", image = "ks1", lengthMs = 3_600_000, measured = true)
        val now = how(ListenNow(item = page, playing = true, speed = at))
        show(font) { CompositionLocalProvider(LocalListen provides ListenHands(position = { atMs }, length = { page.lengthMs ?: 0 }), LocalListenNow provides now) {
            CompositionLocalProvider(LocalSheet provides sheet) { MusicColors { ListenPlayerPage(now, 1f, false, onClose = {}) }; SheetLayer(sheet) }
        } }
        if (chapters) press("listen-chapters")
    }

    @Test fun home() { open(); shot("home"); up("listen-home"); shot("home-down"); up("listen-home"); shot("home-foot") }
    @Test fun hat() { open(); press("side-hat"); shot("hat", 0) }
    @Test fun homeEmpty() { special = { if (it.isEmpty()) "{}" else null }; open(); shot("home-empty") }
    @Test fun homeBroken() { special = { if (it.isEmpty()) 500 else null }; open(); shot("home-broken") }
    @Test fun next() { open(); tab("Up Next"); shot("next"); press("listen-more", 1); shot("next-menu") }
    @Test fun nextEmpty() { special = { if (it.isEmpty()) "{}" else null }; open(); tab("Up Next"); shot("next-empty") }
    @Test fun library() { open(); tab("Library"); shot("library"); row("Audiobooks"); shot("library-books"); row("On this phone"); shot("library-kept") }
    @Test fun find() { open(); tab("Find"); shot("find"); compose.onNode(hasSetTextAction()).performTextInput("history"); settle(3500, 20); shot("find-found"); up("listen-find-list"); shot("find-down") }
    @Test fun address() { open(); tab("Find"); row("Add a podcast by its address"); shot("address") }
    @Test fun aShow() { open(); up("listen-list"); tile(if (real != null) "Accidental Tech Podcast" else "Kite Club"); shot("show"); press("listen-show-more"); shot("show-menu"); back(); up("listen-show-list"); shot("show-down") }
    @Test fun aShowThatIsGone() { special = { if (it == "shows/s1") """{"show":{"id":"s1","title":"Kite Club","author":"The Kite People","image":"ks1","episodes":3,"trouble":"gone","following":true}}""" else null }; if (real == null) { open(); row("Kite Club"); shot("show-gone") } }
    @Test fun anEpisode() { open(); row("Time Flies"); shot("episode"); up("listen-item-list"); shot("episode-down") }
    @Test fun aBook() { open(); press("listen-hero"); shot("book"); up("listen-item-list"); shot("book-down"); }
    @Test fun aBooksMenu() { open(); press("listen-hero"); press("listen-act-more"); shot("book-menu") }
    @Test fun player() { begin("episode", 800_000); shot("player") }
    @Test fun playerMenus() { begin("episode", 800_000); press("listen-player-more"); shot("player-menu") }
    @Test fun playerSpeed() { begin("episode", 800_000, at = 1.5f); press("listen-speed"); shot("player-speed") }
    @Test fun playerSleep() { begin("book", 9_000_000, how = { it.copy(sleep = Sleep.Chapter) }); shot("player-book"); press("listen-sleep"); shot("player-sleep") }
    @Test fun playerChapters() { begin("book", 9_000_000, chapters = true); shot("player-chapters") }
    @Test fun playerTrouble() { begin("episode", 800_000, how = { it.copy(playing = false, error = "Your server didn't answer. Your place is kept.") }); shot("player-trouble") }
    @Test fun large() { open(1.6f); shot("large-home"); tab("Up Next"); shot("large-next"); tab("Find"); shot("large-find"); tab("Home"); press("listen-hero"); shot("large-book") }
    @Test fun largePlayer() { begin("episode", 800_000, font = 1.6f); shot("large-player") }
    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi") fun small() { open(); shot("small-home"); tab("Up Next"); shot("small-next"); tab("Find"); shot("small-find"); tab("Home"); press("listen-hero"); shot("small-book") }
    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi") fun smallPlayer() { begin("book", 9_000_000); shot("small-player") }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi") fun tablet() { open(); shot("tablet-home"); tab("Library"); shot("tablet-library"); tab("Home"); press("listen-hero"); shot("tablet-book") }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi") fun tabletPlayer() { begin("book", 9_000_000); shot("tablet-player") }
    @Test @Config(qualifiers = "w832dp-h384dp-land-xxhdpi") fun sideways() { open(); shot("side-home"); press("listen-hero"); shot("side-book") }
    @Test @Config(qualifiers = "w832dp-h384dp-land-xxhdpi") fun sidewaysPlayer() { begin("book", 9_000_000); shot("side-player") }

    private fun tile(name: String) { compose.onAllNodes(hasText(name) and hasClickAction()).let { all -> all[all.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick); settle(2500, 10) }
    private fun back() { compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle(1200, 10) }
}
